package com.procguard.app;

import android.content.pm.PackageManager;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

import rikka.shizuku.Shizuku;

/** Shizuku 特权命令执行封装。exec 只能在后台线程调用（调用方用 Ui.bg）。 */
public final class ShizukuShell {

    /** 执行结果：code 0 成功；-1 未就绪；-2 异常；其他为 sh 退出码。 */
    public static class Result {
        public int code;
        public String out = "";
    }

    public static boolean binderAlive() {
        try { return Shizuku.pingBinder(); } catch (Throwable t) { return false; }
    }

    public static boolean permitted() {
        try { return Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED; }
        catch (Throwable t) { return false; }
    }

    public static boolean ready() { return binderAlive() && permitted(); }

    public static Result exec(String cmd) {
        Result r = new Result();
        if (!ready()) { r.code = -1; r.out = "Shizuku 未授权"; return r; }
        try {
            Shizuku.RemoteProcess p = Shizuku.newProcess(new String[]{"sh", "-c", cmd}, null, null);
            final ByteArrayOutputStream bos = new ByteArrayOutputStream();
            Thread t1 = drain(p.getInputStream(), bos);
            Thread t2 = drain(p.getErrorStream(), bos);
            int code;
            try { code = p.waitFor(); } catch (InterruptedException e) { code = -2; }
            t1.join(5000);
            t2.join(5000);
            r.code = code;
            r.out = bos.toString("UTF-8");
            if (r.out.length() > 2_000_000) r.out = r.out.substring(0, 2_000_000) + "\n...[截断]";
        } catch (Throwable t) {
            r.code = -2;
            r.out = "执行失败: " + t;
        }
        return r;
    }

    private static Thread drain(final InputStream in, final ByteArrayOutputStream bos) {
        Thread t = new Thread(() -> {
            byte[] buf = new byte[8192];
            try {
                int n;
                while ((n = in.read(buf)) > 0) {
                    synchronized (bos) {
                        if (bos.size() <= 3_000_000) bos.write(buf, 0, n);
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                try { in.close(); } catch (Throwable ignored) {}
            }
        });
        t.start();
        return t;
    }

    private ShizukuShell() {}
}
