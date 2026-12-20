#!/usr/bin/env python3
"""极简 TCP 端口转发：python3 scripts/tcp-forward.py <listen_port> <target_host> <target_port>。"""
import socket
import sys
import threading


def pipe(src, dst):
    try:
        while True:
            data = src.recv(65536)
            if not data:
                break
            dst.sendall(data)
    except Exception:
        pass
    finally:
        try:
            dst.shutdown(socket.SHUT_WR)
        except Exception:
            pass


def handle(client, target):
    try:
        upstream = socket.create_connection(target, timeout=10)
    except Exception:
        client.close()
        return
    threading.Thread(target=pipe, args=(client, upstream), daemon=True).start()
    threading.Thread(target=pipe, args=(upstream, client), daemon=True).start()


def main():
    listen_port = int(sys.argv[1]) if len(sys.argv) > 1 else 18080
    target_host = sys.argv[2] if len(sys.argv) > 2 else "127.0.0.1"
    target_port = int(sys.argv[3]) if len(sys.argv) > 3 else 8080
    srv = socket.socket()
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("0.0.0.0", listen_port))
    srv.listen(64)
    print("forwarding 0.0.0.0:%d -> %s:%d" % (listen_port, target_host, target_port), flush=True)
    while True:
        client, _ = srv.accept()
        threading.Thread(target=handle, args=(client, (target_host, target_port)), daemon=True).start()


if __name__ == "__main__":
    main()
