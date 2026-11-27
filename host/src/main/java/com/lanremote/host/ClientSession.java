package com.lanremote.host;

import com.lanremote.protocol.Frame;
import com.lanremote.protocol.FrameCodec;
import com.lanremote.protocol.FrameType;
import com.lanremote.protocol.FrameWriter;
import com.lanremote.protocol.IconCodec;
import com.lanremote.protocol.JsonCodec;
import com.lanremote.protocol.Protocol;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;

/**
 * 一个控制端连接 = 一个 ClientSession（支持多会话并存）。
 *
 * 读线程：只做“读帧 + 分发”（PING 立即回 PONG；文本指令交给本会话的单线程队列）。
 * 写：FrameWriter 内部 synchronized，读线程回 PONG 与执行线程回结果不会互相打断帧。
 */
final class ClientSession {
    interface Callbacks {
        void onText(ClientSession session, String text);

        void onSessionClosed(ClientSession session, String reason);

        void log(String message);
    }

    private final Socket socket;
    private final String remote;
    private final Callbacks callbacks;
    private final String localIp;
    private final int port;
    private final InputStream input;
    private final FrameWriter writer;
    private final ExecutorService commandExecutor;
    private volatile boolean closed;

    ClientSession(Socket socket, String remote, Callbacks callbacks, String localIp, int port)
            throws IOException {
        this.socket = socket;
        this.remote = remote;
        this.callbacks = callbacks;
        this.localIp = localIp;
        this.port = port;
        this.input = new BufferedInputStream(socket.getInputStream());
        this.writer = new FrameWriter(new BufferedOutputStream(socket.getOutputStream()));
        this.commandExecutor = Executors.newSingleThreadExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, "lan-cmd");
                thread.setDaemon(true);
                return thread;
            }
        });
    }

    void start() {
        sendHello();
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                readLoop();
            }
        }, "lan-session");
        thread.setDaemon(true);
        thread.start();
    }

    boolean isClosed() {
        return closed;
    }

    String getRemote() {
        return remote;
    }

    /** 交给本会话的单线程队列执行：同一客户端保序，不同客户端互不阻塞。 */
    void execute(Runnable task) {
        if (closed) {
            return;
        }
        try {
            commandExecutor.execute(task);
        } catch (RejectedExecutionException e) {
            callbacks.log("指令队列已关闭，丢弃任务");
        }
    }

    private void readLoop() {
        try {
            while (!closed) {
                Frame frame = FrameCodec.read(input);
                if (frame == null) {
                    close("控制端正常关闭连接");
                    return;
                }
                handle(frame);
            }
        } catch (SocketTimeoutException e) {
            close("控制端 " + (Protocol.SERVER_READ_TIMEOUT_MS / 1000) + " 秒无数据，判定掉线");
        } catch (IOException e) {
            close("读取失败：" + e.getMessage());
        } catch (Throwable t) {
            close("会话异常：" + t);
        }
    }

    private void handle(Frame frame) {
        switch (frame.type) {
            case FrameType.TEXT: {
                String text = Protocol.text(frame.payload).trim();
                if (text.length() == 0) {
                    return;
                }
                if (Protocol.CMD_PING.equalsIgnoreCase(text)) {
                    sendPong();
                    return;
                }
                if (Protocol.CMD_HELLO.equalsIgnoreCase(text)) {
                    sendHello();
                    return;
                }
                callbacks.log("← " + text);
                callbacks.onText(this, text);
                break;
            }
            case FrameType.PING: {
                sendPong();
                break;
            }
            case FrameType.PONG: {
                break;
            }
            default: {
                sendResult(false, "FRAME", "不支持的帧类型：" + frame.type);
                break;
            }
        }
    }

    void sendHello() {
        String json = JsonCodec.encodeHello(DeviceInfo.getDeviceName(), localIp, port,
                Protocol.VERSION);
        send(FrameType.RESULT, Protocol.utf8(json));
    }

    void sendPong() {
        send(FrameType.PONG, FrameCodec.EMPTY);
    }

    boolean send(int type, byte[] payload) {
        if (closed) {
            return false;
        }
        try {
            writer.write(type, payload);
            return true;
        } catch (IOException e) {
            close("发送失败：" + e.getMessage());
            return false;
        }
    }

    boolean sendAppList(String json) {
        return send(FrameType.APP_LIST, Protocol.utf8(json));
    }

    boolean sendIcon(String pkg, byte[] png) {
        return send(FrameType.ICON, IconCodec.encode(pkg, png));
    }

    void sendResult(boolean ok, String cmd, String msg) {
        sendResult(ok, cmd, msg, 0, false);
    }

    void sendResult(boolean ok, String cmd, String msg, int value) {
        sendResult(ok, cmd, msg, value, true);
    }

    void sendResult(boolean ok, String cmd, String msg, int value, boolean hasValue) {
        byte[] json = Protocol.utf8(JsonCodec.encodeResult(ok, cmd, msg, value, hasValue));
        send(FrameType.RESULT, json);
    }

    synchronized void close(String reason) {
        if (closed) {
            return;
        }
        closed = true;
        try {
            socket.close();
        } catch (IOException ignored) {
        }
        commandExecutor.shutdownNow();
        callbacks.onSessionClosed(this, reason);
    }

    @Override
    public String toString() {
        return "ClientSession{" + remote + '}';
    }
}
