package com.lanremote.host;

import android.content.Context;

import com.lanremote.protocol.FrameType;
import com.lanremote.protocol.FrameWriter;
import com.lanremote.protocol.JsonCodec;
import com.lanremote.protocol.Protocol;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * TCP Server 主体：
 *  - ServerSocket 绑定 0.0.0.0:port，支持多个控制端同时在线（默认最多 8 个）；
 *  - 每个 ClientSession 自带读线程和独立的单线程指令队列，会话之间互不阻塞；
 *  - 应用列表/图标、音量、启动器在 engine 内共享（见 AppRepository / AudioController）；
 *  - 所有网络操作都在工作线程，绝不在主线程。
 */
public final class ServerEngine implements ClientSession.Callbacks {
    private static final int MAX_CLIENTS = 8;

    private final Context context;
    private final int port;
    private final String localIp;
    private final CommandProcessor processor;
    private final CopyOnWriteArrayList<ClientSession> sessions =
            new CopyOnWriteArrayList<ClientSession>();

    private ServerSocket serverSocket;
    private Thread acceptThread;
    private volatile boolean running;

    public ServerEngine(Context context, int port, boolean allowSu) {
        this.context = context.getApplicationContext();
        this.port = port;
        this.localIp = DeviceInfo.getLocalIp(this.context);
        this.processor = new CommandProcessor(this.context, allowSu);
    }

    public int getPort() {
        return port;
    }

    public boolean isRunning() {
        return running;
    }

    public boolean start() {
        ServerSocket socket;
        try {
            socket = new ServerSocket();
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(port), 20);
        } catch (IOException e) {
            StatusBus.log("绑定端口 " + port + " 失败：" + e.getMessage());
            StatusBus.setRunning(false, port, "端口 " + port + " 绑定失败：" + e.getMessage());
            return false;
        }
        serverSocket = socket;
        running = true;
        StatusBus.log("TCP Server 已启动 0.0.0.0:" + port + "，本机 IP " + localIp
                + "，设备 " + DeviceInfo.getDeviceName());
        StatusBus.setRunning(true, port, "");
        acceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                acceptLoop();
            }
        }, "lan-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
        return true;
    }

    private void acceptLoop() {
        while (running) {
            Socket socket;
            try {
                ServerSocket server = serverSocket;
                if (server == null) {
                    break;
                }
                socket = server.accept();
            } catch (IOException e) {
                if (running) {
                    StatusBus.log("accept 异常：" + e.getMessage());
                }
                break;
            }
            String remote;
            try {
                remote = socket.getInetAddress().getHostAddress() + ":" + socket.getPort();
                socket.setTcpNoDelay(true);
                socket.setKeepAlive(true);
                socket.setSoTimeout(Protocol.SERVER_READ_TIMEOUT_MS);
            } catch (Throwable t) {
                StatusBus.log("初始化连接失败：" + t);
                closeQuietly(socket);
                continue;
            }

            if (sessions.size() >= MAX_CLIENTS) {
                StatusBus.log("控制端数量已达上限 " + MAX_CLIENTS + "，拒绝：" + remote);
                rejectBusy(socket);
                continue;
            }

            try {
                // 每次建连接时重新取一次 IP，避免 DHCP 换地址后 HELLO 里还是旧 IP
                ClientSession session = new ClientSession(socket, remote, this,
                        DeviceInfo.getLocalIp(context), port);
                sessions.add(session);
                publishClients();
                StatusBus.log("控制端已连接：" + remote + "（当前 " + sessions.size() + " 个）");
                session.start();
            } catch (IOException e) {
                StatusBus.log("创建会话失败：" + e.getMessage());
                closeQuietly(socket);
            }
        }
        StatusBus.log("accept 循环结束");
    }

    /** 连接数满时给新客户端一个明确的 RESULT，避免它一直卡在握手等待。 */
    private void rejectBusy(Socket socket) {
        try {
            FrameWriter writer = new FrameWriter(new BufferedOutputStream(socket.getOutputStream()));
            byte[] json = Protocol.utf8(JsonCodec.encodeResult(false, Protocol.CMD_HELLO,
                    "被控端连接数已满（最多 " + MAX_CLIENTS + " 个）", 0, false));
            writer.write(FrameType.RESULT, json);
            writer.closeQuietly();
        } catch (IOException ignored) {
        } finally {
            closeQuietly(socket);
        }
    }

    public void stop() {
        running = false;
        List<ClientSession> snapshot = new ArrayList<ClientSession>(sessions);
        for (ClientSession session : snapshot) {
            session.close("服务停止");
        }
        sessions.clear();
        publishClients();

        ServerSocket server = serverSocket;
        serverSocket = null;
        if (server != null) {
            try {
                server.close();
            } catch (IOException ignored) {
            }
        }
        Thread thread = acceptThread;
        acceptThread = null;
        if (thread != null) {
            thread.interrupt();
        }
        StatusBus.setRunning(false, port, "");
    }

    @Override
    public void onText(final ClientSession session, final String text) {
        if (!running) {
            return;
        }
        // 每个会话有自己的单线程队列：同一客户端指令保序，不同客户端互不阻塞
        session.execute(new Runnable() {
            @Override
            public void run() {
                processor.handle(session, text);
            }
        });
    }

    @Override
    public void onSessionClosed(ClientSession session, String reason) {
        sessions.remove(session);
        publishClients();
        StatusBus.log("连接结束：" + reason + "（当前 " + sessions.size() + " 个）");
        if (running && sessions.isEmpty()) {
            StatusBus.log("等待控制端连接…");
        }
    }

    @Override
    public void log(String message) {
        StatusBus.log(message);
    }

    private void publishClients() {
        List<ClientSession> snapshot = new ArrayList<ClientSession>(sessions);
        if (snapshot.isEmpty()) {
            StatusBus.setClient("");
            return;
        }
        StringBuilder builder = new StringBuilder();
        builder.append(snapshot.size()).append(" 个（");
        for (int i = 0; i < snapshot.size(); i++) {
            if (i > 0) {
                builder.append(", ");
            }
            builder.append(snapshot.get(i).getRemote());
        }
        builder.append('）');
        StatusBus.setClient(builder.toString());
    }

    private static void closeQuietly(Socket socket) {
        if (socket == null) {
            return;
        }
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }
}
