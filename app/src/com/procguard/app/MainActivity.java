package com.procguard.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.ViewFlipper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import rikka.shizuku.Shizuku;

/** 主界面：进程 / 保活 / 日志三页，Shizuku 授权流与扫描轮询。 */
public final class MainActivity extends Activity implements
        Shizuku.OnRequestPermissionResultListener,
        Shizuku.OnBinderReceivedListener,
        Shizuku.OnBinderDeadListener {

    private static final int REQ_SHIZUKU = 1001;
    private static final int REQ_NOTIF = 1002;

    private TextView statusBar, summary, logText, tabProc, tabKeep, tabLog;
    private ViewFlipper flipper;
    private ListView list;
    private Button btnSort, btnOnly, btnInterval;
    private Switch swService, swGuard, swBoot;
    private LinearLayout keepList;
    private ProcAdapter adapter;

    private volatile ProcScanner.Snapshot snap;
    private volatile Map<String, String> labelsCache = new HashMap<>();
    private volatile boolean paused = true;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable scanLoop = new Runnable() {
        @Override
        public void run() {
            if (paused) return;
            doScan();
            handler.postDelayed(this, Math.max(1000, Prefs.scanIntervalMs()));
        }
    };
    private final Runnable logRefresh = this::renderLog;

    private final int[] intervals = {15, 30, 60};
    private int intervalIdx = 1;
    private int sortIdx;
    private final String[] sortNames = {"排序:CPU", "排序:内存", "排序:前后台"};

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LogBus.init(this);
        Prefs.init(this);
        setContentView(R.layout.activity_main);

        statusBar = findViewById(R.id.status_bar);
        summary = findViewById(R.id.summary);
        flipper = findViewById(R.id.flipper);
        list = findViewById(R.id.list);
        btnSort = findViewById(R.id.btn_sort);
        btnOnly = findViewById(R.id.btn_only);
        btnInterval = findViewById(R.id.btn_interval);
        swService = findViewById(R.id.sw_service);
        swGuard = findViewById(R.id.sw_guard);
        swBoot = findViewById(R.id.sw_boot);
        keepList = findViewById(R.id.keep_list);
        logText = findViewById(R.id.tv_log);
        tabProc = findViewById(R.id.tab_proc);
        tabKeep = findViewById(R.id.tab_keep);
        tabLog = findViewById(R.id.tab_log);

        adapter = new ProcAdapter(this);
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            Object o = adapter.getItem(position);
            if (o instanceof ProcScanner.Proc) showActions((ProcScanner.Proc) o);
        });
        statusBar.setOnClickListener(v -> requestShizuku());

        findViewById(R.id.btn_refresh).setOnClickListener(v -> doScan());
        sortIdx = "mem".equals(Prefs.sortMode()) ? 1 : "oom".equals(Prefs.sortMode()) ? 2 : 0;
        btnSort.setText(sortNames[sortIdx]);
        btnSort.setOnClickListener(v -> {
            sortIdx = (sortIdx + 1) % 3;
            Prefs.setSortMode(sortIdx == 1 ? "mem" : sortIdx == 2 ? "oom" : "cpu");
            btnSort.setText(sortNames[sortIdx]);
            applySnap();
        });
        btnOnly.setText(Prefs.onlyApps() ? "只看应用" : "全部进程");
        btnOnly.setOnClickListener(v -> {
            boolean now = !Prefs.onlyApps();
            Prefs.setOnlyApps(now);
            btnOnly.setText(now ? "只看应用" : "全部进程");
            applySnap();
        });

        intervalIdx = Prefs.keepIntervalS() <= 15 ? 0 : Prefs.keepIntervalS() <= 30 ? 1 : 2;
        btnInterval.setText(intervals[intervalIdx] + " 秒");
        btnInterval.setOnClickListener(v -> {
            intervalIdx = (intervalIdx + 1) % intervals.length;
            Prefs.setKeepIntervalS(intervals[intervalIdx]);
            btnInterval.setText(intervals[intervalIdx] + " 秒");
            Toast.makeText(this, "检查间隔 " + intervals[intervalIdx] + " 秒", Toast.LENGTH_SHORT).show();
        });

        swService.setOnCheckedChangeListener((b, checked) -> {
            Prefs.setServiceEnabled(checked);
            if (checked) KeepAliveService.start(this);
            else KeepAliveService.stop(this);
            LogBus.log("前台保活服务 " + (checked ? "开启" : "关闭"), LogBus.T_INFO);
        });
        swGuard.setOnCheckedChangeListener((b, checked) -> {
            Prefs.setGuardEnabled(checked);
            Ui.bg(() -> { if (checked) GuardInstaller.start(); else GuardInstaller.stop(); });
        });
        swBoot.setOnCheckedChangeListener((b, checked) -> Prefs.setBootEnabled(checked));

        findViewById(R.id.btn_log_clear).setOnClickListener(v -> { LogBus.clear(); renderLog(); });
        findViewById(R.id.btn_log_copy).setOnClickListener(v -> copyLog());
        findViewById(R.id.btn_add).setOnClickListener(v -> showAddDialog());

        tabProc.setOnClickListener(v -> selectTab(0));
        tabKeep.setOnClickListener(v -> selectTab(1));
        tabLog.setOnClickListener(v -> selectTab(2));

        try {
            Shizuku.addRequestPermissionResultListener(this);
            Shizuku.addBinderReceivedListener(this);
            Shizuku.addBinderDeadListener(this);
        } catch (Throwable t) {
            LogBus.log("Shizuku 监听注册失败: " + t, LogBus.T_BAD);
        }

        requestNotifPermission();

        Ui.bg(() -> {
            labelsCache = Apps.labels(this);
            LogBus.log("应用信息已加载（" + labelsCache.size() + " 个包）", LogBus.T_INFO);
        });
        selectTab(0);
    }

    @Override
    protected void onResume() {
        super.onResume();
        paused = false;
        failStreak = 0;
        LogBus.addListener(logRefresh);
        renderLog();
        renderKeep();
        updateStatus();
        handler.post(scanLoop);
    }

    @Override
    protected void onPause() {
        paused = true;
        handler.removeCallbacks(scanLoop);
        LogBus.removeListener(logRefresh);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        try {
            Shizuku.removeRequestPermissionResultListener(this);
            Shizuku.removeBinderReceivedListener(this);
            Shizuku.removeBinderDeadListener(this);
        } catch (Throwable ignored) {}
        super.onDestroy();
    }

    // ---------- Shizuku 授权 ----------

    /** 状态条点击：选择命令通道（Shizuku/shevery 或 KernelSU root）。 */
    private void requestShizuku() {
        List<String> ops = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        if ("root".equals(Prefs.execMode())) {
            ops.add("重新检测 KernelSU root");
            acts.add(() -> {
                if (ShizukuShell.rootAvailable()) {
                    LogBus.log("KernelSU root 可用", LogBus.T_OK);
                } else {
                    LogBus.log("root 不可用：请在 KernelSU 管理器中允许「进程管家」", LogBus.T_BAD);
                }
                updateStatus();
            });
            ops.add("切换回 Shizuku/shevery 通道");
            acts.add(() -> {
                Prefs.setExecMode("shizuku");
                LogBus.log("已切换到 Shizuku/shevery 通道", LogBus.T_INFO);
                updateStatus();
                doScan();
            });
        } else {
            ops.add("请求 Shizuku/shevery 授权");
            acts.add(this::doRequestShizuku);
            ops.add("切换到 KernelSU root 模式（推荐，最稳定）");
            acts.add(() -> Ui.bg(() -> {
                boolean ok = ShizukuShell.rootAvailable();
                if (ok) {
                    Prefs.setExecMode("root");
                    LogBus.log("已切换到 KernelSU root 模式（renice 也可用）", LogBus.T_OK);
                    Ui.ui(() -> {
                        updateStatus();
                        doScan();
                    });
                } else {
                    LogBus.log("root 不可用：请在 KernelSU 管理器中允许「进程管家」后重试", LogBus.T_BAD);
                    Ui.ui(() -> Toast.makeText(this, "未获取 root：请在 KernelSU 中授权本应用", Toast.LENGTH_LONG).show());
                }
            }));
        }
        new AlertDialog.Builder(this)
                .setTitle("选择命令通道")
                .setItems(ops.toArray(new String[0]), (d, i) -> {
                    d.dismiss();
                    Runnable act = acts.get(i);
                    if (ops.get(i).startsWith("请求")) act.run();
                    else Ui.bg(act);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void doRequestShizuku() {
        if (!ShizukuShell.binderAlive()) {
            Toast.makeText(this, "请先启动 shevery 的服务（或 MT 管理器的 Shizuku 服务）", Toast.LENGTH_LONG).show();
            return;
        }
        if (ShizukuShell.permitted()) { updateStatus(); return; }
        try { Shizuku.requestPermission(REQ_SHIZUKU); }
        catch (Throwable t) { Toast.makeText(this, "请求授权失败: " + t, Toast.LENGTH_SHORT).show(); }
    }

    @Override
    public void onRequestPermissionResult(int requestCode, int grantResult) {
        if (requestCode != REQ_SHIZUKU) return;
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            LogBus.log("Shizuku 已授权，shell 权限就绪", LogBus.T_OK);
            updateStatus();
            renderKeep();
            Ui.bg(() -> {
                if (Prefs.guardEnabled()) GuardInstaller.start();
                if (Prefs.serviceEnabled()) KeepAliveService.start(this);
                doScanBg();
            });
        } else {
            LogBus.log("Shizuku 授权被拒绝，仅能查看有限进程", LogBus.T_WARN);
            updateStatus();
        }
    }

    @Override
    public void onBinderReceived() { updateStatus(); }

    @Override
    public void onBinderDead() { updateStatus(); }

    private void updateStatus() {
        Ui.ui(this::updateStatusNow);
    }

    private void updateStatusNow() {
        if ("root".equals(Prefs.execMode())) {
            if (ShizukuShell.lastRootOk()) {
                statusBar.setText("● KernelSU root 模式 · 全功能可用（含 renice）");
                statusBar.setTextColor(Ui.GOOD);
            } else {
                statusBar.setText("● root 不可用：请在 KernelSU 管理器中允许「进程管家」，或点此切回 Shizuku 通道");
                statusBar.setTextColor(Ui.BAD);
            }
            return;
        }
        if (!ShizukuShell.binderAlive()) {
            statusBar.setText("● Shizuku/shevery 未运行：点此可选择切换 KernelSU root 通道");
            statusBar.setTextColor(Ui.WARN);
        } else if (ShizukuShell.lastVerifiedOk() || failStreak == 0 && ShizukuShell.verified()) {
            statusBar.setText("● 授权正常 · shell 权限就绪");
            statusBar.setTextColor(Ui.GOOD);
        } else if (!ShizukuShell.permitted()) {
            statusBar.setText("● 点击此处选择通道：Shizuku 授权 或 KernelSU root 模式");
            statusBar.setTextColor(Ui.ACCENT);
        } else {
            statusBar.setText("● 授权待验证：点「刷新」；shevery 请确认允许列表里有 com.procguard.app");
            statusBar.setTextColor(Ui.WARN);
        }
    }

    private void requestNotifPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
            }
        }
    }

    // ---------- 进程扫描 ----------

    private void doScan() {
        if (!ShizukuShell.ready()) { updateStatusNow(); return; }
        Ui.bg(this::doScanBg);
    }

    private int failStreak;

    private void doScanBg() {
        ProcScanner.Snapshot s = ProcScanner.scan();
        if (s.list.isEmpty()) {
            // 扫描失败：连续失败 2 次提示、3 次停止轮询，避免刷屏
            failStreak++;
            final int n = failStreak;
            Ui.ui(() -> {
                statusBar.setText("● 命令被拒绝：请在 Shizuku/Sui 管理器中允许本应用（Sui：手动添加包名 com.procguard.app）");
                statusBar.setTextColor(Ui.WARN);
                if (n == 2) Toast.makeText(this, "请在 Shizuku/Sui 管理器中允许「进程管家」（Sui 需手动添加包名）", Toast.LENGTH_LONG).show();
                if (n >= 3) {
                    paused = true;
                    handler.removeCallbacks(scanLoop);
                    LogBus.log("连续扫描失败，已暂停轮询；在 Shizuku/Sui 中允许后点「刷新」恢复", LogBus.T_WARN);
                }
            });
            return;
        }
        failStreak = 0;
        labelsCache = Apps.labels(this);
        Ui.ui(() -> {
            snap = s;
            adapter.setLabels(labelsCache);
            applySnap();
            updateSummary(s);
            updateStatusNow();
        });
    }

    private void applySnap() {
        ProcScanner.Snapshot s = snap;
        if (s == null) return;
        boolean only = Prefs.onlyApps();
        List<ProcScanner.Proc> shown = new ArrayList<>();
        for (ProcScanner.Proc p : s.list) if (!only || p.isApp()) shown.add(p);
        final String mode = Prefs.sortMode();
        Comparator<ProcScanner.Proc> cmp;
        if ("mem".equals(mode)) {
            cmp = (a, b) -> Long.compare(b.rssKb, a.rssKb);
        } else if ("oom".equals(mode)) {
            cmp = (a, b) -> {
                int g = Integer.compare(ProcScanner.group(a), ProcScanner.group(b));
                return g != 0 ? g : Integer.compare(a.oomAdj, b.oomAdj);
            };
        } else {
            cmp = (a, b) -> Float.compare(b.cpuPct, a.cpuPct);
        }
        if ("oom".equals(mode)) {
            Collections.sort(shown, cmp);
        } else {
            Collections.sort(shown, (a, b) -> {
                int wa = bottomWeight(a), wb = bottomWeight(b);
                return wa != wb ? Integer.compare(wa, wb) : cmp.compare(a, b);
            });
        }
        adapter.replace(shown);
    }

    /** CPU/内存模式下，缓存/系统/内核进程沉底。 */
    private int bottomWeight(ProcScanner.Proc p) {
        int g = ProcScanner.group(p);
        return (g == ProcScanner.G_CACHE || g == ProcScanner.G_KERNEL || g == ProcScanner.G_SYS) ? 1 : 0;
    }

    private void updateSummary(ProcScanner.Snapshot s) {
        long used = s.memTotalKb - s.memAvailKb;
        int caches = 0;
        for (ProcScanner.Proc p : s.list) if (ProcScanner.group(p) == ProcScanner.G_CACHE) caches++;
        summary.setText(String.format(java.util.Locale.CHINA,
                "内存 %.1f/%.1f GB · 进程 %d · 缓存 %d",
                used / 1048576f, s.memTotalKb / 1048576f, s.list.size(), caches));
    }

    // ---------- 进程操作 ----------

    private void showActions(ProcScanner.Proc p) {
        List<String> ops = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        if (p.kernel) {
            ops.add("详情");
        } else if (!p.isApp()) {
            ops.add("结束进程");
            ops.add("降为空闲");
            ops.add("详情");
        } else {
            ops.add("结束进程");
            ops.add("强制停止");
            ops.add("温和清理(后台)");
            ops.add("降为空闲");
            ops.add("限制后台(严格)");
            ops.add("恢复活跃");
            ops.add("内存修剪");
            ops.add("加入保活");
            ops.add("打开应用");
            ops.add("详情");
        }
        final String pkg = p.pkg;
        final int pid = p.pid;
        for (String op : ops) {
            switch (op) {
                case "结束进程": acts.add(() -> ProcActions.killPid(pid)); break;
                case "强制停止": acts.add(() -> ProcActions.forceStop(pkg)); break;
                case "温和清理(后台)": acts.add(() -> ProcActions.gentleKill(pkg)); break;
                case "降为空闲": acts.add(() -> ProcActions.makeIdle(pkg)); break;
                case "限制后台(严格)": acts.add(() -> ProcActions.standbyBucket(pkg, "restricted")); break;
                case "恢复活跃": acts.add(() -> ProcActions.standbyBucket(pkg, "active")); break;
                case "内存修剪": acts.add(() -> ProcActions.trimMemory(pkg)); break;
                case "加入保活":
                    acts.add(() -> {
                        Prefs.addKeepPkg(pkg);
                        ProcActions.keepAliveSetup(pkg);
                        renderKeep();
                        Ui.ui(() -> KeepAliveService.start(this));
                    });
                    break;
                case "打开应用": acts.add(() -> ProcActions.openApp(pkg)); break;
                default: acts.add(() -> Ui.ui(() -> showDetail(p))); break;
            }
        }
        String title = labelsCache.containsKey(pkg) ? labelsCache.get(pkg) : pkg;
        new AlertDialog.Builder(this)
                .setTitle(title + "  (pid " + pid + ")")
                .setItems(ops.toArray(new String[0]), (d, i) -> {
                    d.dismiss();
                    Runnable act = acts.get(i);
                    if (opIsDetail(ops.get(i))) act.run();
                    else Ui.bg(act);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private boolean opIsDetail(String op) { return "详情".equals(op); }

    private void showDetail(ProcScanner.Proc p) {
        String label = labelsCache.containsKey(p.pkg) ? labelsCache.get(p.pkg) : p.pkg;
        long totalTicks = p.cpuTicks();
        String msg = "应用名: " + label +
                "\n包名: " + p.pkg +
                "\n进程名: " + p.name +
                "\npid: " + p.pid +
                "\nuid: " + p.uid +
                "\n状态: " + p.state +
                "\noom_score_adj: " + p.oomAdj +
                "\n分组: " + ProcScanner.groupName(ProcScanner.group(p)) +
                "\nCPU: " + String.format(java.util.Locale.CHINA, "%.1f%%", p.cpuPct) +
                "\n累计 CPU 时间: " + (totalTicks / 100f) + " 秒" +
                "\n内存 RSS: " + (p.rssKb / 1024) + " MB" +
                "\n线程数: " + p.threads;
        new AlertDialog.Builder(this).setTitle("进程详情").setMessage(msg)
                .setPositiveButton("关闭", null).show();
    }

    // ---------- 保活页 ----------

    private void renderKeep() {
        Ui.ui(() -> {
            swService.setOnCheckedChangeListener(null);
            swGuard.setOnCheckedChangeListener(null);
            swBoot.setOnCheckedChangeListener(null);
            swService.setChecked(Prefs.serviceEnabled());
            swGuard.setChecked(Prefs.guardEnabled());
            swBoot.setChecked(Prefs.bootEnabled());
            bindSwitchListeners();
            keepList.removeAllViews();
            List<Prefs.Kp> l = Prefs.keepList();
            if (l.isEmpty()) {
                TextView t = new TextView(this);
                t.setText("还没有受保护应用，点「添加应用」选择");
                t.setTextColor(Ui.DIM);
                t.setTextSize(13);
                t.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
                keepList.addView(t);
            }
            for (Prefs.Kp k : l) addKeepRow(k);
        });
    }

    private void bindSwitchListeners() {
        swService.setOnCheckedChangeListener((b, checked) -> {
            Prefs.setServiceEnabled(checked);
            if (checked) KeepAliveService.start(this);
            else KeepAliveService.stop(this);
            LogBus.log("前台保活服务 " + (checked ? "开启" : "关闭"), LogBus.T_INFO);
        });
        swGuard.setOnCheckedChangeListener((b, checked) -> {
            Prefs.setGuardEnabled(checked);
            Ui.bg(() -> { if (checked) GuardInstaller.start(); else GuardInstaller.stop(); });
        });
        swBoot.setOnCheckedChangeListener((b, checked) -> Prefs.setBootEnabled(checked));
    }

    private void addKeepRow(Prefs.Kp k) {
        View v = getLayoutInflater().inflate(R.layout.item_keep, keepList, false);
        TextView name = v.findViewById(R.id.tv_kp_name);
        TextView pkg = v.findViewById(R.id.tv_kp_pkg);
        View dot = v.findViewById(R.id.dot_state);
        String label = labelsCache.containsKey(k.pkg) ? labelsCache.get(k.pkg) : k.pkg;
        name.setText(label + (k.enabled ? "" : "（已停用）"));
        pkg.setText(k.pkg);
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(Ui.dp(this, 4));
        d.setColor(k.enabled ? Ui.GOOD : Ui.DIM);
        dot.setBackground(d);
        v.findViewById(R.id.btn_kp_open).setOnClickListener(view -> Ui.bg(() -> ProcActions.openApp(k.pkg)));
        v.findViewById(R.id.btn_kp_del).setOnClickListener(view -> {
            Prefs.removeKeepPkg(k.pkg);
            LogBus.log("已移出保活: " + k.pkg, LogBus.T_INFO);
            renderKeep();
        });
        keepList.addView(v);
    }

    private void showAddDialog() {
        if (!ShizukuShell.ready()) {
            Toast.makeText(this, "请先完成 Shizuku 授权", Toast.LENGTH_SHORT).show();
            return;
        }
        Ui.bg(() -> {
            Map<String, String> third = Apps.thirdParty(this);
            List<Map.Entry<String, String>> items = new ArrayList<>(third.entrySet());
            Collections.sort(items, (a, b) -> a.getValue().compareToIgnoreCase(b.getValue()));
            Ui.ui(() -> {
                String[] labels = new String[items.size() + 1];
                labels[0] = "✍ 手动输入包名";
                for (int i = 0; i < items.size(); i++) labels[i + 1] = items.get(i).getValue() + "\n" + items.get(i).getKey();
                new AlertDialog.Builder(this)
                        .setTitle("选择要保护的应用")
                        .setItems(labels, (d, i) -> {
                            if (i == 0) { showManualAdd(); return; }
                            addKeepPkg(items.get(i - 1).getKey());
                        })
                        .setNegativeButton("取消", null)
                        .show();
            });
        });
    }

    private void addKeepPkg(String pkg) {
        Prefs.addKeepPkg(pkg);
        LogBus.log("加入保活: " + pkg + "（白名单+后台允许+活跃桶）", LogBus.T_WARN);
        Ui.bg(() -> ProcActions.keepAliveSetup(pkg));
        renderKeep();
        Ui.ui(() -> KeepAliveService.start(this));
    }

    /** 手动输入包名（Sui 场景：管理器中无应用列表，需按包名允许）。 */
    private void showManualAdd() {
        final EditText et = new EditText(this);
        et.setHint("com.example.app");
        et.setSingleLine(true);
        et.setPadding(Ui.dp(this, 20), Ui.dp(this, 8), Ui.dp(this, 20), Ui.dp(this, 8));
        new AlertDialog.Builder(this)
                .setTitle("手动输入包名")
                .setMessage("把该包名加入保活列表；同时请确保已在 Shizuku/Sui 管理器中允许对应应用")
                .setView(et)
                .setPositiveButton("添加", (d, w) -> {
                    String pkg = et.getText().toString().trim();
                    if (pkg.isEmpty() || !pkg.contains(".") || pkg.contains(" ")) {
                        Toast.makeText(this, "包名无效（需如 com.example.app）", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    addKeepPkg(pkg);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---------- 日志页 ----------

    private void renderLog() {
        Ui.ui(() -> {
            String[] lines = LogBus.lines();
            SpannableStringBuilder sb = new SpannableStringBuilder();
            for (String raw : lines) {
                int sep = raw.lastIndexOf('\u0001');
                String text = sep > 0 ? raw.substring(0, sep) : raw;
                int tone = sep > 0 ? raw.charAt(raw.length() - 1) - '0' : 0;
                int color = tone == LogBus.T_OK ? Ui.GOOD : tone == LogBus.T_WARN ? Ui.WARN : tone == LogBus.T_BAD ? Ui.BAD : Ui.DIM;
                int start = sb.length();
                sb.append(text).append('\n');
                if (tone != 0) sb.setSpan(new ForegroundColorSpan(color), start, sb.length() - 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            logText.setText(sb);
        });
    }

    private void copyLog() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("prockit", LogBus.dump()));
            Toast.makeText(this, "日志已复制", Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(this, "复制失败: " + t, Toast.LENGTH_SHORT).show();
        }
    }

    private void selectTab(int i) {
        flipper.setDisplayedChild(i);
        int[] sel = {i == 0 ? 1 : 0, i == 1 ? 1 : 0, i == 2 ? 1 : 0};
        TextView[] tabs = {tabProc, tabKeep, tabLog};
        for (int j = 0; j < 3; j++) {
            if (sel[j] == 1) tabs[j].setBackgroundResource(R.drawable.bg_pill_sel);
            else tabs[j].setBackground(null);
            tabs[j].setTextColor(sel[j] == 1 ? Ui.ACCENT : Ui.DIM);
        }
    }
}
