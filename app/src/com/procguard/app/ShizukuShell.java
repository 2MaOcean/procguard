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
