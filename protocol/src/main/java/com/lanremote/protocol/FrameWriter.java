package com.lanremote.protocol;

import java.io.IOException;
import java.io.OutputStream;

/**
 * 线程安全的帧写出器：服务端会同时从“读线程（回 PONG）”和“指令执行线程（回结果/图标）”
 * 写同一条连接，synchronized 保证一个帧不会被另一个帧插队。
 */
public final class FrameWriter {
    private final OutputStream out;

    public FrameWriter(OutputStream out) {
        this.out = out;
    }

    public synchronized void write(int type, byte[] payload) throws IOException {
        FrameCodec.write(out, type, payload);
    }

    public synchronized void writeText(String text) throws IOException {
        FrameCodec.write(out, FrameType.TEXT, Protocol.utf8(text));
    }

    public synchronized void closeQuietly() {
        try {
            out.close();
        } catch (IOException ignored) {
        }
    }
}
