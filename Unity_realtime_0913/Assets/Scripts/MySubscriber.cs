using System.Collections;
using System.Collections.Generic;
using System;
using UnityEngine;
using Unity.Robotics.ROSTCPConnector;
using Amcl = RosMessageTypes.Geometry.PoseWithCovarianceStampedMsg;
using Unity.VisualScripting;

public class MySubscriber : MonoBehaviour
{
    ROSConnection ros;

    private Vector3 position;
    private Quaternion rot;
    int epoc;
    float rate;
    float sec;

    Camera cam;

    // 初期化時に呼ばれる
    void Start()
    {
        // ROSコネクションの取得
        ros = ROSConnection.GetOrCreateInstance();

        // サブスクライバーの登録
        ros.Subscribe<Amcl>("amcl_pose", OnSubscribe); 

        epoc = 0;
        rate = 0.1f;
        sec = 0.0f;

        this.transform.position = Vector3.one * 0;
        cam = Camera.main;
    }

    void Update()
    {
        sec += Time.deltaTime;
        if (epoc == 0) { return; }
        if (sec > rate)
        {
            Vector3 pos = this.transform.position;
            Vector3 liner = position;
         
            pos.x = liner.x; //+ primary_position.x;
            pos.z = liner.z; //+ primary_position.z;
            transform.rotation = rot;
            transform.position = pos;
            
            sec = 0.0f;
        }
    }

    // サブスクライブ時に呼ばれる
    void OnSubscribe(Amcl msg)
    {
        print(msg.pose.pose.position);
        epoc++;
        position = new Vector3((float)msg.pose.pose.position.x, (float)msg.pose.pose.position.z, (float)msg.pose.pose.position.y);
        
        rot = new Quaternion((float)msg.pose.pose.orientation.x, (float)msg.pose.pose.orientation.z, (float)msg.pose.pose.orientation.y,
            -(float)msg.pose.pose.orientation.w); 
        
    }

    public Vector3 GetPosition()
    {
        if (epoc == 0) { return Vector3.one * 1000; }
        else
        {
            return position;
        }
    }

}