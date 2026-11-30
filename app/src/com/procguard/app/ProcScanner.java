package com.procguard.app;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 通过 Shizuku 扫描 /proc 生成进程快照，含 CPU 差分与前后台分组。 */
public final class ProcScanner {

    // 分组常量（顺序即展示顺序）
    public static final int G_FORE = 0, G_VIS = 1, G_SVC = 2, G_CACHE = 3, G_SYS = 4, G_KERNEL = 5;

    public static class Proc {
        public int pid;
        public int uid = -1;
        public String state = "";
        public String name = "";
        public String cmdline = "";
        public String pkg = "";
        public int oomAdj = 9999;
        public long rssKb;
        public int threads;
        public long utime, stime, startTicks;
        public boolean kernel;
        public float cpuPct;

        public boolean isApp() { return uid >= 10000; }
        public long cpuTicks() { return utime + stime; }
    }

    public static class Snapshot {
        public final List<Proc> list = new ArrayList<>();
        public long takenAt;
        public long clk = 100, pageSize = 4096;
        public long memTotalKb, memAvailKb;
    }

    private static volatile Snapshot last;

    /** dump 脚本：每进程输出 stat/status/oom/cmdline 行（与 SPEC 一致，勿改语义）。 */
    private static final String DUMP =
            "CLK=$(getconf CLK_TCK 2>/dev/null); : ${CLK:=100}\n" +
            "PG=$(getconf PAGESIZE 2>/dev/null); : ${PG:=4096}\n" +
            "echo \"meta|clk|$CLK|pg|$PG\"\n" +
            "awk '/^(MemTotal|MemAvailable):/{printf \"m|%s|%s\\n\",$1,$2}' /proc/meminfo\n" +
            "for d in /proc/[0-9]*; do\n" +
            "  p=${d##*/}\n" +
            "  [ -r \"$d/stat\" ] || continue\n" +
            "  awk -v P=\"$p\" '{match($0,/\\((.*)\\)/); nm=substr($0,RSTART+1,RLENGTH-2); split(substr($0,RSTART+RLENGTH+2),a,\" \"); printf \"p|%s|%s|%s|%s|%s|%s|%s|%s\\n\",P,nm,a[1],a[12],a[13],a[18],a[20],a[22]}' \"$d/stat\" 2>/dev/null\n" +
            "  awk -v P=\"$p\" '/^Uid/{printf \"u|%s|%s\\n\",P,$2; exit}' \"$d/status\" 2>/dev/null\n" +
            "  printf 'o|%s|%s\\n' \"$p\" \"$(cat $d/oom_score_adj 2>/dev/null || echo 9999)\"\n" +
            "  if [ -r \"$d/cmdline\" ]; then cmd=$(tr '\\0\\n' '  ' < \"$d/cmdline\" 2>/dev/null); [ -n \"${cmd// /}\" ] && printf 'c|%s|%s\\n' \"$p\" \"$cmd\"; fi\n" +
            "done\n" +
            "echo end";

