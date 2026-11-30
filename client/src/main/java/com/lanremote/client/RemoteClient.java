package com.lanremote.client;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.lanremote.protocol.AppMeta;
import com.lanremote.protocol.Frame;
import com.lanremote.protocol.FrameCodec;
import com.lanremote.protocol.FrameType;
import com.lanremote.protocol.FrameWriter;
import com.lanremote.protocol.HelloInfo;
import com.lanremote.protocol.IconCodec;
import com.lanremote.protocol.JsonCodec;
import com.lanremote.protocol.Protocol;
import com.lanremote.protocol.ResultPayload;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.NoRouteToHostException;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * 控制端 Socket 客户端（进程内单例，Activity 旋转不重连）。
 *
 * 线程模型：
 *  - connect() 立刻返回，真正的 socket.connect 在 "lan-connect" 线程；
 *  - 读帧在 "lan-reader" 线程；
 *  - 所有指令写 Socket 都在 "lan-writer" 单线程（按钮点击只入队，避免主线程网络操作
 *    触发 NetworkOnMainThreadException 直接闪退）；
 *  - "lan-heartbeat" 每 10s 发 PING，35s 收不到任何数据判定掉线；
 *  - 所有 Listener 回调都被 post 到主线程。
 *
 * generation 用来丢弃“上一次连接”的迟到回调，避免旧连接的错误覆盖新连接状态。
 */
public final class RemoteClient {

    private static final String TAG = "LanRemoteClient";
    private static final int CONNECT_TIMEOUT_MS = 6000;
    private static final int HANDSHAKE_TIMEOUT_MS = 8000;

    public interface Listener {
        void onConnected(String host, int port, HelloInfo hello);

        void onDisconnected(String reason);

        void onError(String message);

        void onLog(String line);

        void onAppList(List<AppMeta> apps, String device);

        void onIcon(String pkg, byte[] png);

        void onAppsDone(int count);

        void onResult(ResultPayload result);
    }

    private static final RemoteClient INSTANCE = new RemoteClient();

