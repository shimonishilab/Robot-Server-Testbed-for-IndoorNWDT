#!/usr/bin/env python3
"""HTTP version of tcp_send_test.py.

Sends test JSON readings to tcpdata_to_http_rostopic.py with HTTP POST /data,
one request per reading, over one keep-alive connection.

Run:  python3 http_send_test.py [--host 192.168.0.188] [--port 50000]
"""
import argparse
import http.client
import json
import time

# 接続情報
DEFAULT_HOST = "192.168.0.188"   # RobotのIP
DEFAULT_PORT = 50000

# 送信するJSONデータのリスト
json_data_list = [
    {
        "timestamp": "2025-01-01T12:34:56.789012Z",
        "signal": {
            "Type": "NR SA",
            "rssi": 10,
            "rsrp": 20,
            "rsrq": 30,
            "snr": 40
        },
        "gps": {
            "latitude": 123.45,
            "longitude": 234.56
        }
    },
    {
        "timestamp": "2025-01-01T12:35:00.000000Z",
        "signal": {
            "Type": "NR SA",
            "rssi": 12,
            "rsrp": 22,
            "rsrq": 32,
            "snr": 42
        },
        "gps": {
            "latitude": 123.46,
            "longitude": 234.57
        }
    },
    {
        "timestamp": "2025-01-01T12:35:03.000000Z",
        "signal": {
            "Type": "NR SA",
            "rssi": 15,
            "rsrp": 25,
            "rsrq": 35,
            "snr": 45
        },
        "gps": {
            "latitude": 123.47,
            "longitude": 234.58
        }
    }
]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", default=DEFAULT_HOST, help="server IP (default %(default)s)")
    ap.add_argument("--port", type=int, default=DEFAULT_PORT, help="server port (default %(default)s)")
    args = ap.parse_args()

    # HTTP接続オブジェクトの作成 (keep-aliveで同じ接続を再利用)
    conn = http.client.HTTPConnection(args.host, args.port, timeout=3)
    print("[*] Sending to http://%s:%d/data" % (args.host, args.port))
    ok = 0
    try:
        for data in json_data_list:
            # 辞書をJSON文字列に変換 (HTTPでは改行コードは不要)
            body = json.dumps(data)
            try:
                conn.request("POST", "/data", body.encode("utf-8"),
                             {"Content-Type": "application/json"})
                res = conn.getresponse()
                reply = res.read().decode("utf-8", "replace").strip()
            except (OSError, http.client.HTTPException) as e:
                print("[!] Failed to send: %s" % e)
                conn.close()   # 次の送信で再接続する
                time.sleep(1)
                continue
            if res.status == 200:
                ok += 1
                print("[*] Sent (%d %s): %s" % (res.status, reply, body))
            else:
                print("[!] Server replied %d %s for: %s" % (res.status, reply, body))
            time.sleep(1)   # 実機と同じく1秒間隔で送信
    finally:
        # 接続を閉じる
        conn.close()
        print("[*] Connection closed. %d/%d published." % (ok, len(json_data_list)))


if __name__ == "__main__":
    main()