    /** 后台线程调用。 */
    public static Snapshot scan() {
        ShizukuShell.Result r = ShizukuShell.exec(DUMP);
        Snapshot now = new Snapshot();
        now.takenAt = System.currentTimeMillis();
        if (r.code != 0) {
            LogBus.log("扫描失败: " + r.out, LogBus.T_BAD);
            return now;
        }
        Map<Integer, Proc> byId = new HashMap<>();
        for (String line : r.out.split("\n")) {
            try {
                String[] f = line.split("\\|");
                switch (f[0]) {
                    case "meta":
                        if (f.length >= 5) { now.clk = parse(f[2], 100); now.pageSize = parse(f[4], 4096); }
                        break;
                    case "m":
                        if (f.length >= 3) {
                            long kb = parse(f[2], 0);
                            if (f[1].startsWith("MemTotal")) now.memTotalKb = kb;
                            else if (f[1].startsWith("MemAvailable")) now.memAvailKb = kb;
                        }
                        break;
                    case "p":
                        if (f.length < 9) break;
                        Proc p = new Proc();
                        p.pid = (int) parse(f[1], 0);
                        p.name = f[2];
                        p.state = f[3];
                        p.utime = parse(f[4], 0);
                        p.stime = parse(f[5], 0);
                        p.threads = (int) parse(f[6], 0);
                        p.startTicks = parse(f[7], 0);
                        p.rssKb = parse(f[8], 0) * now.pageSize / 1024;
                        p.kernel = p.name.startsWith("[");
                        byId.put(p.pid, p);
                        break;
                    case "u":
                        if (f.length >= 3) {
                            Proc q = byId.get((int) parse(f[1], -1));
                            if (q != null) q.uid = (int) parse(f[2], -1);
                        }
                        break;
                    case "o":
                        if (f.length >= 3) {
                            Proc q = byId.get((int) parse(f[1], -1));
                            if (q != null) q.oomAdj = (int) parse(f[2], 9999);
                        }
                        break;
                    case "c":
                        String[] cf = line.split("\\|", 4);
                        if (cf.length >= 4) {
                            Proc q = byId.get((int) parse(cf[1], -1));
                            if (q != null) q.cmdline = cf[3];
                        }
                        break;
                    default:
                        break;
                }
            } catch (Throwable ignored) {}
        }
        now.list.addAll(byId.values());
        for (Proc p : now.list) {
            String c = p.cmdline.trim();
            String head = c.isEmpty() ? "" : c.split("\\s+")[0];
            if (head.contains("/")) {
                int s = head.lastIndexOf('/');
                head = head.substring(s + 1);
            }
            if (head.startsWith("[") || head.isEmpty()) head = p.name;
            p.pkg = head;
        }
        diffCpu(now);
        last = now;
        return now;
    }

    /** 与上一帧差分计算 CPU%。 */
    private static void diffCpu(Snapshot now) {
        Snapshot prev = last;
        if (prev == null || prev.list.isEmpty()) return;
        float dtSec = (now.takenAt - prev.takenAt) / 1000f;
        if (dtSec < 0.5f) return;
        Map<Integer, Long> prevCpu = new HashMap<>();
        for (Proc p : prev.list) prevCpu.put(p.pid, p.cpuTicks());
        for (Proc p : now.list) {
            Long prevT = prevCpu.get(p.pid);
            if (prevT == null) { p.cpuPct = 0; continue; }
            long d = p.cpuTicks() - prevT;
            if (d <= 0) { p.cpuPct = 0; continue; }
            p.cpuPct = (d / (float) now.clk) / dtSec * 100f;
        }
    }

    /** 前后台分组判定。 */
    public static int group(Proc p) {
        if (p.kernel) return G_KERNEL;
        if (p.oomAdj == -1000 || p.oomAdj <= 0) return G_FORE;
        if (p.oomAdj <= 199) return G_VIS;
        if (p.oomAdj <= 899) return G_SVC;
        if (p.oomAdj >= 900) return G_CACHE;
        if (!p.isApp()) return G_SYS;
        return G_SVC;
    }

    public static String groupName(int g) {
        switch (g) {
            case G_FORE: return "前台";
            case G_VIS: return "可见";
            case G_SVC: return "服务";
            case G_CACHE: return "缓存";
            case G_SYS: return "系统";
            case G_KERNEL: return "内核";
            default: return "?";
        }
    }

    public static int groupColor(int g) {
        switch (g) {
            case G_FORE: return Ui.GOOD;
            case G_VIS: return Ui.ACCENT;
            case G_SVC: return 0xFF00838F;
            case G_CACHE: return 0xFF9AA0A6;
            case G_SYS: return Ui.SYS;
            case G_KERNEL: return 0xFF80868B;
            default: return Ui.DIM;
        }
    }

    private static long parse(String s, long def) {
        try { return Long.parseLong(s.trim()); } catch (Throwable t) { return def; }
    }

    private ProcScanner() {}
}
