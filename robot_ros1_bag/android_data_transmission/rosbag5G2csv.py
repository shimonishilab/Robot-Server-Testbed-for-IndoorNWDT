import rosbag
import json
import csv
import os

bag_file = input("Enter the path to the bag file: ")
topic_name = "/combined_robot_data"

# Generate CSV filename from bag filename
base_name = os.path.splitext(bag_file)[0]
csv_file = base_name + ".csv"

fields = [
    "ros_time",
    "timestamp",
    "pos_x", "pos_y", "pos_z",
    "quat_x", "quat_y", "quat_z", "quat_w",
    "roll", "pitch", "yaw",
    "ip",
    "meas_timestamp",
    "signal_type", "rssi", "rsrp", "rsrq", "snr", "cellId",
    "latitude", "longitude"
]

with open(csv_file, "w", newline="") as f:
    writer = csv.DictWriter(f, fieldnames=fields)
    writer.writeheader()

    bag = rosbag.Bag(bag_file)
    for topic, msg, t in bag.read_messages(topics=[topic_name]):

        # msg.data is a JSON string
        data = json.loads(msg.data)

        row = {
            "ros_time": t.to_sec(),
            "timestamp": data.get("timestamp"),

            "pos_x": data["robot_pose"]["position"]["x"],
            "pos_y": data["robot_pose"]["position"]["y"],
            "pos_z": data["robot_pose"]["position"]["z"],

            "quat_x": data["robot_pose"]["orientation_quaternion"]["x"],
            "quat_y": data["robot_pose"]["orientation_quaternion"]["y"],
            "quat_z": data["robot_pose"]["orientation_quaternion"]["z"],
            "quat_w": data["robot_pose"]["orientation_quaternion"]["w"],

            "roll": data["robot_pose"]["orientation_euler"]["roll"],
            "pitch": data["robot_pose"]["orientation_euler"]["pitch"],
            "yaw": data["robot_pose"]["orientation_euler"]["yaw"],

            "ip": data["measurement_data"]["ip"],
            "meas_timestamp": data["measurement_data"]["timestamp"],

            "signal_type": data["measurement_data"]["signal"]["type"],
            "rssi": data["measurement_data"]["signal"]["rssi"],
            "rsrp": data["measurement_data"]["signal"]["rsrp"],
            "rsrq": data["measurement_data"]["signal"]["rsrq"],
            "snr": data["measurement_data"]["signal"]["snr"],
            "cellId": data["measurement_data"]["signal"]["cellId"],

            "latitude": data["measurement_data"]["gps"]["latitude"],
            "longitude": data["measurement_data"]["gps"]["longitude"],
        }

        writer.writerow(row)

    bag.close()

print("CSV written to:", csv_file)
