#!/usr/bin/env python3
import rospy
import socket
import json
from std_msgs.msg import String
from datetime import datetime

# =====================
# TCP CONFIG (receiver)
# =====================
TCP_IP = "192.168.0.189"   # data_reception.py server IP
TCP_PORT = 65432
SEND_TIMEOUT = 3.0

# =====================
# ROS CONFIG
# =====================
ROS_TOPIC = "/combined_robot_data"
SENDER_NAME = "rover01"


class RosTcpSender:
    def __init__(self):
        rospy.init_node("ros_tcp_sender", anonymous=True)

        self.sock = None
        self.connect_tcp()

        rospy.Subscriber(ROS_TOPIC, String, self.callback, queue_size=10)
        rospy.loginfo("ROS TCP Sender started.")
        rospy.spin()

    def connect_tcp(self):
        """Create TCP connection"""
        try:
            self.sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            self.sock.settimeout(SEND_TIMEOUT)
            self.sock.connect((TCP_IP, TCP_PORT))
            rospy.loginfo("Connected to TCP server %s:%d", TCP_IP, TCP_PORT)
        except Exception as e:
            rospy.logerr("TCP connection failed: %s", e)
            self.sock = None

    def callback(self, msg):
        if self.sock is None:
            self.connect_tcp()
            if self.sock is None:
                return

        try:
            # ---------------------------
            # Original ROS message (JSON string)
            # ---------------------------
            src = json.loads(msg.data)

            # ---------------------------
            # Build required TCP format
            # ---------------------------
            # ts = src.get("timestamp") # teimstamp from rostopic
            ts = datetime.now().isoformat() # current timestamp, for rosbag play but with current time
            payload = {
                "timestamp": datetime.fromisoformat(ts).strftime("%Y-%m-%dT%H:%M:%S"),
                "sender_name": SENDER_NAME,
                "position": {
                    "x": src["robot_pose"]["position"]["x"],
                    "y": src["robot_pose"]["position"]["y"],
                    "z": src["robot_pose"]["position"]["z"],
                },
                "signal_metrics": {
                    "rssi": src["measurement_data"]["signal"]["rssi"],
                    "rsrp": src["measurement_data"]["signal"]["rsrp"],
                    "rsrq": src["measurement_data"]["signal"]["rsrq"],
                    "snr":  src["measurement_data"]["signal"]["snr"],
                },
                "gps_location": {
                    "latitude":  src["measurement_data"]["gps"]["latitude"],
                    "longitude": src["measurement_data"]["gps"]["longitude"],
                }
            }

            # ---------------------------
            # Send (JSON + CRLF)
            # ---------------------------
            message = json.dumps(payload) + "\r\n"
            self.sock.sendall(message.encode("utf-8"))

            rospy.loginfo(f"Sent data to TCP server ")

        except (json.JSONDecodeError, KeyError) as e:
            rospy.logwarn("Invalid incoming data format: %s", e)
        except Exception as e:
            rospy.logerr("TCP send failed: %s", e)
            self.sock.close()
            self.sock = None


if __name__ == "__main__":
    try:
        RosTcpSender()
    except rospy.ROSInterruptException:
        pass
