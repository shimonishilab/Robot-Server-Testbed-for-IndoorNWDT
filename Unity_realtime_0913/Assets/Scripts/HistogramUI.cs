using UnityEngine;
using UnityEngine.UI;
using System.Collections.Generic;
using System.Linq;
using Unity.VisualScripting;
using UnityEngine.UIElements;

/// <summary>
/// Manages the creation and display of a histogram on a UI Canvas.
/// This script should be placed on a manager object in your scene.
/// </summary>
public class HistogramUI : MonoBehaviour
{
    //public static HistogramUI Instance { get; private set; }

    [Header("UI References")]
    [Tooltip("The parent GameObject for the histogram UI elements.")]
    public GameObject histogramPanel; // The entire panel (can be shown/hidden)
    [Tooltip("The RectTransform that will contain the generated bars.")]
    public RectTransform barContainer;
    [Tooltip("A prefab for the UI Image that will be used as a bar.")]
    public GameObject barPrefab;
    [Tooltip("Text to display the title, e.g., coordinates of the data source.")]
    public Text titleText;

    [Tooltip("Text to display min/max value labels.")]
    public Text minLabel;
    public Text maxLabel;
    public Text meanLabel;
    public Text heightLabel;

    public UnityEngine.UI.Button closebutton;

    public GameObject gridDataObj;

    private void Awake()
    {
        closebutton.onClick.AddListener(ClosePanel);
        histogramPanel.SetActive(false);

    }

    /// <summary>
    /// The main function to generate and display the histogram.
    /// </summary>
    /// <param name="data">The list of float values to plot.</param>
    /// <param name="numberOfBins">How many bars the histogram should have.</param>
    /// <param name="title">An optional title for the histogram chart.</param>
    public void GenerateHistogram(List<int> data, int numberOfBins, Color gridcolor, string title = "Histogram")
    {
        if (data == null || data.Count == 0)
        {
            Debug.Log("No data to display in histogram.");
            // Optionally show a message on the UI
            titleText.text = $"{title}\n(No Data)";
            ClearHistogram();
            histogramPanel.SetActive(true);
            return;
        }
        if (numberOfBins > 10)
            numberOfBins = 10;

        // --- 1. Data Processing ---
        int minValue = data.Min();
        int maxValue = data.Max();
        double avgValue = data.Average();

        // Update UI Labels
        titleText.text = title;
        minLabel.text = minValue.ToString(); // Format to 2 decimal places
        maxLabel.text = maxValue.ToString();

        minLabel.rectTransform.anchoredPosition = new Vector2(-12* numberOfBins/2, 3);
        maxLabel.rectTransform.anchoredPosition = new Vector2(12 * numberOfBins / 2, 3);

        if (numberOfBins == 1)
            maxLabel.text = "";

        // Create bins to hold the frequency counts
        int[] bins = new int[numberOfBins];
        float binWidth = (maxValue - minValue) / numberOfBins;

        // Edge case for when all values are the same
        if (binWidth == 0)
        {
            binWidth = 1; // Prevent division by zero
        }

        // Populate the bins
        foreach (float value in data)
        {
            // Clamp the index to be within the bounds of the array
            int binIndex = Mathf.Clamp((int)((value - minValue) / binWidth), 0, numberOfBins - 1);
            bins[binIndex]++;
        }

        // Find the bin with the highest frequency for normalization
        int maxFrequency = bins.Max();
        heightLabel.text = maxFrequency.ToString();
        //heightLabel.rectTransform.anchoredPosition = new Vector2(0,1);

        // --- 2. UI Generation ---
        ClearHistogram(); // Remove old bars

        for (int i = 0; i < numberOfBins; i++)
        {
            GameObject bar = Instantiate(barPrefab, barContainer);
            bar.name = $"Bar_{i}";
            UnityEngine.UI.Image barImage = bar.GetComponent<UnityEngine.UI.Image>();
            if (barImage != null)
            {
                barImage.color = gridcolor; // Set to any color
            }

            RectTransform barRect = bar.GetComponent<RectTransform>();
            if (barRect == null) continue;

            // Normalize the height (0 to 1) based on the max frequency
            float normalizedHeight = (float)bins[i] / maxFrequency;
            //Debug.Log($" bin {i} height {normalizedHeight} {barContainer.rect.height}");

            // Set the bar's height. We use anchoredPosition and sizeDelta for flexibility.
            // This assumes the bars are anchored to the bottom of the container.
            barRect.anchoredPosition = new Vector2(barRect.anchoredPosition.x, 0);
            barRect.sizeDelta = new Vector2(barRect.sizeDelta.x, normalizedHeight * barContainer.rect.height);

   
        }

        histogramPanel.SetActive(true);
    }

    /// <summary>
    /// Hides the histogram panel.
    /// </summary>
    public void ClosePanel()
    {
        Debug.Log("ClosePanel");
        if (histogramPanel != null)
        {
            Destroy(histogramPanel);
        }
        //histogramPanel.SetActive(false);
    }

    /// <summary>
    /// Destroys all previously generated bar GameObjects.
    /// </summary>
    private void ClearHistogram()
    {
        foreach (Transform child in barContainer)
        {
            Destroy(child.gameObject);
        }
    }
}
