package com.lanremote.host;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.os.Build;
import android.view.accessibility.AccessibilityEvent;

/**
 * 无 root 时的按键兜底：通过无障碍服务执行全局动作
 * （返回、主页、最近任务、锁屏/电源菜单）。
 *
 * 需要用户在系统设置里手动开启本服务；开启后 CommandProcessor 会在
 * `input keyevent` 因 INJECT_EVENTS 权限失败时自动改用这里。
 */
public class KeyAccessibilityService extends AccessibilityService {
    private static volatile KeyAccessibilityService instance;

    public static boolean isReady() {
        return instance != null;
    }

    /** globalAction 取 AccessibilityService.GLOBAL_ACTION_*；返回是否真正执行。 */
    public static boolean perform(int globalAction) {
        if (Build.VERSION.SDK_INT < 16 || globalAction <= 0) {
            return false;
        }
        KeyAccessibilityService service = instance;
        if (service == null) {
            return false;
        }
        try {
            return service.performGlobalAction(globalAction);
        } catch (Throwable t) {
            StatusBus.log("无障碍全局动作失败：" + t);
            return false;
        }
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        StatusBus.log("无障碍按键服务已开启");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // 只执行全局动作，不读取窗口内容
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(Intent intent) {
        instance = null;
        StatusBus.log("无障碍按键服务已关闭");
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        instance = null;
        super.onDestroy();
    }
}
