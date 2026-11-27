#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""被控端协议联调工具（只用 Python 标准库）。

在没有手机、或想确认被控端是否正常时，用它从 PC 直接连被控端：
    python lan_probe.py --host 192.168.1.20 --port 8899 hello
    python lan_probe.py --host 192.168.1.20 --port 8899 list --dir ./icons
    python lan_probe.py --host 192.168.1.20 --port 8899 vol-up
    python lan_probe.py --host 192.168.1.20 --port 8899 vol 50
    python lan_probe.py --host 192.168.1.20 --port 8899 key BACK
    python lan_probe.py --host 192.168.1.20 --port 8899 launch com.android.settings
    python lan_probe.py --host 192.168.1.20 --port 8899 raw VOL_GET

帧格式：type(1B) + payloadLength(4B, big-endian) + payload
type: 1=TEXT 2=APP_LIST 3=ICON 4=RESULT 5=PING 6=PONG
"""
import argparse
import json
import os
import socket
import struct
import sys

TEXT, APP_LIST, ICON, RESULT, PING, PONG = 1, 2, 3, 4, 5, 6


def send_frame(sock, frame_type, payload=b""):
    sock.sendall(struct.pack(">BI", frame_type, len(payload)) + payload)


def recv_exact(sock, count):
    chunks = []
    remaining = count
    while remaining > 0:
        chunk = sock.recv(remaining)
        if not chunk:
            raise ConnectionError("对端关闭了连接")
        chunks.append(chunk)
        remaining -= len(chunk)
    return b"".join(chunks)


def recv_frame(sock):
    header = recv_exact(sock, 5)
    frame_type, length = struct.unpack(">BI", header)
    payload = recv_exact(sock, length) if length else b""
    return frame_type, payload


def decode_icon(payload):
    if len(payload) < 3:
        return None, None
    name_len = (payload[0] << 8) | payload[1]
    if name_len <= 0 or 2 + name_len >= len(payload):
        return None, None
    return payload[2:2 + name_len].decode("utf-8"), payload[2 + name_len:]


def drain(sock, mode="single", icon_dir=None, timeout=30.0):
    """mode: single=收到一条 RESULT 就返回；hello=收到 HELLO 就返回；apps=收到 LIST_APPS 结束标记。"""
    sock.settimeout(timeout)
    apps = []
    icons = 0
    while True:
        try:
            frame_type, payload = recv_frame(sock)
        except socket.timeout:
            print("!! 等待回包超时")
            break
        if frame_type == RESULT:
            data = json.loads(payload.decode("utf-8"))
            cmd = data.get("cmd", "")
            if cmd == "HELLO":
                print("[HELLO] 设备=%s IP=%s 端口=%s 协议版本=%s" % (
                    data.get("device"), data.get("ip"), data.get("port"), data.get("ver")))
                if mode == "hello":
                    break
                continue
            print("[RESULT] %s" % json.dumps(data, ensure_ascii=False))
            if mode == "apps":
                if cmd == "LIST_APPS":
                    break
                continue
            break
        elif frame_type == APP_LIST:
            data = json.loads(payload.decode("utf-8"))
            apps = data.get("apps", [])
            print("[APP_LIST] %s 个应用（device=%s）" % (len(apps), data.get("device")))
            for index, app in enumerate(apps[:20]):
                print("   %2d. %s  (%s)" % (index + 1, app.get("name"), app.get("pkg")))
            if len(apps) > 20:
                print("   …… 其余 %d 个省略" % (len(apps) - 20))
        elif frame_type == ICON:
            pkg, png = decode_icon(payload)
            if pkg is None:
                print("[ICON] 解析失败")
                continue
            icons += 1
            if icon_dir:
                os.makedirs(icon_dir, exist_ok=True)
                with open(os.path.join(icon_dir, pkg + ".png"), "wb") as handle:
                    handle.write(png)
        elif frame_type == PONG:
            print("[PONG]")
        elif frame_type == PING:
            send_frame(sock, PONG)
        elif frame_type == TEXT:
            print("[TEXT] %s" % payload.decode("utf-8", "replace"))
        else:
            print("[未知帧 %d] %d 字节" % (frame_type, len(payload)))
    if apps:
        print("元数据 %d 个，图标 %d 个" % (len(apps), icons))
    return apps, icons


def main():
    parser = argparse.ArgumentParser(description="局域网被控端协议联调工具")
    parser.add_argument("--host", required=True, help="被控端 IP")
    parser.add_argument("--port", type=int, default=8899, help="被控端端口，默认 8899")
    parser.add_argument("--timeout", type=float, default=30.0, help="读超时秒数")
    parser.add_argument("--dir", default=None, help="list 时把图标保存到该目录")
    parser.add_argument("action", choices=["hello", "list", "vol-up", "vol-down", "vol",
                                          "vol-get", "key", "launch", "raw"])
    parser.add_argument("value", nargs="?", default=None,
                        help="vol 百分比 / key 名称或数字 / 包名 / 原始指令")
    args = parser.parse_args()

    command = {
        "vol-up": "VOL_UP",
        "vol-down": "VOL_DOWN",
        "vol-get": "VOL_GET",
    }.get(args.action)
    if args.action == "vol":
        command = "VOL_SET:%s" % args.value
    elif args.action == "key":
        command = "KEY:%s" % args.value
    elif args.action == "launch":
        command = "LAUNCH:%s" % args.value
    elif args.action == "raw":
        command = args.value
    if args.action in ("vol", "key", "launch", "raw") and not command:
        parser.error("缺少参数 value")

    sock = socket.create_connection((args.host, args.port), timeout=6.0)
    sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    print("已连接 %s:%d" % (args.host, args.port))
    try:
        if args.action == "hello":
            drain(sock, mode="hello", timeout=args.timeout)
        elif args.action == "list":
            send_frame(sock, TEXT, b"LIST_APPS")
            drain(sock, mode="apps", icon_dir=args.dir, timeout=args.timeout)
        else:
            send_frame(sock, TEXT, command.encode("utf-8"))
            drain(sock, mode="single", timeout=args.timeout)
    finally:
        sock.close()


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        sys.exit(130)