    public static RemoteClient get() {
        return INSTANCE;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<Listener>();

    private Socket socket;
    private FrameWriter writer;
    private Thread readerThread;
    private ScheduledExecutorService heartbeat;

    private volatile boolean connected;
    private volatile boolean connecting;
    private volatile boolean closing;
    private volatile long lastPongAt;
    private volatile String host = "";
    private volatile int port = Protocol.DEFAULT_PORT;
    private volatile String deviceName = "";
    private int generation;

    /** 单线程写队列：保证指令顺序，且绝不在主线程做 Socket 写。 */
    private final ExecutorService writeExecutor = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "lan-writer");
            thread.setDaemon(true);
            return thread;
        }
    });

    private RemoteClient() {
    }

    public void addListener(Listener listener) {
        if (listener != null) {
            listeners.addIfAbsent(listener);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public boolean isConnected() {
        return connected;
    }

    public boolean isConnecting() {
        return connecting;
    }

    public String getHost() {
        return host;
    }

    public int getPort() {
        return port;
    }

    public String getDeviceName() {
        return deviceName;
    }

    // ------------------------------------------------------------------
    // 连接 / 断开
    // ------------------------------------------------------------------

    public void connect(final String host, final int port) {
        final int gen;
        synchronized (this) {
            teardownLocked();
            gen = ++generation;
            this.host = host == null ? "" : host.trim();
            this.port = port;
            this.deviceName = "";
            this.connected = false;
            this.connecting = true;
            this.closing = false;
        }
        postLog("正在连接 " + this.host + ":" + port);
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                doConnect(host == null ? "" : host.trim(), port, gen);
            }
        }, "lan-connect");
        thread.setDaemon(true);
        thread.start();
    }

    public void disconnect() {
        boolean wasConnected;
        synchronized (this) {
            wasConnected = connected;
            ++generation;
            teardownLocked();
        }
        dispatchDisconnected(wasConnected ? "已断开连接" : "已取消连接");
    }

    public boolean sendCommand(final String command) {
        if (command == null || command.length() == 0) {
            return false;
        }
        final FrameWriter currentWriter;
        final int gen;
        synchronized (this) {
            currentWriter = connected ? writer : null;
            gen = generation;
        }
        if (currentWriter == null) {
            dispatchError("尚未连接被控端");
            return false;
        }
        try {
            writeExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        currentWriter.writeText(command);
                        postLog("→ " + command);
                    } catch (IOException e) {
                        connectionLost(gen, "发送失败：" + e.getMessage());
                    }
                }
            });
            return true;
        } catch (RejectedExecutionException e) {
            dispatchError("发送队列已关闭");
            return false;
        }
    }

    public boolean requestAppList() {
        return sendCommand(Protocol.CMD_LIST_APPS);
    }

    // ------------------------------------------------------------------
    // 内部：连接流程
    // ------------------------------------------------------------------

    private void doConnect(String targetHost, int targetPort, int gen) {
        Socket newSocket = null;
        try {
            newSocket = new Socket();
            newSocket.setTcpNoDelay(true);
            newSocket.setKeepAlive(true);
            newSocket.connect(new InetSocketAddress(targetHost, targetPort), CONNECT_TIMEOUT_MS);
            newSocket.setSoTimeout(HANDSHAKE_TIMEOUT_MS);

            InputStream in = new BufferedInputStream(newSocket.getInputStream());
            FrameWriter frameWriter = new FrameWriter(new BufferedOutputStream(newSocket.getOutputStream()));
            synchronized (this) {
                if (gen != generation) {
                    closeQuietly(newSocket);
                    return;
                }
                socket = newSocket;
                writer = frameWriter;
                lastPongAt = System.currentTimeMillis();
            }
            postLog("TCP 已连接，等待被控端握手…");

            final Socket sessionSocket = newSocket;
            final InputStream sessionInput = in;
            final int sessionGen = gen;
            Thread thread = new Thread(new Runnable() {
                @Override
                public void run() {
                    readLoop(sessionSocket, sessionInput, sessionGen);
                }
            }, "lan-reader");
            thread.setDaemon(true);
            synchronized (this) {
                readerThread = thread;
            }
            thread.start();
        } catch (UnknownHostException e) {
            failConnect(gen, "无法解析主机名：" + targetHost);
        } catch (ConnectException e) {
            failConnect(gen, "连接被拒绝：请确认被控端 IP/端口正确，且被控端服务已启动");
        } catch (NoRouteToHostException e) {
            failConnect(gen, "网络不可达：请确认手机与被控端在同一局域网");
        } catch (SocketTimeoutException e) {
            failConnect(gen, "连接超时：请检查 IP、Wi-Fi 与路由器 AP 隔离设置");
        } catch (IOException e) {
            failConnect(gen, "连接失败：" + e.getClass().getSimpleName() + " " + e.getMessage());
        } catch (Throwable t) {
            failConnect(gen, "连接异常：" + t);
        }
    }

    private void readLoop(Socket sessionSocket, InputStream in, int gen) {
        boolean firstFrame = true;
        try {
            while (true) {
                if (!isCurrent(gen)) {
                    return;
                }
                Frame frame = FrameCodec.read(in);
                if (frame == null) {
                    connectionLost(gen, "被控端已关闭连接");
                    return;
                }
                if (!isCurrent(gen)) {
                    return;
                }
                lastPongAt = System.currentTimeMillis();
                if (firstFrame) {
                    firstFrame = false;
                    try {
                        sessionSocket.setSoTimeout(0);
                    } catch (IOException ignored) {
                    }
                }
                handleFrame(frame, gen);
            }
        } catch (SocketTimeoutException e) {
            failConnect(gen, "握手超时：被控端未返回 HELLO");
        } catch (SocketException e) {
            if (isCurrent(gen)) {
                connectionLost(gen, "连接已中断：" + e.getMessage());
            }
        } catch (IOException e) {
            if (isCurrent(gen)) {
                connectionLost(gen, "读取失败：" + e.getMessage());
            }
        } catch (Throwable t) {
            if (isCurrent(gen)) {
                connectionLost(gen, "连接异常：" + t);
            }
        }
    }

    private void handleFrame(Frame frame, int gen) {
        switch (frame.type) {
            case FrameType.RESULT: {
                String json = Protocol.text(frame.payload);
                ResultPayload result = JsonCodec.decodeResult(json);
                if (result == null) {
                    postLog("无法解析的 RESULT 帧：" + abbreviate(json));
                    return;
                }
                if (Protocol.CMD_HELLO.equalsIgnoreCase(result.cmd)) {
                    if (!result.ok) {
                        failConnect(gen, result.msg.length() == 0 ? "被控端拒绝连接" : result.msg);
                        return;
                    }
                    HelloInfo hello = JsonCodec.decodeHello(json);
                    synchronized (this) {
                        if (gen != generation) {
                            return;
                        }
                        deviceName = hello == null ? "" : hello.device;
                        connected = true;
                        connecting = false;
                        startHeartbeatLocked();
                    }
                    postLog("握手成功：" + (hello == null ? "?" : hello.toString()));
                    dispatchConnected(hello);
                } else if (Protocol.CMD_LIST_APPS.equalsIgnoreCase(result.cmd)
                        && Protocol.MSG_APPS_DONE.equalsIgnoreCase(result.msg)) {
                    dispatchAppsDone(result.hasValue ? result.value : 0);
                } else {
                    dispatchResult(result);
                }
                break;
            }
            case FrameType.APP_LIST: {
                List<AppMeta> apps = JsonCodec.decodeAppList(Protocol.text(frame.payload));
                dispatchAppList(apps, deviceName);
                break;
            }
            case FrameType.ICON: {
                IconCodec.Decoded decoded = IconCodec.decode(frame.payload);
                if (decoded != null) {
                    dispatchIcon(decoded.pkg, decoded.png);
                }
                break;
            }
            case FrameType.PING: {
                sendRaw(FrameType.PONG, FrameCodec.EMPTY);
                break;
            }
            case FrameType.PONG: {
                break;
            }
            case FrameType.TEXT: {
                postLog("← " + Protocol.text(frame.payload));
                break;
            }
            default: {
                postLog("未知帧类型：" + frame.type);
                break;
            }
        }
    }

    private void sendRaw(int type, byte[] payload) {
        FrameWriter currentWriter;
        synchronized (this) {
            currentWriter = writer;
        }
        if (currentWriter == null) {
            return;
        }
        try {
            currentWriter.write(type, payload);
        } catch (IOException e) {
            connectionLost(generationSnapshot(), "发送失败：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // 心跳
    // ------------------------------------------------------------------

    private void startHeartbeatLocked() {
        if (heartbeat != null) {
            return;
        }
        final ScheduledExecutorService service = Executors.newSingleThreadScheduledExecutor(
                new ThreadFactory() {
                    @Override
                    public Thread newThread(Runnable runnable) {
                        Thread thread = new Thread(runnable, "lan-heartbeat");
                        thread.setDaemon(true);
                        return thread;
                    }
                });
        heartbeat = service;
        service.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                heartbeatTick();
            }
        }, Protocol.HEARTBEAT_INTERVAL_MS, Protocol.HEARTBEAT_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    private void heartbeatTick() {
        if (!connected) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastPongAt > Protocol.HEARTBEAT_TIMEOUT_MS) {
            connectionLost(generationSnapshot(), "心跳超时：被控端无响应，连接已断开");
            return;
        }
        FrameWriter currentWriter;
        int gen;
        synchronized (this) {
            currentWriter = writer;
            gen = generation;
        }
        if (currentWriter == null) {
            return;
        }
        try {
            currentWriter.writeText(Protocol.CMD_PING);
        } catch (IOException e) {
            connectionLost(gen, "心跳发送失败：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // 收尾
    // ------------------------------------------------------------------

    private void closeQuietly(Socket target) {
        if (target != null) {
            try {
                target.close();
            } catch (IOException ignored) {
            }
        }
    }

    private synchronized int generationSnapshot() {
        return generation;
    }

    private synchronized boolean isCurrent(int gen) {
        return gen == generation && !closing;
    }

    private void failConnect(int gen, String message) {
        synchronized (this) {
            if (gen != generation) {
                return;
            }
            teardownLocked();
        }
        postLog(message);
        dispatchError(message);
    }

    private void connectionLost(int gen, String reason) {
        boolean wasActive;
        synchronized (this) {
            if (gen != generation) {
                return;
            }
            wasActive = connected || connecting;
            ++generation;
            teardownLocked();
        }
        postLog(reason);
        if (wasActive) {
            dispatchDisconnected(reason);
        } else {
            dispatchError(reason);
        }
    }

    /** 必须在 synchronized(this) 中调用（connect/disconnect/内部收尾都持有锁）。 */
    private void teardownLocked() {
        closing = true;
        connected = false;
        connecting = false;
        FrameWriter currentWriter = writer;
        writer = null;
        if (currentWriter != null) {
            currentWriter.closeQuietly();
        }
        Socket currentSocket = socket;
        socket = null;
        closeQuietly(currentSocket);
        ScheduledExecutorService service = heartbeat;
        heartbeat = null;
        if (service != null) {
            service.shutdownNow();
        }
        Thread thread = readerThread;
        readerThread = null;
        if (thread != null) {
            thread.interrupt();
        }
    }

    // ------------------------------------------------------------------
    // 主线程回调
    // ------------------------------------------------------------------

    private void dispatchConnected(final HelloInfo hello) {
        final String currentHost = host;
        final int currentPort = port;
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener listener : listeners) {
                    try {
                        listener.onConnected(currentHost, currentPort, hello);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    private void dispatchDisconnected(final String reason) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener listener : listeners) {
                    try {
                        listener.onDisconnected(reason);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    private void dispatchError(final String message) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener listener : listeners) {
                    try {
                        listener.onError(message);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    private void dispatchResult(final ResultPayload result) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener listener : listeners) {
                    try {
                        listener.onResult(result);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    private void dispatchAppList(final List<AppMeta> apps, final String device) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener listener : listeners) {
                    try {
                        listener.onAppList(apps, device);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    private void dispatchIcon(final String pkg, final byte[] png) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener listener : listeners) {
                    try {
                        listener.onIcon(pkg, png);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    private void dispatchAppsDone(final int count) {
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener listener : listeners) {
                    try {
                        listener.onAppsDone(count);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    private void postLog(String message) {
        if (message == null) {
            return;
        }
        Log.d(TAG, message);
        final String line = message;
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener listener : listeners) {
                    try {
                        listener.onLog(line);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    private static String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= 120 ? text : text.substring(0, 120) + "…";
    }
}
