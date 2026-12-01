package com.procguard.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** SharedPreferences 封装：设置项与受保护应用列表（JSON 持久化）。 */
public final class Prefs {
    /** 受保护应用条目。 */
    public static class Kp {
        public String pkg;
        public boolean enabled;
        public Kp(String p, boolean e) { pkg = p; enabled = e; }
    }

    private static SharedPreferences sp;

    public static void init(Context c) {
        if (sp == null) sp = c.getApplicationContext().getSharedPreferences("procguard", Context.MODE_PRIVATE);
    }

    public static String getKeepPkgs() { return s().getString("keep_pkgs", "[]"); }
    public static void setKeepPkgs(String v) { s().edit().putString("keep_pkgs", v).apply(); }

    public static boolean guardEnabled() { return s().getBoolean("guard_enabled", true); }
    public static void setGuardEnabled(boolean v) { s().edit().putBoolean("guard_enabled", v).apply(); }

    public static boolean serviceEnabled() { return s().getBoolean("service_enabled", true); }
    public static void setServiceEnabled(boolean v) { s().edit().putBoolean("service_enabled", v).apply(); }

    public static boolean bootEnabled() { return s().getBoolean("boot_enabled", true); }
    public static void setBootEnabled(boolean v) { s().edit().putBoolean("boot_enabled", v).apply(); }

    public static int scanIntervalMs() { return s().getInt("scan_interval_ms", 2000); }
    public static void setScanIntervalMs(int v) { s().edit().putInt("scan_interval_ms", v).apply(); }

    public static int keepIntervalS() { return s().getInt("keep_interval_s", 30); }
    public static void setKeepIntervalS(int v) { s().edit().putInt("keep_interval_s", v).apply(); }

    public static String sortMode() { return s().getString("sort_mode", "cpu"); }
    public static void setSortMode(String v) { s().edit().putString("sort_mode", v).apply(); }

    /** 命令通道："shizuku"（默认）或 "root"（KernelSU）。 */
    public static String execMode() { return s().getString("exec_mode", "shizuku"); }
    public static void setExecMode(String v) { s().edit().putString("exec_mode", v).apply(); }

    public static boolean onlyApps() { return s().getBoolean("only_apps", false); }
    public static void setOnlyApps(boolean v) { s().edit().putBoolean("only_apps", v).apply(); }

    /** 解析受保护列表，异常时返回空列表。 */
    public static List<Kp> keepList() {
        List<Kp> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(getKeepPkgs());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                out.add(new Kp(o.optString("pkg"), o.optBoolean("enabled", true)));
            }
        } catch (Throwable ignored) {}
        return out;
    }

    public static void addKeepPkg(String pkg) {
        List<Kp> l = keepList();
        for (Kp k : l) if (k.pkg.equals(pkg)) return;
        l.add(new Kp(pkg, true));
        save(l);
    }

    public static void removeKeepPkg(String pkg) {
        List<Kp> l = keepList();
        List<Kp> out = new ArrayList<>();
        for (Kp k : l) if (!k.pkg.equals(pkg)) out.add(k);
        save(out);
    }

    public static void setKeepEnabled(String pkg, boolean enabled) {
        List<Kp> l = keepList();
        for (Kp k : l) if (k.pkg.equals(pkg)) { k.enabled = enabled; break; }
        save(l);
    }

    private static void save(List<Kp> l) {
        try {
            JSONArray arr = new JSONArray();
            for (Kp k : l) arr.put(new JSONObject().put("pkg", k.pkg).put("enabled", k.enabled));
            setKeepPkgs(arr.toString());
        } catch (Throwable t) {
            LogBus.log("保存保活列表失败: " + t, LogBus.T_BAD);
        }
    }

    private static SharedPreferences s() {
        if (sp == null) throw new IllegalStateException("Prefs 未初始化");
        return sp;
    }

    private Prefs() {}
}
