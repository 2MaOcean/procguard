package com.procguard.app;

/** 全部进程管理操作：结束/停止/优先级/保活/拉起。方法只能在后台线程调用。 */
public final class ProcActions {

    private static void report(String op, ShizukuShell.Result r) {
        if (r.code == 0) LogBus.log(op + " 完成", LogBus.T_OK);
        else if (r.code == -1) LogBus.log(op + " 失败: " + r.out, LogBus.T_BAD);
        else {
            String tail = r.out.length() > 200 ? r.out.substring(r.out.length() - 200) : r.out;
            LogBus.log(op + " 失败(code=" + r.code + "): " + tail.trim(), LogBus.T_BAD);
        }
    }

    /** 结束单个进程。 */
    public static void killPid(int pid) {
        report("结束进程 " + pid, ShizukuShell.exec("kill " + pid));
    }

    /** 强制停止应用（含全部服务）。 */
    public static void forceStop(String pkg) {
        report("强制停止 " + pkg, ShizukuShell.exec("am force-stop " + pkg));
    }

    /** 温和清理：仅杀后台进程。 */
    public static void gentleKill(String pkg) {
        report("温和清理 " + pkg, ShizukuShell.exec("am kill " + pkg));
    }

    /** 降为空闲（调度降级，让系统更早回收）。 */
    public static void makeIdle(String pkg) {
        report("降为空闲 " + pkg, ShizukuShell.exec("cmd activity make-uid-idle " + pkg));
    }

    /** 设置待机桶：active/working_set/frequent/rare/restricted。 */
    public static void standbyBucket(String pkg, String level) {
        report("待机桶 " + pkg + " → " + level,
                ShizukuShell.exec("am set-standby-bucket " + pkg + " " + level));
    }

    /** 发送内存修剪信号，促使进程收缩。 */
    public static void trimMemory(String pkg) {
        report("内存修剪 " + pkg, ShizukuShell.exec("am send-trim-memory " + pkg + " RUNNING_CRITICAL"));
    }

    /** 调整调度优先级（shell 权限多会失败，如实记录）。 */
    public static void renice(int pid, int nice) {
        ShizukuShell.Result r = ShizukuShell.exec("renice -n " + nice + " -p " + pid);
        if (r.code != 0) {
            LogBus.log("调整优先级失败: shell 权限无法修改他人进程的调度优先级，需要 root", LogBus.T_WARN);
        } else {
            LogBus.log("优先级 pid " + pid + " → " + nice + " 完成", LogBus.T_OK);
        }
    }

    /** 加入/移出 Doze 白名单。 */
    public static void whitelistAdd(String pkg, boolean add) {
        report((add ? "加入" : "移出") + "电池优化白名单 " + pkg,
                ShizukuShell.exec("dumpsys deviceidle whitelist " + (add ? "+" : "-") + pkg));
    }

    /** 允许后台运行（appops）。 */
    public static void appopsAllowBg(String pkg) {
        report("允许后台运行 " + pkg,
                ShizukuShell.exec("cmd appops set " + pkg + " RUN_ANY_IN_BACKGROUND allow"));
    }

    /** 打开/拉起应用（monkey 启动 Launcher Activity）。 */
    public static void openApp(String pkg) {
        report("拉起 " + pkg,
                ShizukuShell.exec("monkey -p " + pkg + " -c android.intent.category.LAUNCHER 1"));
    }

    /** 保活三连：白名单 + 允许后台 + 活跃桶。 */
    public static void keepAliveSetup(String pkg) {
        whitelistAdd(pkg, true);
        appopsAllowBg(pkg);
        standbyBucket(pkg, "active");
    }

    private ProcActions() {}
}
