package com.lanremote.host;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 开机 / 升级 / 快速启动后自动拉起服务（可在界面上关闭）。 */
public class BootReceiver extends BroadcastReceiver {
    private static final String ACTION_QUICKBOOT = "android.intent.action.QUICKBOOT_POWERON";
    private static final String ACTION_HTC_QUICKBOOT = "com.htc.intent.action.QUICKBOOT_POWERON";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) {
            return;
        }
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                && !ACTION_QUICKBOOT.equals(action)
                && !ACTION_HTC_QUICKBOOT.equals(action)) {
            return;
        }
        Prefs prefs = new Prefs(context);
        if (!prefs.isAutoStart()) {
            StatusBus.log("开机自启已关闭，忽略 " + action);
            return;
        }
        StatusBus.log("收到 " + action + "，自动启动服务");
        try {
            RemoteServerService.start(context, prefs.getPort(), prefs.isAllowSu());
            startWatchdog(context, prefs);
        } catch (Throwable t) {
            StatusBus.log("自动启动失败：" + t);
        }
    }

    static void startWatchdog(Context context, Prefs prefs) {
        if (prefs.isAutoRestart()) {
            WatchdogService.start(context);
        }
    }
}
