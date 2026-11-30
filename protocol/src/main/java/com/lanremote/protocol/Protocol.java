package com.lanremote.protocol;

import java.nio.charset.Charset;

/** 协议常量：所有指令字面量集中在这里，两端不会写出不一致的字符串。 */
public final class Protocol {
    /** 协议版本，放在 HELLO 回包里，便于以后做兼容判断。 */
    public static final int VERSION = 1;

    /** 默认监听端口（>1024，避免与系统服务冲突）。 */
    public static final int DEFAULT_PORT = 8899;

    /** 客户端心跳间隔。 */
    public static final int HEARTBEAT_INTERVAL_MS = 10000;
    /**
     * 客户端多久收不到任何数据就判定连接死亡。
     * 放宽到 5 分钟：控制端在后台/息屏时心跳可能被系统延迟，太短会误判掉线。
     */
    public static final int HEARTBEAT_TIMEOUT_MS = 300000;
    /**
     * 服务端单次 read 的超时（客户端每 10s 有 PING；放宽到 15 分钟，
     * 避免控制端后台被冻结时被误判为掉线）。
     */
    public static final int SERVER_READ_TIMEOUT_MS = 900000;

    public static final String CMD_HELLO = "HELLO";
    public static final String CMD_PING = "PING";
    public static final String CMD_PONG = "PONG";

    public static final String CMD_VOL_UP = "VOL_UP";
    public static final String CMD_VOL_DOWN = "VOL_DOWN";
    public static final String CMD_VOL_GET = "VOL_GET";
    public static final String CMD_VOL_SET_PREFIX = "VOL_SET:";

    public static final String CMD_LIST_APPS = "LIST_APPS";
    public static final String CMD_LAUNCH_PREFIX = "LAUNCH:";
    public static final String CMD_KEY_PREFIX = "KEY:";

    /** LIST_APPS 全部回包发送完成时，RESULT 里的 msg 值。 */
    public static final String MSG_APPS_DONE = "APPS_DONE";

    private static final Charset UTF8 = Charset.forName("UTF-8");

    private Protocol() {
    }

    public static byte[] utf8(String text) {
        return text == null ? new byte[0] : text.getBytes(UTF8);
    }

    public static String text(byte[] bytes) {
        return bytes == null ? "" : new String(bytes, UTF8);
    }

    public static String text(byte[] bytes, int offset, int length) {
        return bytes == null ? "" : new String(bytes, offset, length, UTF8);
    }
}
