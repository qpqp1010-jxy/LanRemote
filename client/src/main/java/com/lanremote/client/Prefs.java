package com.lanremote.client;

import android.content.Context;
import android.content.SharedPreferences;

import com.lanremote.protocol.Protocol;

/** 控制端本地配置：记住上次连接成功的 IP 和端口。 */
final class Prefs {
    private static final String FILE = "lan_remote_client";
    private static final String K_IP = "last_ip";
    private static final String K_PORT = "last_port";

    private final SharedPreferences sp;

    Prefs(Context context) {
        sp = context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    String getIp() {
        return sp.getString(K_IP, "");
    }

    int getPort() {
        int port = sp.getInt(K_PORT, Protocol.DEFAULT_PORT);
        return (port <= 0 || port > 65535) ? Protocol.DEFAULT_PORT : port;
    }

    void save(String ip, int port) {
        sp.edit().putString(K_IP, ip == null ? "" : ip).putInt(K_PORT, port).apply();
    }
}
