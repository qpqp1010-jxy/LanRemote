package com.lanremote.protocol;

/** 指令执行结果（RESULT 帧的 JSON 载荷）。 */
public final class ResultPayload {
    public final boolean ok;
    public final String cmd;
    public final String msg;
    public final int value;
    public final boolean hasValue;

    public ResultPayload(boolean ok, String cmd, String msg, int value, boolean hasValue) {
        this.ok = ok;
        this.cmd = cmd == null ? "" : cmd;
        this.msg = msg == null ? "" : msg;
        this.value = value;
        this.hasValue = hasValue;
    }

    @Override
    public String toString() {
        return "Result{ok=" + ok + ", cmd=" + cmd + ", msg=" + msg + ", value=" + value + '}';
    }
}
