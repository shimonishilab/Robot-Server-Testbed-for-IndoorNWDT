using UnityEngine;
using Unity.Robotics.ROSTCPConnector;
// Import the message type for String messages
using RosMessageTypes.Std;
using UnityEngine.UIElements;

public class DataSubscriber : MonoBehaviour
{
    public GameObject wifi_scan_holder;
    public GameObject data_grid;
    // This variable will hold the parsed data from the JSON string.
    private RobotData receivedData;
    private bool isMessageReceived = false;

    // Reference to the ColorPallete script. You'll need to assign this in the Unity Inspector.
    ColorPallete colorPallete;
    WifiColorPanelManager panelManager;
    GridDataManager dataGrid;

    // Static instance that can be accessed from anywhere.
    public static DataSubscriber Instance { get; private set; }
    public float maximum_signal_level = -30.0f;
    public float minimum_signal_level = -85.0f;
    public Material[] selectmaterial;

    private Vector3 latestMeasurementPosition = Vector3.positiveInfinity;
    private void Awake()
    {
        //Singleton pattern setup.
        if (Instance != null && Instance != this)
        {
            Destroy(gameObject);
        }
        else
        {
            Instance = this;
            //DataGridManager will refer to maximum_signal_level,minimum_signal_level
        }
    }
        void Start()
    {
        colorPallete = GetComponent<ColorPallete>();
        panelManager = GetComponent<WifiColorPanelManager>();
        dataGrid = data_grid.GetComponent<GridDataManager>();
        // Get the ROS connection instance
        ROSConnection ros = ROSConnection.GetOrCreateInstance();
        ros.Subscribe<StringMsg>("/combined_robot_data", OnSubscribe);

        selectmaterial = colorPallete.jetRBmet_materials;

        for (int i = 0; i < selectmaterial.Length; i++)
        {
            //Debug.Log(i);
            panelManager.ChangePanelColorFromIndex(i, colorPallete.jetRB_materials[i].color);
        }

    }



    void CreateMeasurementObj()
    {
        // normally 2 data from 2 raspi
        for (int i = 0; i < receivedData.udp_data.Count; i++)
        {

            // DRAW RAW WIFI OBJ
            float signal_level = ParseMessage2WifiSignal(receivedData.udp_data[i].message);
            //float normalizedValue = Mathf.Clamp01((signal_level - minimum_signal_level) / (maximum_signal_level - minimum_signal_level));
            //// Calculate the index for the color palette (assuming 11 materials, indices 0-10)
            //int colorIndex = Mathf.FloorToInt(normalizedValue * 10);
            //colorIndex = Mathf.Clamp(colorIndex, 0, 10); // Ensure the index is within bounds [0, 10]


            //GameObject wifi_obj = GameObject.CreatePrimitive(PrimitiveType.Sphere);
            //wifi_obj.name = receivedData.udp_data[i].name + "_" + colorIndex.ToString() + "_" + signal_level.ToString();
            //wifi_obj.transform.position = new Vector3(transform.position.x, receivedData.udp_data[i].z_position * 0.01f, transform.position.z); //transform.position;
            //wifi_obj.transform.localScale = Vector3.one * 0.5f;
            //wifi_obj.transform.parent = wifi_scan_holder.transform;

            //ApplyMaterialColor(wifi_obj, colorIndex);
            //Debug.Log(wifi_obj.name + " " + wifi_obj.transform.position);

            Vector3 wifi_obj_pos = new Vector3(transform.position.x, receivedData.udp_data[i].z_position * 0.01f, transform.position.z);
            dataGrid.AddValueToGrid(wifi_obj_pos, signal_level);
            //dataGrid.UpdateGridColor(); 
        }
    }

    void UpdateRobotPosition()
    {
        Vector3 newPosition = new Vector3(
            (float)receivedData.robot_pose.position.x,
            (float)receivedData.robot_pose.position.z, // Map ROS Y to Unity Z for ground plane
            (float)receivedData.robot_pose.position.y  // Map ROS Z to Unity Y
        );

        float rosX = (float)receivedData.robot_pose.orientation_quaternion.x;
        float rosY = (float)receivedData.robot_pose.orientation_quaternion.y;
        float rosZ = (float)receivedData.robot_pose.orientation_quaternion.z;
        float rosW = (float)receivedData.robot_pose.orientation_quaternion.w;

        // x and z coordinate are swap between robot and unity
        Quaternion newRotation = new Quaternion(rosX, rosZ, rosY, -rosW);
        transform.position = newPosition;
        transform.rotation = newRotation;

    }

    void Update()
    {
        if (isMessageReceived)
        {
            //UpdateRobotPosition();
            
            if (Vector3.Distance(transform.position, latestMeasurementPosition) >= 0.1f)
            {
                CreateMeasurementObj(); 
                latestMeasurementPosition = transform.position;
            }
        }
    }

    // Callback function executed when a message is received.
    void OnSubscribe(StringMsg msg)
    {
        // The JSON content is in the 'data' field of the StringMsg.
        string jsonData = msg.data;
        receivedData = JsonUtility.FromJson<RobotData>(jsonData);

        // Check if parsing was successful before using the data.
        if (receivedData != null)
        {
            isMessageReceived = true;

            // You can now easily access any piece of data, for example:
            //Debug.Log($"Timestamp: {receivedData.timestamp} {receivedData.udp_data.Count}");
            //Debug.Log($"Robot Position: {receivedData.robot_pose.position.x} {receivedData.robot_pose.position.y} {receivedData.robot_pose.position.z}");
            //Debug.Log($"First UDP Device Name: {receivedData.udp_data[0].name} ");
            //Debug.Log($"First UDP Device message: {receivedData.udp_data[0].message}");


            
        }
        else
        {
            Debug.LogError("Failed to parse JSON data.");
        }
    }

    public void ApplyMaterialColor(GameObject obj, int colorIndex)
    {

        Renderer renderer = obj.GetComponent<Renderer>();

        // Check if the renderer and colorPallete reference exist, then apply the material
        if (renderer != null && colorPallete != null)
        {
            // Apply the material from the color palette using the calculated index
            //renderer.material = colorPallete.GetJetMaterialByIndex(colorIndex);
            renderer.material = selectmaterial[colorIndex];
            //Debug.Log($"Signal: {signalLevel} dBm, Normalized: {normalizedValue:F2}, Color Index: {colorIndex}");
        }
        else
        {
            if (renderer == null) Debug.LogError("Renderer component not found on wifi_obj.");
            if (colorPallete == null) Debug.LogError("ColorPallete reference is not set in the DataManager's inspector.");
        }
    }

    float ParseMessage2WifiSignal(string udpMessage)
    {
        // udpMessage = "raspiros,2025-09-06 19:53:13,-44"
        string[] messageParts = udpMessage.Split(',');
        if (messageParts.Length >= 3)
        {
            // Try to parse the last part as a float (the signal level)
            if (float.TryParse(messageParts[2], out float signalLevel))
            {
                return signalLevel;
            }
            else
            {
                Debug.LogError("Failed to parse signal level from UDP message part: " + messageParts[2]);
                return Mathf.Infinity;
            }
        }
        else
        {
            Debug.LogError("UDP message format is incorrect. Expected at least 3 parts separated by commas. Message: " + udpMessage);
            return Mathf.Infinity;
        }
    }
}
