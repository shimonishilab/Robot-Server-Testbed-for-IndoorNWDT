using System.Collections.Generic;
using System.Linq;
using Unity.VisualScripting;
using UnityEngine;

public class GridDataManager : MonoBehaviour
{


    // Define the dimensions of the grid
    public int width = 1;
    public int height = 2;
    public int depth = 1;

    // Define the transparency level (0.0 = fully transparent, 1.0 = fully opaque)
    [Range(0.0f, 1.0f)]
    public float transparency = 0.1f;
    float maxSignal = 0;//-30f;
    float minSignal = 0;//-85f;
    private Dictionary<Vector3Int, GameObject> gridObjects = new Dictionary<Vector3Int, GameObject>();

    // Singleton instance for easy access from other scripts.
    public static GridDataManager Instance { get; private set; }
    ColorPallete colorPallete;
    private Material[] selectmaterial;

    private void Awake()
    {
        // Singleton pattern
        if (Instance != null && Instance != this)
        {
            Destroy(gameObject);
        }
        else
        {
            Instance = this;

        }

        GenerateInitialGrid();
    }
    void Start()
    {

        colorPallete = GetComponent<ColorPallete>();
        selectmaterial = colorPallete.jetRBmet_materials;
        maxSignal = DataSubscriber.Instance.maximum_signal_level;
        minSignal = DataSubscriber.Instance.minimum_signal_level;

    }



    void UpdateGridObjColor(GridData dataHolder, GameObject gridObject)
    {
        float data_avg = (float)dataHolder.dataValues.Average();
  
        dataHolder.UpdateAlpha();

        float normalizedValue = Mathf.Clamp01((data_avg - minSignal) / (maxSignal - minSignal));
        int colorIndex = Mathf.FloorToInt(normalizedValue * 10);
        colorIndex = Mathf.Clamp(colorIndex, 0, 10); // Ensure the index is within bounds [0, 10]

        Renderer renderer = gridObject.GetComponent<Renderer>();
        if (renderer != null)
        {
            renderer.material = selectmaterial[colorIndex];
            
            Color c1 = renderer.material.color;
            c1.a = 1f;
            dataHolder.grid_color = c1; //not change alpha yet
            dataHolder.colorindex = colorIndex;

            Color c = renderer.material.color;
            c.a = dataHolder.alpha;
            renderer.material.color = c;

            //Debug.Log($"set material {colorIndex} to {gridObject.name} ");
        }
        else 
        {
            Debug.Log($"no renderer of {gridObject.name}");
        }
    }




    void UpdateGridSize()
    {

    }

    void GenerateInitialGrid()
    {
        // Loop through each point in the 3D grid space
        for (int x = 0; x < width; x++)
        {
            for (int y = 0; y < height; y++)
            {
                for (int z = 0; z < depth; z++)
                {
                    CreateGridObject(new Vector3Int(x, y, z));

                }
            }
        }
    }
    private GameObject CreateGridObject(Vector3Int coords)
    {
        GameObject dataobj = GameObject.CreatePrimitive(PrimitiveType.Sphere);
        dataobj.transform.parent = this.transform;
        dataobj.transform.localPosition = new Vector3(coords.x, coords.y, coords.z);
        dataobj.name = $"grid_{coords.x}_{coords.y}_{coords.z}";

        // Add and initialize the DataHolder script.
        GridData dataHolder = dataobj.AddComponent<GridData>();
        dataHolder.Initialize(coords.x, coords.y, coords.z, transparency);
        dataHolder.MakeInitialTransparent();

        // Add the new object to our dictionary for fast lookup.
        gridObjects.Add(coords, dataobj);

        return dataobj;
    }

    public void AddValueToGrid(Vector3 position, float value)
    {
        // Convert the float vector to integer grid coordinates.
        //Vector3Int coords = Vector3Int.RoundToInt(position);
        Vector3Int coords = Vector3Int.FloorToInt(position);

        GameObject gridObject;
        // Try to find the grid object at the specified coordinates.
        if (!gridObjects.TryGetValue(coords, out gridObject))
        {
            // If it's not found, the grid expands automatically by creating it.
            //Debug.Log($"Grid is expanding to include new coordinates: {coords}");
            gridObject = CreateGridObject(coords);
        }
        if (float.IsInfinity(value))
            Debug.Log("VAlue infinity");

        // Add the data to the DataHolder on that cell.
        GridData dataHolder = gridObject.GetComponent<GridData>();
        if (dataHolder != null && !float.IsInfinity(value))
        {
            dataHolder.AddData((int)value);
            //Debug.Log($"Added value {value} to grid cell at {coords}");
            UpdateGridObjColor(dataHolder, gridObject);
        }


    }
    public GridData GetDataHolder(int x, int y, int z)
    {
        Vector3Int coords = new Vector3Int(x, y, z);
        GameObject cellObject;

        if (gridObjects.TryGetValue(coords, out cellObject))
        {
            return cellObject.GetComponent<GridData>();
        }

        // Return null if no object exists at this coordinate.
        return null;
    }

}