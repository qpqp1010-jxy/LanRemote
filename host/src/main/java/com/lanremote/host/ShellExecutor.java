package com.lanremote.host;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.util.Locale;

/**
 * 用 Runtime.exec 执行 shell 命令（不经过 pc 的 adb，也不需要 root）。
 *
 *  - 普通 App 的 uid 与 shell(uid 2000) 不同，部分命令会 Permission denied；
 *  - 因此提供 allowSu 选项：直接执行失败时再尝试 `su -c "<cmd>"`；
 *  - 每次执行都有超时，输出上限 32KB，避免把 UI 线程/内存拖死。
 */
public final class ShellExecutor {
    private static final long DEFAULT_TIMEOUT_MS = 6000L;
    private static final int MAX_OUTPUT_BYTES = 32 * 1024;

    public static final class Result {
        public final int exitCode;
        public final String output;
        public final boolean timedOut;

        Result(int exitCode, String output, boolean timedOut) {
            this.exitCode = exitCode;
            this.output = output == null ? "" : output;
            this.timedOut = timedOut;
        }

        public boolean isSuccess() {
            return !timedOut && exitCode == 0;
        }

        public String summary() {
            String text = output.replace('\n', ' ').trim();
            if (text.length() > 200) {
                text = text.substring(0, 200) + "…";
            }
            return "exit=" + exitCode + (timedOut ? " (超时)" : "")
                    + (text.length() == 0 ? "" : " " + text);
        }
    }

    private ShellExecutor() {
    }

    public static Result run(String[] command) {
        return run(command, DEFAULT_TIMEOUT_MS);
    }

    public static Result run(String[] command, long timeoutMs) {
        if (command == null || command.length == 0) {
            return new Result(-1, "empty command", false);
        }
        Process process = null;
        StreamDrainer stdout = null;
        StreamDrainer stderr = null;
        try {
            process = Runtime.getRuntime().exec(command);
            stdout = new StreamDrainer(process.getInputStream());
            stderr = new StreamDrainer(process.getErrorStream());
            stdout.start();
            stderr.start();

            long deadline = System.currentTimeMillis() + timeoutMs;
            int exitCode = Integer.MIN_VALUE;
            while (true) {
                try {
                    exitCode = process.exitValue();
                    break;
                } catch (IllegalThreadStateException stillRunning) {
                    if (System.currentTimeMillis() > deadline) {
                        process.destroy();
                        break;
                    }
                    try {
                        Thread.sleep(40L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            boolean timedOut = exitCode == Integer.MIN_VALUE;
            try {
                stdout.join(600L);
            } catch (InterruptedException ignored) {
            }
            try {
                stderr.join(600L);
            } catch (InterruptedException ignored) {
            }
            String out = stdout.text();
            String err = stderr.text();
            StringBuilder builder = new StringBuilder(out);
            if (err.length() > 0) {
                if (builder.length() > 0) {
                    builder.append('\n');
                }
                builder.append(err);
            }
            return new Result(timedOut ? -1 : exitCode, builder.toString(), timedOut);
        } catch (IOException e) {
            return new Result(-1, "exec error: " + e, false);
        } catch (Throwable t) {
            return new Result(-1, "exec error: " + t, false);
        } finally {
            if (process != null) {
                try {
                    process.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 直接执行，失败且允许 su 时自动重试一次 `su -c`。 */
    public static Result runWithFallback(String[] command, boolean allowSu) {
        Result direct = run(command);
        if (isUsable(direct)) {
            return direct;
        }
        if (!allowSu) {
            return direct;
        }
        String joined = joinForShell(command);
        StatusBus.log("尝试 su 执行：" + joined);
        Result su = run(new String[]{"su", "-c", joined});
        if (isUsable(su)) {
            return su;
        }
        return new Result(su.exitCode,
                direct.output + (su.output.length() == 0 ? "" : "\n[su] " + su.output),
                su.timedOut);
    }

    /** 退出码为 0 且输出里没有明显的 Permission denied / usage 才认为命令真的生效。 */
    public static boolean isUsable(Result result) {
        return result != null && result.isSuccess() && !outputLooksLikeFailure(result.output);
    }

    public static boolean outputLooksLikeFailure(String output) {
        if (output == null) {
            return false;
        }
        String lower = output.toLowerCase(Locale.US);
        return lower.contains("permission denied")
                || lower.contains("not allowed")
                || lower.contains("securityexception")
                || lower.contains("exception:")
                || lower.contains("error:")
                || lower.contains("unknown option")
                || lower.contains("usage:")
                || lower.contains("not found")
                || lower.contains("aborted");
    }

    public static String joinForShell(String[] command) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < command.length; i++) {
            if (i > 0) {
                builder.append(' ');
            }
            String part = command[i];
            if (part.indexOf(' ') >= 0 || part.indexOf('\'') >= 0) {
                builder.append('\'').append(part.replace("'", "'\\''")).append('\'');
            } else {
                builder.append(part);
            }
        }
        return builder.toString();
    }

    private static final class StreamDrainer extends Thread {
        private final InputStream in;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

        StreamDrainer(InputStream in) {
            this.in = in;
            setDaemon(true);
            setName("shell-drain");
        }

        @Override
        public void run() {
            byte[] chunk = new byte[4096];
            try {
                int read;
                while ((read = in.read(chunk)) > 0) {
                    synchronized (buffer) {
                        int room = MAX_OUTPUT_BYTES - buffer.size();
                        if (room > 0) {
                            buffer.write(chunk, 0, Math.min(read, room));
                        }
                    }
                }
            } catch (IOException ignored) {
            } finally {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        }

        String text() {
            synchronized (buffer) {
                try {
                    return new String(buffer.toByteArray(), "UTF-8");
                } catch (UnsupportedEncodingException e) {
                    return buffer.toString();
                }
            }
        }
    }
}
