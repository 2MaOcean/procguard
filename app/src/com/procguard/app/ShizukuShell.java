package com.procguard.app;

import android.content.pm.PackageManager;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

import moe.shizuku.server.IRemoteProcess;
import moe.shizuku.server.IShizukuService;
import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuBinderWrapper;

/** Shizuku 特权命令执行封装（官方 aidl IShizukuService 通道）。exec 只能在后台线程调用。 */
public final class ShizukuShell {

    private static final String DENIED_HINT =
            "未获得授权：在 shevery 中先移除再重新添加 com.procguard.app（必要时重启服务），然后回到本应用点「刷新」";

    /** 执行结果：code 0 成功；-1 未就绪；-2 异常；其他为 sh 退出码。 */
    public static class Result {
        public int code;
        public String out = "";
    }

    public static boolean binderAlive() {
        try { return Shizuku.pingBinder(); } catch (Throwable t) { return false; }
    }

    /** 注意：部分 Shizuku 版本下 checkSelfPermission 有缓存误报，关键路径用 verified()。 */
    public static boolean permitted() {
        try { return Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED; }
        catch (Throwable t) { return false; }
    }

    public static boolean ready() { return binderAlive() && permitted(); }

    private static volatile long verifiedAt;
    private static volatile boolean verifiedOk;

    /** 真实探活：实际执行一条空命令，5 秒缓存。checkSelfPermission 误报时它仍能发现拒绝。 */
    public static boolean verified() {
        if (System.currentTimeMillis() - verifiedAt < 5000) return verifiedOk;
        Result r = execRaw("true");
        verifiedOk = r.code == 0;
        verifiedAt = System.currentTimeMillis();
        return verifiedOk;
    }

    /** 最近一次探活结果（读缓存，UI 线程安全）。 */
    public static boolean lastVerifiedOk() { return verifiedOk; }

    /** 最近一次 root 探测结果（读缓存，UI 线程安全）。 */
    public static boolean lastRootOk() { return rootOk; }

    private static Thread drain(final InputStream in, final ByteArrayOutputStream bos) {
        Thread t = new Thread(() -> {
            try (InputStream in2 = in) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in2.read(buf)) > 0) {
                    synchronized (bos) {
                        if (bos.size() <= 3_000_000) bos.write(buf, 0, n);
                    }
                }
            } catch (Throwable ignored) {}
        });
        t.start();
        return t;
    }

    private static final Object LOCK = new Object();

    private static volatile long rootAt;
    private static volatile boolean rootOk;

    /** KernelSU root 可用性探测（10 秒缓存）。 */
    public static boolean rootAvailable() {
        if (System.currentTimeMillis() - rootAt < 10000) return rootOk;
        try {
            Process p = new ProcessBuilder("su", "-c", "id -u").start();
            final StringBuilder sb = new StringBuilder();
            Thread t1 = drainProcess(p.getInputStream(), sb);
            Thread t2 = drainProcess(p.getErrorStream(), sb);
            boolean ok = false;
            try { ok = p.waitFor() == 0; } catch (Throwable ignored) {}
            t1.join(3000); t2.join(3000);
            rootOk = ok && sb.toString().trim().startsWith("0");
        } catch (Throwable t) {
            rootOk = false;
        }
        rootAt = System.currentTimeMillis();
        return rootOk;
    }

    /** root 通道执行。 */
    private static Result rootExec(String cmd) {
        Result r = new Result();
        try {
            Process p = new ProcessBuilder("su", "-c", cmd).start();
            final ByteArrayOutputStream bos = new ByteArrayOutputStream();
            Thread t1 = drain(p.getInputStream(), bos);
            Thread t2 = drain(p.getErrorStream(), bos);
            r.code = p.waitFor();
            t1.join(5000); t2.join(5000);
            r.out = bos.toString("UTF-8");
            if (r.out.length() > 2_000_000) r.out = r.out.substring(0, 2_000_000) + "\n...[截断]";
        } catch (Throwable t) {
            r.code = -2;
            r.out = "root 执行失败: " + t;
        }
        return r;
    }

    private static Thread drainProcess(final java.io.InputStream in, final StringBuilder sb) {
        Thread t = new Thread(() -> {
            try (java.io.InputStream in2 = in) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in2.read(buf)) > 0) sb.append(new String(buf, 0, n));
            } catch (Throwable ignored) {}
        });
        t.start();
        return t;
    }

    public static Result exec(String cmd) {
        if ("root".equals(Prefs.execMode())) {
            Result r = rootExec(cmd);
            int attempt = 0;
            while (r.code == -2 && attempt < 1) {
                attempt++;
                try { Thread.sleep(600); } catch (InterruptedException e) { break; }
                r = rootExec(cmd);
            }
            return r;
        }
        Result r = new Result();
        if (!binderAlive()) { r.code = -1; r.out = "Shizuku 未运行"; return r; }
        r = execRaw(cmd);
        // shevery 等兼容层存在间歇性拒绝（attach 窗口/配置重扫），指数退避重试穿越
        int attempt = 0;
        while (r.code == -2 && r.out.contains("Permission Denial") && attempt < 3) {
            attempt++;
            try { Thread.sleep(400L * attempt); } catch (InterruptedException e) { break; }
            r = execRaw(cmd);
        }
        if (r.code == -2 && (r.out.contains("Permission Denial") || r.out.contains("SecurityException"))) {
            r.out = "被 Shizuku/shevery 拒绝（已重试 " + attempt + " 次）。" + DENIED_HINT;
        }
        return r;
    }

    private static Result execRaw(String cmd) {
        // 全局串行：并发 newProcess 在部分兼容层会触发竞态导致间歇拒绝
        synchronized (LOCK) {
            return execLocked(cmd);
        }
    }

    private static Result execLocked(String cmd) {
        Result r = new Result();
        IRemoteProcess p = null;
        try {
            IBinder binder = new ShizukuBinderWrapper(Shizuku.getBinder());
            IShizukuService svc = IShizukuService.Stub.asInterface(binder);
            p = svc.newProcess(new String[]{"sh", "-c", cmd}, null, null);
            final ByteArrayOutputStream bos = new ByteArrayOutputStream();
            Thread t1 = drain(p.getInputStream(), bos);
            Thread t2 = drain(p.getErrorStream(), bos);
            int code = p.waitFor();
            t1.join(5000);
            t2.join(5000);
            r.code = code;
            r.out = bos.toString("UTF-8");
            if (r.out.length() > 2_000_000) r.out = r.out.substring(0, 2_000_000) + "\n...[截断]";
        } catch (Throwable t) {
            r.code = -2;
            r.out = "执行失败: " + t;
        } finally {
            try { if (p != null) p.destroy(); } catch (Throwable ignored) {}
        }
        return r;
    }

    private static Thread drain(final ParcelFileDescriptor pfd, final ByteArrayOutputStream bos) {
        Thread t = new Thread(() -> {
            try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(pfd)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    synchronized (bos) {
                        if (bos.size() <= 3_000_000) bos.write(buf, 0, n);
                    }
                }
            } catch (Throwable ignored) {}
        });
        t.start();
        return t;
    }

    private ShizukuShell() {}
}
