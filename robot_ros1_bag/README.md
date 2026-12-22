This directory contains code that converts ROS topics into TCP messages and sends them to the **DTPlatform server** on port **65432**.  
You will need to modify the **server IP address** in the script.

### Current Script
`rostopic2DTserver.py`
- Ignores the original ROS bag timestamps. It transmits the **current timestamp** instead  
- Sends only the following measurement data: rssi, rsrp, rsrq, snr, and gps location.

---

### TODO

- Add an option to choose between:
  - Using the **raw ROS bag timestamp** (for rosbag playback), or  
  - Using the **current system timestamp**
- Transmit **all available measurement data**, not only the limited set above
