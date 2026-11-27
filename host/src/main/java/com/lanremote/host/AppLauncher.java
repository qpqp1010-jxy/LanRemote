package com.lanremote.host;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;

import java.util.regex.Pattern;

/**
 * 启动应用：
 *  1) 首选 getLaunchIntentForPackage + FLAG_ACTIVITY_NEW_TASK（用户要求）；
 *  2) startActivity 抛异常时退回 shell：am start -n pkg/.Activity；
 *  3) 再退回 monkey。
 *
 * 注意：Android 10+ 对“后台启动 Activity”有系统级限制，普通前台服务也可能被静默拦截。
 * 最有效的两个办法：给被控端授予“悬浮窗/后台弹出界面”权限；或 root 后走 su。
 */
public final class AppLauncher {

    public static final class Outcome {
        public final boolean ok;
        public final String message;

        public Outcome(boolean ok, String message) {
            this.ok = ok;
            this.message = message == null ? "" : message;
        }
    }

    private static final Pattern PACKAGE_PATTERN =
            Pattern.compile("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$");

    private final Context context;
    private final PackageManager packageManager;
    private final boolean allowSu;

    public AppLauncher(Context context, boolean allowSu) {
        this.context = context.getApplicationContext();
        this.packageManager = this.context.getPackageManager();
        this.allowSu = allowSu;
    }

    public Outcome launch(String pkg) {
        if (pkg == null || !PACKAGE_PATTERN.matcher(pkg).matches()) {
            return new Outcome(false, "包名不合法：" + pkg);
        }
        Intent intent = null;
        try {
            intent = packageManager.getLaunchIntentForPackage(pkg);
        } catch (Throwable t) {
            StatusBus.log("getLaunchIntentForPackage 异常：" + t);
        }
        if (intent == null) {
            return new Outcome(false, "未找到可启动入口：" + pkg
                    + "（getLaunchIntentForPackage 返回 null）");
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            context.startActivity(intent);
            StatusBus.log("startActivity 启动 " + pkg);
            return new Outcome(true, "已启动 " + pkg);
        } catch (Throwable t) {
            StatusBus.log("startActivity 失败：" + t);
        }

        ComponentName component = intent.getComponent();
        if (component != null) {
            String flat = component.flattenToShortString();
            ShellExecutor.Result am = ShellExecutor.runWithFallback(
                    new String[]{"am", "start", "-n", flat}, allowSu);
            if (ShellExecutor.isUsable(am)) {
                StatusBus.log("am start 启动 " + pkg);
                return new Outcome(true, "已通过 am start 启动 " + pkg);
            }
            StatusBus.log("am start 失败：" + am.summary());
        }

        ShellExecutor.Result monkey = ShellExecutor.runWithFallback(new String[]{
                "monkey", "-p", pkg, "-c", "android.intent.category.LAUNCHER", "1"}, allowSu);
        if (ShellExecutor.isUsable(monkey)) {
            StatusBus.log("monkey 启动 " + pkg);
            return new Outcome(true, "已通过 monkey 启动 " + pkg);
        }
        StatusBus.log("monkey 启动失败：" + monkey.summary());
        return new Outcome(false,
                "启动失败：系统可能拦截了后台启动（Android 10+）。请授予悬浮窗权限，或使用 root/su。");
    }
}
