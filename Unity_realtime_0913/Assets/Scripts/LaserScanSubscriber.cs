using System.Collections;
using System.Collections.Generic;
using System;
using UnityEngine;
using Unity.Robotics.ROSTCPConnector;
using LaserScan = RosMessageTypes.Sensor.LaserScanMsg;
using RosMessageTypes.Nav;
using static UnityEditor.PlayerSettings;
using System.Drawing;


public class LaserScanSubscriber : MonoBehaviour
{
    public GameObject lidar_scan_holder;
    ROSConnection ros;
    float[] data;
    GameObject[] plt;
    int count = 0;
    float angle_min; float angle_max;
    int L;
    float angle_increment;
    float sphereSize = 0.05f;

    // A flag to indicate when new data has arrived
    private bool isNewMessageReceived = false;

    void Start()
    {
        ros = ROSConnection.GetOrCreateInstance();
        ros.Subscribe<LaserScan>("scan", OnSubscribe);
    }

    // This runs after all Update() functions, ideal for tracking moving objects
    void LateUpdate()
    {
        // Only plot the spheres if a new message has been received
        if (isNewMessageReceived)
        {
            plotSphere();
            isNewMessageReceived = false; // Reset the flag
        }
    }

    void OnSubscribe(LaserScan msg)
    {
        // Store the range data from the message
        data = msg.ranges;

        // Perform the one-time setup on the first message
        if (count == 0)
        {
            angle_min = (float)msg.angle_min;
            angle_max = (float)msg.angle_max;
            L = (int)data.Length;

            plt = new GameObject[L];
            for (int i = 0; i < L; ++i)
            {
                plt[i] = GameObject.CreatePrimitive(PrimitiveType.Sphere);
                plt[i].GetComponent<Renderer>().material.color = UnityEngine.Color.blue;
                plt[i].name = "scan_" + i;
                plt[i].transform.parent = lidar_scan_holder.transform;
                plt[i].transform.localScale = Vector3.zero; // A cleaner way to write this
                plt[i].transform.position = Vector3.zero;
            }
            angle_increment = (angle_max - angle_min) / L;
        }

        count++;
        // Set the flag to true so LateUpdate knows to run the plotting function
        isNewMessageReceived = true;

        // DO NOT call plotSphere() from here anymore.
    }

    void plotSphere()
    {
        Quaternion rot = this.transform.rotation;

        for (int i = 0; i < L; ++i)
        {
            float t = data[i];
            if (float.IsInfinity(t))
            {
                plt[i].transform.localScale = Vector3.zero;
            }
            else
            {
                float r = angle_increment * (float)i + angle_min;
                Vector3 point = rot * returnPlt90(r, t);

                // We use lidar_scan_holder's parent for position, which should be the robot itself
                plt[i].transform.position = this.transform.position + point + new Vector3(0, -0.2f, 0);
                plt[i].transform.localScale = Vector3.one * sphereSize;
            }
        }
    }
    Vector3 returnPlt(float radius, float distance)
    {
        Vector3 v = new Vector3();
        v.x = distance * (float)Math.Cos(radius);
        v.z = distance * (float)Math.Sin(radius);
        return v;
    }

    Vector3 returnPlt90(float radius, float distance)
    {
        Vector3 v = new Vector3();
        // The 90-degree rotation is applied by swapping X/Z and negating the new X
        v.x = -distance * (float)Math.Sin(radius); // Was Z
        v.z = distance * (float)Math.Cos(radius); // Was X
        return v;
    }
}
