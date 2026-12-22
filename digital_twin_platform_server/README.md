This DTPlatform (`digital_twin_platform_server`) includes 5 modules:
1. **全体制御部**　(`core/overall_control.py`) 
   Connects the GUI with the Python processing modules.
2. **データ受信部** (`core/data_reception.py`) 
    Receives *raw data* from the robot (`../robot_ros1`) and sends it to the *MongoDB server*.
3. **データ補間部** (`core/data_interpolation.py`) 
   Interpolates measurement data in unmeasured areas and stores the results in the *MongoDB server*.
4. **MongoDB server** 
   Stores accumulated network measurement data.
5. **Web GUI** (`index/index.html`) 
   Receives user input and displays interpolated data on indoor map. 
   
![system_overview](system_overview.jpg)

**Note**: The robot control part in `digital_twin_platform_server/core/data_interpolation.py` has not been implemented yet. I plan to separate it from DTPlatform so that the robot can operate independently when it cannot connect to the server.

![gui_screenshot](gui_screenshot.png)



### Installation and Initial Setup
Follow:  `../manual_jp/デジタルツインプラットフォームの開発_マニュアル(デジタルツインサーバー)_v1.0.xlsx` <br>
Mainly, you need to install:
1. nginx for webserver
2. MongoDB and MongoDB Compass as a database 
3. RabbitMQ as asynchronous communication between python module
4. Python dependencies
```
pip install aiohttp aio_pika motor scikit-learn numpy pandas aiohttp_cors
```
   
**To set up MongoDB using commands** (not tested yet):
```
mongosh "mongodb://localhost:27017" --eval "
use digital_twin_platform;
db.createCollection('raw_data');
db.createCollection('voxel_data');
db.createCollection('destination_data');
"
```
**Then copy the following files:**
```
cd digital_twin_platform_server/core
sudo cp conf/nginx.conf /etc/nginx/ 
sudo cp conf/digital_twin.conf /etc/nginx/conf.d/  #need to change server IP
sudo cp conf/mine.types /etc/nginx/ 

sudo cp index/index.html /var/www/html
sudo cp -r js /var/www/html/
sudo cp -r glb /var/www/html/
```

**Set up the hosts file by adding:**
`192.168.100.100   digitaltwin.org   # DigitalTwinPlatform Server` to:
- C:\Windows\System32\drivers\etc\hosts
- /etc/hosts

**Start the system in separate terminals:**
```
cd digital_twin_platform_server/core
python3 overall_control.py
python3 data_reception.py
python3 data_interpolation.py
```

Then open the following URL in a browser: http://digitaltwin.org/index.html

