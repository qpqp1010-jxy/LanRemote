package com.lanremote.protocol;

/**
 * 帧类型。所有消息共用一条 TCP 连接，靠 type 区分内容。
 *
 * <pre>
 * 1 TEXT      文本指令/文本应答（UTF-8）
 * 2 APP_LIST  应用列表元数据（UTF-8 JSON）
 * 3 ICON      单个应用图标（pkgName 长度 + pkgName + PNG 字节）
 * 4 RESULT    指令执行结果 / 握手信息（UTF-8 JSON）
 * 5 PING      心跳请求（客户端定时发送）
 * 6 PONG      心跳应答（服务端立即返回）
 * </pre>
 */
public final class FrameType {
    public static final int TEXT = 1;
    public static final int APP_LIST = 2;
    public static final int ICON = 3;
    public static final int RESULT = 4;
    public static final int PING = 5;
    public static final int PONG = 6;

    private FrameType() {
    }
}
