package com.procguard.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

import java.util.ArrayList;
import java.util.List;

/** 前台保活服务：周期检查受保护应用，死亡则经 Shizuku 自动拉起，并周期重放保活修复。 */
public final class KeepAliveService extends Service {

    private static final String CH = "keepalive";
    private static final int NOTI_ID = 1;

    private volatile boolean running;
    private Thread worker;
    private int probeFails;
    private int restartFails;

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        NotificationChannel ch = new NotificationChannel(CH, "进程管家", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("保活运行状态");
        nm.createNotificationChannel(ch);
        startForeground(NOTI_ID, buildNotice("保活运行中"));
        running = true;
        worker = new Thread(this::loop, "procguard-keep");
        worker.start();
        LogBus.log("保活服务已启动", LogBus.T_OK);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        if (worker != null) worker.interrupt();
        LogBus.log("保活服务已停止", LogBus.T_INFO);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    private void loop() {
        int tick = 0;
        boolean lastMissing = false;
        while (running) {
            try {
                Thread.sleep(Math.max(5, Prefs.keepIntervalS()) * 1000L);
                if (!running) break;
                List<String> pkgs = enabledPkgs();
                if (pkgs.isEmpty()) { continue; }
                if (!ShizukuShell.ready()) {
                    if (!lastMissing) {
                        LogBus.log("保活待命: Shizuku 未授权，暂无法探测/拉起", LogBus.T_WARN);
                        lastMissing = true;
                    }
                    continue;
                }
                lastMissing = false;
                tick++;
                checkAlive(pkgs);
                if (tick % 10 == 0) repairAlive(pkgs);
                updateNotice("保活运行中 · " + pkgs.size() + " 个受保护应用");
            } catch (InterruptedException e) {
                break;
            } catch (Throwable t) {
                LogBus.log("保活循环异常: " + t, LogBus.T_BAD);
            }
        }
    }

    /** 探测每个受保护包是否存活，死亡则拉起。 */
    private void checkAlive(List<String> pkgs) {
        StringBuilder sb = new StringBuilder();
        sb.append("for pkg in");
        for (String p : pkgs) sb.append(' ').append(p);
        sb.append(" ; do\n");
        sb.append("  f=0\n");
        sb.append("  for d in /proc/[0-9]*; do [ -r \"$d/cmdline\" ] || continue\n");
        sb.append("    c=$(head -c 120 \"$d/cmdline\" | tr '\\0' ' ')\n");
        sb.append("    [ \"${c%% *}\" = \"$pkg\" ] && f=1 && break\n");
        sb.append("  done\n");
        sb.append("  echo \"$pkg|$f\"\n");
        sb.append("done\n");
        ShizukuShell.Result r = ShizukuShell.exec(sb.toString());
        if (r.code != 0) {
            probeFails++;
            if (probeFails == 1 || probeFails % 20 == 0)
                LogBus.log("保活探测失败(" + probeFails + "次): " + r.out, LogBus.T_BAD);
            return;
        }
        probeFails = 0;
        for (String line : r.out.split("\n")) {
            String[] f = line.trim().split("\\|");
            if (f.length != 2) continue;
            if ("0".equals(f[1])) {
                ShizukuShell.Result rr = ShizukuShell.exec("monkey -p " + f[0] + " -c android.intent.category.LAUNCHER 1");
                if (rr.code == 0) {
                    LogBus.log("保活: " + f[0] + " 不在运行，已自动拉起", LogBus.T_WARN);
                    restartFails = 0;
                } else {
                    restartFails++;
                    if (restartFails <= 2 || restartFails % 20 == 0)
                        LogBus.log("保活: " + f[0] + " 拉起失败(" + restartFails + "次)（可能已卸载），请检查保活列表", LogBus.T_BAD);
                }
            }
        }
    }

    /** 周期重放白名单 / 后台允许 / 活跃桶，防止系统重置（单次 exec 合并执行）。 */
    private void repairAlive(List<String> pkgs) {
        StringBuilder sb = new StringBuilder();
        for (String p : pkgs) {
            sb.append("dumpsys deviceidle whitelist +").append(p).append("\n");
            sb.append("cmd appops set ").append(p).append(" RUN_ANY_IN_BACKGROUND allow\n");
            sb.append("am set-standby-bucket ").append(p).append(" active\n");
        }
        ShizukuShell.exec(sb.toString());
        LogBus.log("保活修复已重放（" + pkgs.size() + " 个应用）", LogBus.T_INFO);
    }

    private List<String> enabledPkgs() {
        List<String> out = new ArrayList<>();
        for (Prefs.Kp k : Prefs.keepList()) if (k.enabled) out.add(k.pkg);
        return out;
    }

    private Notification buildNotice(String text) {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) b = new Notification.Builder(this, CH);
        else b = new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("进程管家")
                .setContentText(text)
                .setOngoing(true);
        return b.build();
    }

    private void updateNotice(String text) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            nm.notify(NOTI_ID, buildNotice(text));
        } catch (Throwable ignored) {}
    }

    /** 启动服务（26+ 前台启动）。 */
    public static void start(Context c) {
        Intent i = new Intent(c, KeepAliveService.class);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }

    public static void stop(Context c) {
        c.stopService(new Intent(c, KeepAliveService.class));
    }
}
