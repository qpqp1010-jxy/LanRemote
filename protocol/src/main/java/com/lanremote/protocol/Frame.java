package com.lanremote.protocol;

/** 一个完整的应用层帧：类型 + 载荷。 */
public final class Frame {
    public final int type;
    public final byte[] payload;

    public Frame(int type, byte[] payload) {
        this.type = type;
        this.payload = payload == null ? FrameCodec.EMPTY : payload;
    }

    @Override
    public String toString() {
        return "Frame{type=" + type + ", bytes=" + payload.length + '}';
    }
}
