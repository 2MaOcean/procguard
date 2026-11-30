package com.procguard.app;

/** Shizuku 侧常驻守护脚本：App 被杀后 15 秒内自动拉起（自保护核心）。只能在后台线程调用。 */
public final class GuardInstaller {

    private static final String PATH = "/data/local/tmp/procguard-guard.sh";
    private static final String PKG = "com.procguard.app";

    /** 守护循环体（heredoc 写入临时文件执行，输出全部进日志文件，stdout 无数据防管道阻塞）。 */
    private static final String LOOP =
            "while true; do\n" +
            "  f=0\n" +
            "  for d in /proc/[0-9]*; do [ -r \"$d/cmdline\" ] || continue\n" +
            "    c=$(head -c 120 \"$d/cmdline\" | tr '\\0' ' ')\n" +
            "    [ \"${c%% *}\" = \"" + PKG + "\" ] && f=1 && break\n" +
            "  done\n" +
            "  if [ $f = 0 ]; then\n" +
            "    echo \"$(date '+%F %T') app dead, restart\" >> /data/local/tmp/procguard-guard.log\n" +
            "    monkey -p " + PKG + " -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1\n" +
            "  fi\n" +
            "  sleep 15\n" +
            "done";

    private static final String INSTALL =
            "cat > " + PATH + " <<'PGEOF'\n" + LOOP + "\nPGEOF\n" +
            "chmod 700 " + PATH + "\n" +
            "nohup sh " + PATH + " >/dev/null 2>&1 &\n" +
            "echo started";

    /** 启动守护（幂等：已运行则跳过）。 */
    public static void start() {
        if (!ShizukuShell.ready()) {
            LogBus.log("守护未启动: Shizuku 未授权（App 自身前台服务仍会保活）", LogBus.T_WARN);
            return;
        }
        if (running()) { LogBus.log("守护已在运行", LogBus.T_INFO); return; }
        ShizukuShell.Result r = ShizukuShell.exec(INSTALL);
        if (r.code == 0 && r.out.contains("started")) {
            LogBus.log("Shell 守护已启动：本进程被杀后 15 秒内自动拉起", LogBus.T_OK);
        } else {
            LogBus.log("守护启动失败: " + r.out, LogBus.T_BAD);
        }
    }

    /** 停止守护（[p] 技巧避免 pkill 匹配到执行自身的 sh 命令行）。 */
    public static void stop() {
        ShizukuShell.Result r = ShizukuShell.exec("pkill -f '[p]rocguard-guard.sh'; true");
        if (r.code == 0) LogBus.log("Shell 守护已停止", LogBus.T_INFO);
        else LogBus.log("守护停止失败（可能本未运行）", LogBus.T_WARN);
    }

    public static boolean running() {
        ShizukuShell.Result r = ShizukuShell.exec("pgrep -f '[p]rocguard-guard.sh'");
        return r.code == 0 && !r.out.trim().isEmpty();
    }

    private GuardInstaller() {}
}
