package com.lanremote.host;

import android.content.Context;
import android.content.SharedPreferences;

import com.lanremote.protocol.Protocol;

/** 被控端本地配置：端口 / 是否允许 su / 是否开机自启。 */
public final class Prefs {
    private static final String FILE = "lan_remote_host";
    private static final String K_PORT = "port";
    private static final String K_ALLOW_SU = "allow_su";
    private static final String K_AUTO_START = "auto_start";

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
}
