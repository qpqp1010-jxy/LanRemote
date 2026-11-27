package com.lanremote.host;

import android.content.Context;

import com.lanremote.protocol.AppMeta;
import com.lanremote.protocol.JsonCodec;
import com.lanremote.protocol.KeyCodes;
import com.lanremote.protocol.Protocol;

import java.util.List;
import java.util.Locale;

/**
 * 指令分发。运行在 ServerEngine 的单线程执行器中：
 * 同一时刻只有一条指令在执行，回包顺序与请求顺序一致。
 */
public final class CommandProcessor {
    /** 应用列表最多附带多少个图标，防止列表过长把连接塞满（元数据不受限）。 */
    private static final int MAX_ICON_APPS = 600;

    private final boolean allowSu;
    private final AppRepository appRepository;
    private final AudioController audioController;
    private final AppLauncher appLauncher;

    public CommandProcessor(Context context, boolean allowSu) {
        Context appContext = context.getApplicationContext();
        this.allowSu = allowSu;
        this.appRepository = new AppRepository(appContext);
        this.audioController = new AudioController(appContext, allowSu);
        this.appLauncher = new AppLauncher(appContext, allowSu);
    }

    public void handle(ClientSession session, String raw) {
        if (session == null) {
            return;
        }
        String command = raw == null ? "" : raw.trim();
        if (command.length() == 0) {
            return;
        }
        String upper = command.toUpperCase(Locale.US);
        try {
            if (Protocol.CMD_VOL_UP.equals(upper)) {
                handleVolumeStep(session, true);
                return;
            }
            if (Protocol.CMD_VOL_DOWN.equals(upper)) {
                handleVolumeStep(session, false);
                return;
            }
            if (Protocol.CMD_VOL_GET.equals(upper)) {
                int percent = audioController.currentPercent();
                session.sendResult(percent >= 0, Protocol.CMD_VOL_GET,
                        percent >= 0 ? ("当前音量 " + percent + "%") : "读取音量失败", percent);
                return;
            }
            if (upper.startsWith(Protocol.CMD_VOL_SET_PREFIX)) {
                handleVolumeSet(session, command);
                return;
            }
            if (Protocol.CMD_LIST_APPS.equals(upper)) {
                handleListApps(session);
                return;
            }
            if (upper.startsWith(Protocol.CMD_LAUNCH_PREFIX)) {
                handleLaunch(session, command);
                return;
            }
            if (upper.startsWith(Protocol.CMD_KEY_PREFIX)) {
                handleKey(session, command);
                return;
            }
            if (Protocol.CMD_PING.equals(upper)) {
                session.sendPong();
                return;
            }
            session.sendResult(false, command, "未知指令：" + command);
        } catch (Throwable t) {
            StatusBus.log("指令执行异常：" + t);
            session.sendResult(false, command, "执行异常：" + t);
        }
    }

    private void handleVolumeStep(ClientSession session, boolean up) {
        int percent = audioController.step(up ? 1 : -1);
        boolean ok = percent >= 0;
        session.sendResult(ok, up ? Protocol.CMD_VOL_UP : Protocol.CMD_VOL_DOWN,
                ok ? ("当前音量 " + percent + "%") : "音量调节失败", percent);
    }

    private void handleVolumeSet(ClientSession session, String command) {
        String arg = command.substring(Protocol.CMD_VOL_SET_PREFIX.length()).trim();
        int percent;
        try {
            percent = Integer.parseInt(arg);
        } catch (NumberFormatException e) {
            session.sendResult(false, "VOL_SET", "音量参数不合法：" + arg);
            return;
        }
        if (percent < 0) {
            percent = 0;
        }
        if (percent > 100) {
            percent = 100;
        }
        int actual = audioController.setPercent(percent);
        session.sendResult(actual >= 0, "VOL_SET",
                actual >= 0 ? ("音量已设置为 " + actual + "%") : "音量设置失败", actual);
    }

    private void handleListApps(ClientSession session) {
        long start = System.currentTimeMillis();
        List<AppMeta> apps = appRepository.listLaunchableApps();
        StatusBus.log("扫描到可启动应用 " + apps.size() + " 个，开始回传（元数据 + 图标）");
        if (!session.sendAppList(JsonCodec.encodeAppList(apps, DeviceInfo.getDeviceName()))) {
            return;
        }
        int iconCount = 0;
        int limit = Math.min(apps.size(), MAX_ICON_APPS);
        for (int i = 0; i < limit; i++) {
            if (session.isClosed()) {
                return;
            }
            AppMeta app = apps.get(i);
            byte[] png = appRepository.loadIconPng(app.pkg);
            if (png == null) {
                continue;
            }
            if (!session.sendIcon(app.pkg, png)) {
                return;
            }
            iconCount++;
        }
        StatusBus.log("应用列表回传完成：" + apps.size() + " 个元数据，" + iconCount + " 个图标，耗时 "
                + (System.currentTimeMillis() - start) + "ms");
        session.sendResult(true, Protocol.CMD_LIST_APPS, Protocol.MSG_APPS_DONE, apps.size());
    }

    private void handleLaunch(ClientSession session, String command) {
        String pkg = command.substring(Protocol.CMD_LAUNCH_PREFIX.length()).trim();
        AppLauncher.Outcome outcome = appLauncher.launch(pkg);
        session.sendResult(outcome.ok, "LAUNCH", outcome.message);
    }

    private void handleKey(ClientSession session, String command) {
        String token = command.substring(Protocol.CMD_KEY_PREFIX.length()).trim();
        int code = KeyCodes.parse(token);
        if (code < 0) {
            session.sendResult(false, "KEY", "无法识别的按键：" + token);
            return;
        }
        ShellExecutor.Result result = ShellExecutor.runWithFallback(
                new String[]{"input", "keyevent", String.valueOf(code)}, allowSu);
        boolean ok = ShellExecutor.isUsable(result);
        session.sendResult(ok, "KEY",
                ok ? ("已发送按键 " + code) : ("按键注入失败：" + result.summary()), code);
    }
}
