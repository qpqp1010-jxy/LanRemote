package com.lanremote.host;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 开机 / 升级后自动拉起前台服务（可在界面上关闭）。 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) {
            return;
        }
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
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
        } catch (Throwable t) {
            StatusBus.log("自动启动失败：" + t);
        }
    }
}
