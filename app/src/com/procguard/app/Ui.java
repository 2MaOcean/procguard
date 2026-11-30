package com.procguard.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 线程池 / 主线程调度 / 提示等通用工具，含浅色清新配色常量。 */
public final class Ui {
    // 浅色清新配色
    public static final int BG = 0xFFF5F8FD;      // 页面背景
    public static final int CARD = 0xFFFFFFFF;    // 卡片
    public static final int ACCENT = 0xFF0B57D0;  // 主色（鲜明蓝）
    public static final int GOOD = 0xFF188038;    // 成功绿
    public static final int WARN = 0xFFE8710A;    // 警告橙
    public static final int BAD = 0xFFD93025;     // 错误红
    public static final int TXT = 0xFF1A1C1E;     // 主文字
    public static final int DIM = 0xFF5C5F6B;     // 副文字
    public static final int SYS = 0xFF7C4DFF;     // 系统进程紫
    public static final int SUBBG = 0xFFD9E7FF;   // 选中胶囊 / 次级容器

    public static final ExecutorService EXEC = Executors.newFixedThreadPool(2);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** 后台线程执行，异常写入 LogBus，不静默。 */
    public static void bg(final Runnable r) {
        EXEC.execute(() -> {
            try { r.run(); } catch (Throwable t) {
                LogBus.log("后台任务异常: " + t, LogBus.T_BAD);
            }
        });
    }

    /** 回主线程更新 UI。 */
    public static void ui(final Runnable r) {
        MAIN.post(() -> {
            try { r.run(); } catch (Throwable t) {
                LogBus.log("UI 异常: " + t, LogBus.T_BAD);
            }
        });
    }

    public static void toast(Context c, String msg) {
        MAIN.post(() -> Toast.makeText(c.getApplicationContext(), msg, Toast.LENGTH_SHORT).show());
    }

    public static int dp(Context c, int v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    private Ui() {}
}
