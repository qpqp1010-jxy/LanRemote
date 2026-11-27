package com.lanremote.host;

import android.os.Handler;
import android.os.Looper;

import com.lanremote.protocol.Protocol;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Service 与 Activity 同进程，用这个极简“事件总线”把状态/日志推回 UI。
 * 不引入 LocalBroadcastManager / EventBus，避免额外依赖。
 */
public final class StatusBus {
    public interface Listener {
        void onState(boolean running, int port, String client, String error);

        void onLog(String line);
    }

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArrayList<Listener> LISTENERS =
            new CopyOnWriteArrayList<Listener>();
    private static final List<String> LOGS = new ArrayList<String>();
    private static final int MAX_LOGS = 300;

    private static boolean running = false;
    private static int port = Protocol.DEFAULT_PORT;
    private static String client = "";
    private static String error = "";

    private StatusBus() {
    }

    public static void addListener(final Listener listener) {
        if (listener == null) {
            return;
        }
        LISTENERS.addIfAbsent(listener);
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                final boolean r;
                final int p;
                final String c;
                final String e;
                synchronized (LOCK) {
                    r = running;
                    p = port;
                    c = client;
                    e = error;
                }
                listener.onState(r, p, c, e);
            }
        });
    }

    public static void removeListener(Listener listener) {
        LISTENERS.remove(listener);
    }

    public static void log(String message) {
        final String line;
        synchronized (LOCK) {
            String time = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
            line = time + "  " + message;
            LOGS.add(line);
            while (LOGS.size() > MAX_LOGS) {
                LOGS.remove(0);
            }
        }
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                for (Listener listener : LISTENERS) {
                    try {
                        listener.onLog(line);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    public static void setRunning(boolean isRunning, int listenPort, String errorMessage) {
        synchronized (LOCK) {
            running = isRunning;
            port = listenPort;
            error = errorMessage == null ? "" : errorMessage;
            if (!isRunning) {
                client = "";
            }
        }
        postState();
    }

    public static void setClient(String remote) {
        synchronized (LOCK) {
            client = remote == null ? "" : remote;
        }
        postState();
    }

    private static void postState() {
        final boolean r;
        final int p;
        final String c;
        final String e;
        synchronized (LOCK) {
            r = running;
            p = port;
            c = client;
            e = error;
        }
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                for (Listener listener : LISTENERS) {
                    try {
                        listener.onState(r, p, c, e);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    public static boolean isRunning() {
        synchronized (LOCK) {
            return running;
        }
    }

    public static int getPort() {
        synchronized (LOCK) {
            return port;
        }
    }

    public static String getClient() {
        synchronized (LOCK) {
            return client;
        }
    }

    public static String dumpLogs() {
        synchronized (LOCK) {
            StringBuilder builder = new StringBuilder();
            for (int i = 0; i < LOGS.size(); i++) {
                builder.append(LOGS.get(i)).append('\n');
            }
            return builder.toString();
        }
    }
}
