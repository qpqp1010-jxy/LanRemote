package com.lanremote.host;

import android.content.Context;
import android.media.AudioManager;

import java.util.ArrayList;
import java.util.List;

/**
 * 音量控制。
 *
 * 优先走 shell（用户要求：media volume / input keyevent），因为部分定制 ROM 对
 * AudioManager 有额外限制；每执行一步都回读 getStreamVolume 验证是否真的生效，
 * 不生效就继续尝试下一种方案，最后才用 AudioManager 兜底。
 *
 * 说明：AOSP 的 shell 命令里 --stream 3 == STREAM_MUSIC；少数 ROM 的示例用 5，
 * 所以两条都尝试，并由调用方通过回读验证结果。
 */
public final class AudioController {
    private static final int STREAM = AudioManager.STREAM_MUSIC;
    private static final int ALT_STREAM = 5;

    private final AudioManager audioManager;
    private final boolean allowSu;

    public AudioController(Context context, boolean allowSu) {
        this.audioManager = (AudioManager) context.getApplicationContext()
                .getSystemService(Context.AUDIO_SERVICE);
        this.allowSu = allowSu;
    }

    public int maxIndex() {
        try {
            return Math.max(1, audioManager.getStreamMaxVolume(STREAM));
        } catch (Throwable t) {
            return 15;
        }
    }

    public int currentIndex() {
        try {
            return audioManager.getStreamVolume(STREAM);
        } catch (Throwable t) {
            return -1;
        }
    }

    public int currentPercent() {
        int index = currentIndex();
        if (index < 0) {
            return -1;
        }
        return Math.round(index * 100f / maxIndex());
    }

    /** @return 设置后的百分比；-1 表示完全失败。 */
    public synchronized int setPercent(int percent) {
        if (audioManager == null) {
            return -1;
        }
        if (percent < 0) {
            percent = 0;
        }
        if (percent > 100) {
            percent = 100;
        }
        int max = maxIndex();
        int target = Math.round(percent * max / 100f);
        if (currentIndex() == target) {
            return currentPercent();
        }

        // 1) Runtime.exec 优先
        List<String[]> commands = buildSetCommands(target, percent);
        for (int i = 0; i < commands.size(); i++) {
            String[] command = commands.get(i);
            ShellExecutor.Result result = ShellExecutor.runWithFallback(command, allowSu);
            if (ShellExecutor.isUsable(result) && waitForVolume(target)) {
                StatusBus.log("shell 设置音量成功：" + ShellExecutor.joinForShell(command));
                return currentPercent();
            }
            StatusBus.log("shell 设置音量未生效：" + ShellExecutor.joinForShell(command)
                    + " → " + result.summary());
        }

        // 2) AudioManager 兜底（普通 App 一般可用）
        try {
            audioManager.setStreamVolume(STREAM, target, 0);
            StatusBus.log("AudioManager 设置音量 " + target + "/" + max);
        } catch (Throwable t) {
            StatusBus.log("AudioManager 设置音量失败：" + t);
        }
        if (currentIndex() != target) {
            StatusBus.log("音量设置未生效（目标 " + target + "，实际 " + currentIndex() + "）");
            return -1;
        }
        return currentPercent();
    }

    /** @return 调节后的百分比；-1 表示失败。direction 取 +1 / -1。 */
    public synchronized int step(int direction) {
        int max = maxIndex();
        int current = currentIndex();
        if (current < 0) {
            return -1;
        }
        int target = current + (direction > 0 ? 1 : -1);
        if (target < 0) {
            target = 0;
        }
        if (target > max) {
            target = max;
        }
        if (target == current) {
            return currentPercent();
        }

        // 1) input keyevent 24 / 25
        String keyCode = direction > 0 ? "24" : "25";
        ShellExecutor.Result keyResult = ShellExecutor.runWithFallback(
                new String[]{"input", "keyevent", keyCode}, allowSu);
        if (ShellExecutor.isUsable(keyResult) && waitForVolume(target)) {
            StatusBus.log("input keyevent " + keyCode + " 调节音量成功");
            return currentPercent();
        }
        StatusBus.log("input keyevent " + keyCode + " 未生效：" + keyResult.summary());

        // 2) media volume --set
        int percent = Math.round(target * 100f / max);
        List<String[]> commands = buildSetCommands(target, percent);
        for (int i = 0; i < commands.size(); i++) {
            String[] command = commands.get(i);
            ShellExecutor.Result result = ShellExecutor.runWithFallback(command, allowSu);
            if (ShellExecutor.isUsable(result) && waitForVolume(target)) {
                StatusBus.log("shell 调节音量成功：" + ShellExecutor.joinForShell(command));
                return currentPercent();
            }
        }

        // 3) AudioManager 兜底
        try {
            audioManager.adjustStreamVolume(STREAM,
                    direction > 0 ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, 0);
            StatusBus.log("AudioManager adjustStreamVolume "
                    + (direction > 0 ? "RAISE" : "LOWER"));
        } catch (Throwable t) {
            StatusBus.log("AudioManager 调节音量失败：" + t);
        }
        if (currentIndex() == current) {
            StatusBus.log("音量调节未生效（仍为 " + current + "）");
            return -1;
        }
        return currentPercent();
    }

    private List<String[]> buildSetCommands(int index, int percent) {
        List<String[]> commands = new ArrayList<String[]>();
        String stream = String.valueOf(STREAM);
        String altStream = String.valueOf(ALT_STREAM);
        commands.add(new String[]{"media", "volume", "--stream", stream, "--set", String.valueOf(index)});
        commands.add(new String[]{"media", "volume", "--stream", stream, String.valueOf(index)});
        commands.add(new String[]{"media", "volume", "--stream", altStream, "--set", String.valueOf(index)});
        commands.add(new String[]{"media", "volume", "--stream", stream, "--set", String.valueOf(percent)});
        commands.add(new String[]{"cmd", "media_session", "volume", "--stream", stream,
                "--set", String.valueOf(index)});
        return commands;
    }

    private boolean waitForVolume(int target) {
        for (int i = 0; i < 6; i++) {
            if (currentIndex() == target) {
                return true;
            }
            try {
                Thread.sleep(60L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return currentIndex() == target;
    }
}
