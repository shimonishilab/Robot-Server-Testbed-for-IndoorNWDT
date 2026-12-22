#!/usr/bin/env python3
"""HTTP version of tcpdata_to_rostopic.py.

The Android app sends each reading as an HTTP POST with a JSON body:

    POST /data          body = one JSON object -> 200 "ok" (published)
    GET  /              -> 200 "ok" (reachability check)

The server adds the sender's IP as "ip" and publishes the result to the ROS
topic /l5g_wifi_signal_json (std_msgs/String), the same topic and JSON shape
as tcpdata_to_rostopic.py.

Run:  python3 tcpdata_to_http_rostopic.py [--bind 192.168.0.188] [--port 50000]
Stop: Ctrl+C
"""
import argparse
import json
import threading

import rospy
from std_msgs.msg import String
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

DEFAULT_IP = "192.168.0.188"   # RobotのIP
DEFAULT_PORT = 50000            # ポート番号
MAX_BODY = 64 * 1024            # 1件のJSONの上限 (64 KB)
TOPIC = "/l5g_wifi_signal_json"

pub = None


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"   # keep-alive: 1つの接続で複数のPOSTを送れる
    server_version = "l5g-http"

    def log_message(self, fmt, *args):   # rospy のログを使う
        pass

    def _reply(self, code, text):
        body = text.encode()
        self.send_response(code)
        self.send_header("Content-Type", "text/plain")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path == "/":
            return self._reply(200, "ok\n")
        self._reply(404, "not found\n")

    def do_POST(self):
        ip = self.client_address[0]
        if self.path != "/data":
            return self._reply(404, "not found\n")
        try:
            n = int(self.headers.get("Content-Length", ""))
        except ValueError:
            self.close_connection = True
            return self._reply(411, "Content-Length required\n")
        if not 0 < n <= MAX_BODY:
            self.close_connection = True
            return self._reply(413, "body must be 1..%d bytes\n" % MAX_BODY)
        try:
            # JSON文字列をPythonの辞書に変換
            obj = json.loads(self.rfile.read(n).decode("utf-8"))
            if not isinstance(obj, dict):
                raise ValueError("not a JSON object")
        except (ValueError, UnicodeDecodeError) as e:
            rospy.logwarn("Invalid JSON from %s: %s", ip, e)
            return self._reply(400, "invalid JSON: %s\n" % e)

        # 送信元IPを先頭に追加してROSトピックへ配信
        pub.publish(json.dumps({"ip": ip, **obj}))
        rospy.loginfo("Received JSON from %s", ip)
        self._reply(200, "ok\n")


def main():
    global pub
    ap = argparse.ArgumentParser()
    ap.add_argument("--bind", default=DEFAULT_IP, help="IP to listen on (default %(default)s)")
    ap.add_argument("--port", type=int, default=DEFAULT_PORT, help="port (default %(default)s)")
    args = ap.parse_args(rospy.myargv()[1:])   # ROS の引数 (__name:= など) を除外

    rospy.init_node("l5g_publisher_json")
    pub = rospy.Publisher(TOPIC, String, queue_size=10)

    ThreadingHTTPServer.daemon_threads = True
    server = ThreadingHTTPServer((args.bind, args.port), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    rospy.loginfo("HTTP server on http://%s:%d/data -> %s", args.bind, args.port, TOPIC)

    rospy.on_shutdown(server.shutdown)
    rospy.spin()   # Ctrl+C で終了
    server.server_close()


if __name__ == "__main__":
    main()
