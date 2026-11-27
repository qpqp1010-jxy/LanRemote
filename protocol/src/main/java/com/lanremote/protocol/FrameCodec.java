package com.lanremote.protocol;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 长度前缀分帧编解码，解决 TCP 粘包/半包问题。
 *
 * <pre>
 * +--------+------------------+-------------------+
 * | type   | payload length   | payload           |
 * | 1 byte | 4 byte, 大端     | length 个字节     |
 * +--------+------------------+-------------------+
 * </pre>
 *
 * 1) 先读 1 字节类型，再读 4 字节长度（覆盖所有 TCP 分片情况）；
 * 2) 长度上限 8MB，防止恶意/错乱数据把内存打爆；
 * 3) 每条消息是“一次写 + flush”，配合 FrameWriter 的 synchronized 保证多线程写不交错。
 */
public final class FrameCodec {
    public static final byte[] EMPTY = new byte[0];
    public static final int HEADER_SIZE = 5;
    public static final int MAX_PAYLOAD = 8 * 1024 * 1024;

    private FrameCodec() {
    }

    public static void write(OutputStream out, int type, byte[] payload) throws IOException {
        byte[] data = payload == null ? EMPTY : payload;
        if (data.length > MAX_PAYLOAD) {
            throw new IOException("payload too large: " + data.length);
        }
        byte[] header = new byte[HEADER_SIZE];
        header[0] = (byte) (type & 0xFF);
        header[1] = (byte) ((data.length >>> 24) & 0xFF);
        header[2] = (byte) ((data.length >>> 16) & 0xFF);
        header[3] = (byte) ((data.length >>> 8) & 0xFF);
        header[4] = (byte) (data.length & 0xFF);
        out.write(header);
        if (data.length > 0) {
            out.write(data);
        }
        out.flush();
    }

    /**
     * 读取一帧。
     *
     * @return null 表示对端已经优雅关闭（读到流结尾），而不是错误。
     */
    public static Frame read(InputStream in) throws IOException {
        int type = in.read();
        if (type < 0) {
            return null;
        }
        byte[] lenBuf = new byte[4];
        readFully(in, lenBuf);
        int length = ((lenBuf[0] & 0xFF) << 24)
                | ((lenBuf[1] & 0xFF) << 16)
                | ((lenBuf[2] & 0xFF) << 8)
                | (lenBuf[3] & 0xFF);
        if (length < 0 || length > MAX_PAYLOAD) {
            throw new IOException("bad frame length: " + length);
        }
        byte[] payload;
        if (length == 0) {
            payload = EMPTY;
        } else {
            payload = new byte[length];
            readFully(in, payload);
        }
        return new Frame(type, payload);
    }

    private static void readFully(InputStream in, byte[] buffer) throws IOException {
        int offset = 0;
        while (offset < buffer.length) {
            int read = in.read(buffer, offset, buffer.length - offset);
            if (read < 0) {
                throw new EOFException("connection closed while reading frame");
            }
            offset += read;
        }
    }
}
