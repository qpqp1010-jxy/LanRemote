package com.lanremote.protocol;

/** HELLO 回包：被控端设备名 + 局域网 IP + 端口 + 协议版本。 */
public final class HelloInfo {
    public final String device;
    public final String ip;
    public final int port;
    public final int version;

    public HelloInfo(String device, String ip, int port, int version) {
        this.device = device == null ? "" : device;
        this.ip = ip == null ? "" : ip;
        this.port = port;
        this.version = version;
    }

    @Override
    public String toString() {
        return device + " @ " + ip + ':' + port + " (v" + version + ')';
    }
}
