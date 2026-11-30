package com.procguard.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 开机自启：按设置启动前台保活服务。 */
public final class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        if (!Prefs.bootEnabled() || !Prefs.serviceEnabled()) return;
        try {
            LogBus.init(context);
            Prefs.init(context);
            LogBus.log("开机完成，启动保活服务", LogBus.T_INFO);
            KeepAliveService.start(context);
        } catch (Throwable t) {
            LogBus.log("开机自启失败: " + t, LogBus.T_BAD);
        }
    }
}
