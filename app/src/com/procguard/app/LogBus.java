package com.procguard.app;

import android.content.Context;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Iterator;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/** 全局日志：环形缓冲 + 监听刷新 + 文件落盘。tone: 0 普通 1 好 2 警告 3 错误。 */
public final class LogBus {
    public static final int T_INFO = 0, T_OK = 1, T_WARN = 2, T_BAD = 3;

    private static final ArrayDeque<String[]> Q = new ArrayDeque<>(); // 元素: {带时间文本, tone}
    private static final CopyOnWriteArrayList<Runnable> LISTENERS = new CopyOnWriteArrayList<>();
    private static final SimpleDateFormat FMT = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA);
    private static File file;

    public static void init(Context c) {
        try { file = new File(c.getExternalFilesDir(null), "prockit.log"); } catch (Throwable ignored) {}
    }

    public static synchronized void log(String msg, int tone) {
        Q.addLast(new String[]{FMT.format(new Date()) + "  " + msg, String.valueOf(tone)});
        while (Q.size() > 600) Q.pollFirst();
        appendFile(Q.peekLast()[0]);
        for (Runnable r : LISTENERS) {
            try { r.run(); } catch (Throwable ignored) {}
        }
    }

    private static void appendFile(String line) {
        if (file == null) return;
        try (FileWriter w = new FileWriter(file, true)) { w.write(line + "\n"); } catch (Throwable ignored) {}
    }

    public static void addListener(Runnable r) { LISTENERS.add(r); }
    public static void removeListener(Runnable r) { LISTENERS.remove(r); }

    /** 每行 "文本\u0001tone"，供日志页着色。 */
    public static synchronized String[] lines() {
        String[] out = new String[Q.size()];
        int i = 0;
        Iterator<String[]> it = Q.iterator();
        while (it.hasNext()) {
            String[] e = it.next();
            out[i++] = e[0] + "\u0001" + e[1];
        }
        return out;
    }

    public static synchronized String dump() {
        StringBuilder sb = new StringBuilder();
        Iterator<String[]> it = Q.iterator();
        while (it.hasNext()) sb.append(it.next()[0]).append('\n');
        return sb.toString();
    }

    public static synchronized void clear() { Q.clear(); }

    private LogBus() {}
}
