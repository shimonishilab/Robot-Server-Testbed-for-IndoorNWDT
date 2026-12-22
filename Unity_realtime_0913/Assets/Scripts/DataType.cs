using System.Collections.Generic; // Required for using List<>
using UnityEngine;
[System.Serializable]
public class Position
{
    public double x;
    public double y;
    public double z;
}

[System.Serializable]
public class OrientationEuler
{
    public double roll;
    public double pitch;
    public double yaw;
}

[System.Serializable]
public class RobotPose
{
    public Position position;
    public Quaternion orientation_quaternion;
    public OrientationEuler orientation_euler;
}

[System.Serializable]
public class UdpDataItem
{
    public string name;
    public string ip;
    public int z_position;
    public string message;
    public string last_seen;
}

[System.Serializable]
public class RobotData
{
    public string timestamp;
    public RobotPose robot_pose;
    public List<UdpDataItem> udp_data;
}