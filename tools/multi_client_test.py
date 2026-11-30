#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""多客户端并发验证：同时连接 N 个客户端，确认互不踢线，并各发一条 VOL_GET。

用法：
    python multi_client_test.py --host 192.168.1.51 --port 8899 --clients 3

旧版被控端（单客户端）在第二个连接进来时会关掉第一个，本脚本会在读结果时报
连接已关闭 / FAIL；新版会全部 PASS。
"""
import argparse
import json
import socket
import struct
import sys
import time

TEXT, APP_LIST, ICON, RESULT, PING, PONG = 1, 2, 3, 4, 5, 6


def send_text(sock, text):
    payload = text.encode("utf-8")
    sock.sendall(struct.pack(">BI", TEXT, len(payload)) + payload)


def recv_exact(sock, count):
    buf = b""
    while len(buf) < count:
        chunk = sock.recv(count - len(buf))
        if not chunk:
            raise ConnectionError("对端已关闭连接")
        buf += chunk
    return buf


def recv_frame(sock):
    frame_type, length = struct.unpack(">BI", recv_exact(sock, 5))
    payload = recv_exact(sock, length) if length else b""
    return frame_type, payload


def connect(host, port, index):
    sock = socket.create_connection((host, port), timeout=5.0)
    sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    sock.settimeout(10.0)
    while True:
        frame_type, payload = recv_frame(sock)
        if frame_type == RESULT:
            data = json.loads(payload.decode("utf-8"))
            if data.get("cmd") == "HELLO":
                if not data.get("ok", True):
                    raise RuntimeError("被控端拒绝：%s" % data.get("msg", ""))
                print("[client %d] HELLO ok  device=%s ip=%s:%s" % (
                    index, data.get("device"), data.get("ip"), data.get("port")))
                return sock
        elif frame_type == PING:
            sock.sendall(struct.pack(">BI", PONG, 0))


def read_result(sock):
    try:
        while True:
            frame_type, payload = recv_frame(sock)
            if frame_type == RESULT:
                return json.loads(payload.decode("utf-8"))
            if frame_type == PING:
                sock.sendall(struct.pack(">BI", PONG, 0))
    except ConnectionError as exc:
        raise RuntimeError(
            "连接在收到结果前被关闭：如果被测端仍是旧版（单客户端），"
            "新连接会把先连的客户端踢掉；请安装 v1.1+ 的被控端 APK，"
            "强制停止 App 后重新启动服务再试") from exc


def main():
    parser = argparse.ArgumentParser(description="多控制端并发验证")
    parser.add_argument("--host", required=True, help="被控端 IP")
    parser.add_argument("--port", type=int, default=8899)
    parser.add_argument("--clients", type=int, default=3, help="并发客户端数量")
    args = parser.parse_args()

    socks = []
    try:
        for i in range(args.clients):
            socks.append(connect(args.host, args.port, i + 1))
        print("已建立 %d 个并发连接，等待 0.5s 检查是否被踢…" % len(socks))
        time.sleep(0.5)

        for sock in socks:
            send_text(sock, "VOL_GET")
        for i, sock in enumerate(socks):
            data = read_result(sock)
            print("[client %d] VOL_GET => ok=%s msg=%s" % (
                i + 1, data.get("ok"), data.get("msg")))
            if not data.get("ok"):
                raise RuntimeError("client %d 指令失败" % (i + 1))
        print("PASS：%d 个控制端同时在线，指令全部正常" % len(socks))
    finally:
        for sock in socks:
            try:
                sock.close()
            except OSError:
                pass


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:  # noqa: BLE001
        print("FAIL:", exc)
        sys.exit(1)
