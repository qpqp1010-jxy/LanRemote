package com.lanremote.protocol;

/** 应用图标帧的载荷编解码：2 字节包名长度 + 包名 UTF-8 + PNG 原始字节。 */
public final class IconCodec {
    public static final class Decoded {
        public final String pkg;
        public final byte[] png;

        public Decoded(String pkg, byte[] png) {
            this.pkg = pkg;
            this.png = png;
        }
    }

    private IconCodec() {
    }

    public static byte[] encode(String pkg, byte[] png) {
        byte[] name = Protocol.utf8(pkg == null ? "" : pkg);
        byte[] image = png == null ? FrameCodec.EMPTY : png;
        if (name.length > 0xFFFF) {
            throw new IllegalArgumentException("package name too long");
        }
        byte[] out = new byte[2 + name.length + image.length];
        out[0] = (byte) ((name.length >>> 8) & 0xFF);
        out[1] = (byte) (name.length & 0xFF);
        System.arraycopy(name, 0, out, 2, name.length);
        System.arraycopy(image, 0, out, 2 + name.length, image.length);
        return out;
    }

    /** 解析失败时返回 null，调用方直接丢弃该帧即可。 */
    public static Decoded decode(byte[] payload) {
        if (payload == null || payload.length < 3) {
            return null;
        }
        int nameLength = ((payload[0] & 0xFF) << 8) | (payload[1] & 0xFF);
        if (nameLength <= 0 || 2 + nameLength >= payload.length) {
            return null;
        }
        String pkg = Protocol.text(payload, 2, nameLength);
        int imageLength = payload.length - 2 - nameLength;
        byte[] png = new byte[imageLength];
        System.arraycopy(payload, 2 + nameLength, png, 0, imageLength);
        return new Decoded(pkg, png);
    }
}
