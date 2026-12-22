#!/usr/bin/env python3
import sys
import signal
import rospy
import socket
import json
from std_msgs.msg import String

server_ip = "192.168.0.188"  # RobotのIP
server_port = 50000           # ポート番号
listen_num = 500
buffer_size = 1024

# ソケットオブジェクトの作成
tcp_server = socket.socket(socket.AF_INET, socket.SOCK_STREAM)

# 作成したソケットオブジェクトにIPアドレスとポートを紐づける
tcp_server.bind((server_ip, server_port))

# 作成したオブジェクトを接続可能状態にする
tcp_server.listen(listen_num)

print("[*] Waiting for connection...")

def get_tcp_data():


    # クライアントと接続する
    client, address = tcp_server.accept()
    # print("[*] Connected!! [ Source : {}]".format(address))

    # このクライアントからのデータ受信ループ
    buffer = ""
    try:
        # データを受信する
        data = client.recv(buffer_size)
        if not data:
            print("[*] Client closed the connection.")
            return None
        
        # バイトデータをUTF-8でデコードし、バッファに追加
        buffer += data.decode('utf-8')

        # 改行コードでデータを分割し、1行ずつ処理
        while '\r\n' in buffer:
            line, buffer = buffer.split('\r\n', 1)
            
            if line: # 空行を無視
                try:
                    print("[*] Received JSON Data from ",address[0])
                    # print(line)
                    
                    # JSON文字列をPythonオブジェクトに変換
                    json_object = json.loads(line)
                    json_object2 = {'ip': address[0], **json_object}
                    #json_object['ip'] = address[0]
                    break

                    # pretty_json = json.dumps(json_object, indent=2)
                    # print("[*] Received JSON Data :")
                    # print(pretty_json)

                except json.JSONDecodeError:
                    print(f"[*] Invalid JSON received: {line}")
        
    except ConnectionResetError:
        print("[*] Connection was forcibly closed by the client.")
        return None
        
    # 接続を終了させる
    client.close()
    # print("[*] Connection from {} closed.".format(address))

    return json_object2

def shutdown_handler(signum, frame):
    print("Shutting down...")
    try:
        tcp_server.close()
    except Exception:
        pass
    rospy.signal_shutdown("Keyboard interrupt")
    sys.exit(0)


if __name__ == "__main__":
    # register Ctrl+C handler
    signal.signal(signal.SIGINT, shutdown_handler)

    rospy.init_node('l5g_publisher_json')
    pub = rospy.Publisher('/l5g_wifi_signal_json', String, queue_size=10)
    rate = rospy.Rate(1)

    while not rospy.is_shutdown():
        # rospy.loginfo(f"TCP connection try")
        data = get_tcp_data()
        if data:
            #print(data)
            json_str = json.dumps(data)
            pub.publish(json_str)
            #rospy.loginfo(f"Published: {json_str}")

        else:
            rospy.logwarn("No valid data found.")
        rate.sleep()


# rostopic echo /l5g_wifi_signal_json
# ---
# data: "{\"ip\": \"192.168.1.38\", \"timestamp\": \"2025-12-03T14:19:56.300229\", \"signal\"\
#   : {\"type\": \"Not NR\", \"rssi\": 255, \"rsrp\": 255, \"rsrq\": 255, \"snr\": 255},\
#   \ \"gps\": {\"latitude\": 34.804936, \"longitude\": 135.455706}}"
# ---
# data: "{\"ip\": \"192.168.1.94\", \"timestamp\": \"2025-12-03T14:19:57.438044\", \"signal\"\
#   : {\"type\": \"Not NR\", \"rssi\": 255, \"rsrp\": 255, \"rsrq\": 255, \"snr\": 255},\
#   \ \"gps\": {\"latitude\": 34.8049058, \"longitude\": 135.4557435}}"
# the topic is separated for each device...may difficult to get both together...