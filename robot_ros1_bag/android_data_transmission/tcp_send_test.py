import socket
import json
import time

# 接続情報
target_ip = "192.168.0.30"
target_port = 65432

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

# ソケットオブジェクトの作成
tcp_client = socket.socket(socket.AF_INET, socket.SOCK_STREAM)

try:
    # サーバーに接続
    tcp_client.connect((target_ip, target_port))
    print("[*] Connected to server.")

    # サーバーにデータを連続して送信
    for data in json_data_list:
        # 辞書をJSON文字列に変換し、改行コードを追加してバイトデータにエンコード
        json_string = json.dumps(data) + '\r\n'
        tcp_client.send(json_string.encode('utf-8'))
        print(f"[*] Sent: {json_string.strip()}")
        time.sleep(1) # サーバーでの処理を考慮して1秒待機

finally:
    # ソケットを閉じる
    tcp_client.close()
    print("[*] Connection closed.")
