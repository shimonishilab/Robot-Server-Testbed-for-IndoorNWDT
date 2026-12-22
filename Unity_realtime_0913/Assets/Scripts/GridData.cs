using System;
using System.Collections;
using System.Collections.Generic;
using System.Linq;
using Unity.VisualScripting;
using UnityEngine;
using UnityEngine.EventSystems;

public class GridData : MonoBehaviour
{
    // Grid coordinates of this object.
    public int x, y, z;
    public float alpha;
    public int colorindex = -1;
    public Color grid_color;
    // The data stored at this grid location.
    public List<int> dataValues = new List<int>();
    public int num_bin;
    public string title;

    //private GridDataManager dataGridManager; //in parent 


    private static float spareGaussianValue;
    private static bool hasSpareGaussianValue = false;
    /// <summary>
    /// Initializes the DataHolder with its grid coordinates.
    /// </summary>
    public void Initialize(int x, int y, int z, float alpha)
    {
        this.x = x;
        this.y = y;
        this.z = z;
        this.alpha = alpha;
        //dataGridManager = this.GetComponentInParent<GridDataManager>();

    }

    /// <summary>
    /// Adds a new data value to this grid point.
    /// </summary>
    public void AddData(int value)
    {
        dataValues.Add(value);

    }

    public void UpdateAlpha()
    {
        alpha = 0.1f + dataValues.Count*0.05f;
        if (alpha > 1.0f)
            alpha = 1.0f;



    }

    public void MakeInitialTransparent()
    {
        Renderer renderer = GetComponent<Renderer>();
        Material material = new Material(Shader.Find("Standard"));
  

        // Set the rendering mode to "Transparent" to enable alpha blending
        material.SetFloat("_Mode", 3); // 3 = Transparent Rendering Mode
        material.SetInt("_SrcBlend", (int)UnityEngine.Rendering.BlendMode.SrcAlpha);
        material.SetInt("_DstBlend", (int)UnityEngine.Rendering.BlendMode.OneMinusSrcAlpha);
        material.SetInt("_ZWrite", 0);
        material.DisableKeyword("_ALPHATEST_ON");
        material.EnableKeyword("_ALPHABLEND_ON");
        material.DisableKeyword("_ALPHAPREMULTIPLY_ON");
        material.renderQueue = (int)UnityEngine.Rendering.RenderQueue.Transparent;

        // Set the color with the desired transparency
        material.color = new Color(1.0f, 1.0f, 1.0f, alpha);

        // Assign the new transparent material to the cube
        renderer.material = material;
    }
    public string FormatDouble(double number)
    {
        return number.ToString("0.##");
    }

    private void OnMouseDown()
    {
        if (EventSystem.current.IsPointerOverGameObject())
        {
            // If the mouse is over the UI, do nothing.
            // This gives priority to the UI's OnDrag event.
            return;
        }

        if (dataValues.Count == 0)
        {
            Debug.Log($"Clicked on EMPTY grid object {this.gameObject.name}");
            //HistogramUI.GenerateHistogram(dataValues, 1, Color.white);
            return;

        }

        double mean = dataValues.Average();
        double variance = dataValues.Average(v => Math.Pow(v - mean, 2));
        double sd = Math.Sqrt(variance);

        title = $"Grid ({x},{y},{z}) n={dataValues.Count}\n" +
                $"mean={FormatDouble(mean)} dBm, sd={FormatDouble(sd)}";

        float num_bin_float = dataValues.Max() - dataValues.Min() + 1f;
        num_bin = Mathf.CeilToInt(num_bin_float);

        Debug.Log($"Clicked on grid object {this.gameObject.name} at ({title}). " +
                  $"{num_bin} bins contains {string.Join(", ", dataValues)} ");

        HistogramManager.Instance.InstantiateHistogramByClickonGrid(this.gameObject);


        //HistogramUI.Instance.GenerateHistogram(dataValues, (int)num_bin, grid_color, title);
        // You can access the manager to do more complex operations, for example:
        // DataGridManager.Instance.HighlightObject(this.gameObject);
    }
}
