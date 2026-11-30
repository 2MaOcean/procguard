package com.procguard.app;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 包名 → 应用名缓存（60 秒失效），供进程列表与保活页显示。 */
public final class Apps {

    private static volatile Map<String, String> cache = new HashMap<>();
    private static volatile long cachedAt;

    /** 只能在后台线程调用。 */
    public static Map<String, String> labels(Context ctx) {
        if (System.currentTimeMillis() - cachedAt < 60_000) return cache;
        Map<String, String> m = new HashMap<>();
        try {
            PackageManager pm = ctx.getPackageManager();
            List<ApplicationInfo> all = pm.getInstalledApplications(0);
            for (ApplicationInfo ai : all) {
                String label;
                try { label = String.valueOf(pm.getApplicationLabel(ai)); }
                catch (Throwable t) { label = ai.packageName; }
                m.put(ai.packageName, label);
            }
        } catch (Throwable t) {
            LogBus.log("读取应用列表失败: " + t, LogBus.T_BAD);
        }
        cache = m;
        cachedAt = System.currentTimeMillis();
        return m;
    }

    public static String labelOf(Context ctx, String pkg) {
        Map<String, String> m = labels(ctx);
        String l = m.get(pkg);
        return l != null ? l : pkg;
    }

    /** 只能在后台线程调用：第三方应用包名列表（不含自身）。 */
    public static Map<String, String> thirdParty(Context ctx) {
        Map<String, String> out = new HashMap<>();
        for (Map.Entry<String, String> e : labels(ctx).entrySet()) {
            if (e.getKey().equals(ctx.getPackageName())) continue;
            out.put(e.getKey(), e.getValue());
        }
        return out;
    }

    private Apps() {}
}
