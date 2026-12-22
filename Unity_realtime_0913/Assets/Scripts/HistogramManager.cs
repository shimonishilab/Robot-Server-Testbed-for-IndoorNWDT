using System.Collections;
using System.Collections.Generic;
using UnityEngine;

public class HistogramManager : MonoBehaviour
{
    public static HistogramManager Instance { get; private set; }

    public Canvas mainHistogramCanvas;
    public GameObject histogramPrefab;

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
    }

    public void InstantiateHistogramByClickonGrid(GameObject gridobj)
    {
        Debug.Log("get cilcked");
        if (histogramPrefab == null || mainHistogramCanvas == null)
        {
            Debug.LogError("Histogram Prefab or Main Canvas is not assigned in the inspector!");
            return;
        }
        GridData griddata = gridobj.GetComponent<GridData>();
        GameObject newHistogramInstance = Instantiate(histogramPrefab, mainHistogramCanvas.transform);
        newHistogramInstance.name = $"Grid_{griddata.x}_{griddata.y}_{griddata.z}";
        newHistogramInstance.transform.parent = mainHistogramCanvas.transform;
        newHistogramInstance.transform.position = Input.mousePosition;

        HistogramUI histogramUI = newHistogramInstance.GetComponent<HistogramUI>();
        DraggableUI draggableUI = newHistogramInstance.GetComponent<DraggableUI>();


        if (histogramUI != null)
        {
            histogramUI.gridDataObj = gridobj;
            //draggableUI.gridDataObj = gridobj;
            histogramUI.GenerateHistogram(griddata.dataValues, griddata.num_bin, griddata.grid_color, griddata.title);
            draggableUI.GenerateLine(gridobj);
            // Call the public method on the new instance to generate its graph
            //histogramUI.GenerateHistogram(sampleData, 10, Color.blue, "Data at Click");
        }

    }
}
