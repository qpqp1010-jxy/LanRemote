package com.lanremote.host;

import android.content.Context;

import com.lanremote.protocol.Protocol;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;

/**
 * TCP Server 主体：
 *  - ServerSocket 绑定 0.0.0.0:port，只允许一个活动客户端（新连接会踢掉旧连接）；
 *  - 所有指令在单线程池里顺序执行，避免音量/启动应用交叉执行；
 *  - 该类的所有网络操作都在工作线程，绝不在主线程。
 */
public final class ServerEngine implements ClientSession.Callbacks {
    private final Context context;
    private final int port;
    private final String localIp;
    private final ExecutorService commandExecutor;
    private final CommandProcessor processor;

    private ServerSocket serverSocket;
    private Thread acceptThread;
    private volatile ClientSession current;
    private volatile boolean running;

    public ServerEngine(Context context, int port, boolean allowSu) {
        this.context = context.getApplicationContext();
        this.port = port;
        this.localIp = DeviceInfo.getLocalIp(this.context);
        this.processor = new CommandProcessor(this.context, allowSu);
        this.commandExecutor = Executors.newSingleThreadExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, "lan-command");
                thread.setDaemon(true);
                return thread;
            }
        });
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

            ClientSession old = current;
            if (old != null) {
                old.close("新控制端接入，断开旧连接");
            }
            try {
                // 每次建连接时重新取一次 IP，避免 DHCP 换地址后 HELLO 里还是旧 IP
                ClientSession session = new ClientSession(socket, remote, this,
                        DeviceInfo.getLocalIp(context), port);
                current = session;
                StatusBus.setClient(remote);
                StatusBus.log("控制端已连接：" + remote);
                session.start();
            } catch (IOException e) {
                StatusBus.log("创建会话失败：" + e.getMessage());
                closeQuietly(socket);
            }
        }
        StatusBus.log("accept 循环结束");
    }

    public void stop() {
        running = false;
        ClientSession session = current;
        current = null;
        if (session != null) {
            session.close("服务停止");
        }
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
        commandExecutor.shutdownNow();
        StatusBus.setClient("");
        StatusBus.setRunning(false, port, "");
    }

    @Override
    public void onText(final ClientSession session, final String text) {
        if (!running) {
            return;
        }
        try {
            commandExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    processor.handle(session, text);
                }
            });
        } catch (RejectedExecutionException e) {
            StatusBus.log("指令线程已关闭，丢弃：" + text);
        }
    }

    @Override
    public void onSessionClosed(ClientSession session, String reason) {
        if (current == session) {
            current = null;
            StatusBus.setClient("");
        }
        StatusBus.log("连接结束：" + reason);
        if (running) {
            StatusBus.log("等待控制端重新连接…");
        }
    }

    @Override
    public void log(String message) {
        StatusBus.log(message);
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
