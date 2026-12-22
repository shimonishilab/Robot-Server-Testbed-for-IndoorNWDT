using UnityEngine;
using Unity.Robotics.ROSTCPConnector;
using RosMessageTypes.Geometry;
using Unity.Robotics.ROSTCPConnector.ROSGeometry;

/// <summary>
/// This script subscribes to the /amcl_pose topic and updates the
/// position and orientation of the GameObject it is attached to.
/// It automatically handles the coordinate system conversion from ROS to Unity.
/// </summary>
public class AmclPoseSubscriber : MonoBehaviour
{
    [Tooltip("The name of the ROS topic to subscribe to.")]
    public string topicName = "/amcl_pose";

    void Start()
    {
        // Get the ROSConnection instance
        ROSConnection ros = ROSConnection.GetOrCreateInstance();

        // Subscribe to the specified topic with the message type and a callback function
        ros.Subscribe<PoseWithCovarianceStampedMsg>(topicName, OnSubscribe);

        Debug.Log($"Subscribed to {topicName}");
    }


    private void OnSubscribe(PoseWithCovarianceStampedMsg message)
    {

        PoseMsg robotPose = message.pose.pose;

        Vector3 newPosition = new Vector3(
            (float)robotPose.position.x,
            (float)robotPose.position.z, // Map ROS Y to Unity Z for ground plane
            (float)robotPose.position.y  // Map ROS Z to Unity Y
        );

        float rosX = (float)robotPose.orientation.x;
        float rosY = (float)robotPose.orientation.y;
        float rosZ = (float)robotPose.orientation.z;
        float rosW = (float)robotPose.orientation.w;

        // Convert orientation from ROS to Unity coordinates
        //Quaternion rotation = robotPose.orientation//.From<FLU>();

        // Apply the new position and rotation to this GameObject's transform
        Quaternion newRotation = new Quaternion(rosX, rosZ, rosY, -rosW);
        transform.position = newPosition;
        transform.rotation = newRotation;
    }
}