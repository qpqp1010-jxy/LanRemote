package com.lanremote.host;

import android.content.Context;
import android.content.SharedPreferences;

import com.lanremote.protocol.Protocol;

/** 被控端本地配置：端口 / 是否允许 su / 是否开机自启 / 是否自动重启 / 是否应运行。 */
public final class Prefs {
    private static final String FILE = "lan_remote_host";
    private static final String K_PORT = "port";
    private static final String K_ALLOW_SU = "allow_su";
    private static final String K_AUTO_START = "auto_start";
    private static final String K_AUTO_RESTART = "auto_restart";
    private static final String K_SERVICE_SHOULD_RUN = "service_should_run";

    private final SharedPreferences sp;

    public Prefs(Context context) {
        sp = context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public int getPort() {
        int port = sp.getInt(K_PORT, Protocol.DEFAULT_PORT);
        return (port < 1024 || port > 65535) ? Protocol.DEFAULT_PORT : port;
    }

    public void setPort(int port) {
        sp.edit().putInt(K_PORT, port).apply();
    }

    public boolean isAllowSu() {
        return sp.getBoolean(K_ALLOW_SU, false);
    }

    public void setAllowSu(boolean allow) {
        sp.edit().putBoolean(K_ALLOW_SU, allow).apply();
    }

    public boolean isAutoStart() {
        return sp.getBoolean(K_AUTO_START, true);
    }

    public void setAutoStart(boolean autoStart) {
        sp.edit().putBoolean(K_AUTO_START, autoStart).apply();
    }

    /** 被停止后是否自动重启（默认开启）。 */
    public boolean isAutoRestart() {
        return sp.getBoolean(K_AUTO_RESTART, true);
    }

    public void setAutoRestart(boolean autoRestart) {
        sp.edit().putBoolean(K_AUTO_RESTART, autoRestart).apply();
    }

    /**
     * 用户是否期望服务处于运行状态：点「启动服务」置 true，点「停止服务」置 false。
     * 看门狗只在 true 时才会自动拉起，避免用户主动停止后又被拉起。
     */
    public boolean isServiceRunning() {
        return sp.getBoolean(K_SERVICE_SHOULD_RUN, false);
    }

    public void setServiceRunning(boolean running) {
        sp.edit().putBoolean(K_SERVICE_SHOULD_RUN, running).commit();
    }
}
