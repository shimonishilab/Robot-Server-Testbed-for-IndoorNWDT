using UnityEngine;
using UnityEditor;

public class DistanceMeasurer : EditorWindow
{
    // The two GameObjects to measure the distance between.
    private GameObject object1;
    private GameObject object2;

    // The calculated distance between the two objects.
    private float distance;

    // Last known positions to check for updates.
    private Vector3 lastPosition1;
    private Vector3 lastPosition2;

    /// <summary>
    /// Creates a menu item in the Unity Editor under "Tools/Distance Measurer"
    /// to open this custom window.
    /// </summary>
    [MenuItem("Tools/Distance Measurer")]
    public static void ShowWindow()
    {
        // Get existing open window or if none, make a new one.
        GetWindow<DistanceMeasurer>("Distance Measurer");
    }

    /// <summary>
    /// This method is called for rendering and handling GUI events.
    /// It draws the contents of the editor window.
    /// </summary>
    void OnGUI()
    {
        GUILayout.Label("Object Distance Measurer", EditorStyles.boldLabel);
        GUILayout.Space(10);

        EditorGUILayout.HelpBox("Select two GameObjects from your scene to measure the distance between them. The distance will update in real-time.", MessageType.Info);

        GUILayout.Space(10);

        // Create two object fields for the user to drag GameObjects into.
        object1 = (GameObject)EditorGUILayout.ObjectField("Object 1", object1, typeof(GameObject), true);
        object2 = (GameObject)EditorGUILayout.ObjectField("Object 2", object2, typeof(GameObject), true);

        GUILayout.Space(20);

        // Only calculate and display the distance if both objects are assigned.
        if (object1 != null && object2 != null)
        {
            // Calculate the distance between the two object's transform positions.
            distance = Vector3.Distance(object1.transform.position, object2.transform.position);

            // Display the calculated distance in a read-only field.
            EditorGUILayout.LabelField("Distance:", distance.ToString("F3") + " units");
        }
        else
        {
            EditorGUILayout.LabelField("Distance:", "Please select two objects.");
        }
    }

    /// <summary>
    /// This method is called at approximately 100 frames per second.
    /// It's used to check for changes in the objects' positions and repaint the window if necessary.
    /// </summary>
    void Update()
    {
        // If both objects are selected, check if they have moved.
        if (object1 != null && object2 != null)
        {
            // If the current position is different from the last known position,
            // repaint the window to show the updated distance.
            if (object1.transform.position != lastPosition1 || object2.transform.position != lastPosition2)
            {
                // Force the OnGUI method to be called again to update the distance label.
                Repaint();

                // Update the last known positions.
                lastPosition1 = object1.transform.position;
                lastPosition2 = object2.transform.position;
            }
        }
    }
}
