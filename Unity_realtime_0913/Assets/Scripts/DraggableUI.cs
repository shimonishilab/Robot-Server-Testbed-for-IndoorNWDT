using UnityEngine;
using UnityEngine.EventSystems;
using UnityEngine.UI; // Required for drag interfaces

public class DraggableUI : MonoBehaviour, IDragHandler, IPointerDownHandler, IPointerUpHandler
{
    public GameObject histogramPanel;
    Color panelColor;
    private RectTransform rectTransform;
    public RectTransform lineimg;
    private Canvas canvas;
    private Camera mainCamera; // Camera for coordinate conversion

    [Tooltip("The material to use for the drag line.")]
    public Material lineMaterial;

    // --- Line Renderer members ---
    private GameObject lineObject;
    //private LineRenderer lineRenderer;

    public GameObject gridDataObj;

    private void Awake()
    {
        rectTransform = GetComponent<RectTransform>();
        canvas = GetComponentInParent<Canvas>();

        // Cache the camera. For "Screen Space - Camera", use canvas.worldCamera.
        // For "Screen Space - Overlay", Camera.main is a common choice.
        mainCamera = (canvas.renderMode == RenderMode.ScreenSpaceOverlay) ? Camera.main : canvas.worldCamera;
        Image img = histogramPanel.GetComponent<Image>();
        if (img != null)
        {
            panelColor = img.color;
            Debug.Log("Histogram Panel color: " + panelColor);
        }

    }
    void LateUpdate()
    {
        // If the line and the target object don't exist, do nothing.
        if ( gridDataObj == null)
        {
            return;
        }
        Vector3 screenPos = mainCamera.WorldToScreenPoint(gridDataObj.transform.position);
        DrawLineImg(screenPos);
    }
    /// <summary>
    /// Called when the mouse button is pressed down on the UI element.
    /// This is where we show the line and set its initial positions.
    /// </summary>
    public void OnPointerDown(PointerEventData eventData)
    {
        rectTransform.SetAsLastSibling();

        lineObject.gameObject.SetActive(true);

        // Set line positions in world space
        UpdateLinePositions(eventData);
    }

    /// <summary>
    /// Called every frame while the UI element is being dragged.
    /// This is where we update the panel's position and the line's endpoint.
    /// </summary>
    public void OnDrag(PointerEventData eventData)
    {
        rectTransform.anchoredPosition += eventData.delta / canvas.scaleFactor;

        // Update line positions in world space
        UpdateLinePositions(eventData);
    }

    /// <summary>
    /// Called when the mouse button is released.
    /// This is where we hide the line.
    /// </summary>
    public void OnPointerUp(PointerEventData eventData)
    {
        //lineObject.SetActive(false);
    }

    /// <summary>
    /// This MonoBehaviour message is called when the GameObject is being destroyed.
    /// It's the perfect place to clean up the line object.
    /// </summary>
    private void OnDestroy()
    {
        if (lineObject != null)
        {
            Destroy(lineObject);
        }
    }

    /// <summary>
    /// Helper method to calculate and set the line's start and end points.
    /// </summary>
    public void UpdateLinePositions(PointerEventData eventData)
    {
        // Determine the Z-depth for the line in the world.
        // For Screen Space - Camera, canvas.planeDistance is ideal.
        // For Screen Space - Overlay, we pick an arbitrary distance in front of the camera.
        //float zDistance = (canvas.renderMode == RenderMode.ScreenSpaceCamera) ? canvas.planeDistance : 10f;

        //// Convert the initial mouse click position (screen space) to a world position
        //Vector3 startPoint = mainCamera.ScreenToWorldPoint(new Vector3(eventData.pressPosition.x, eventData.pressPosition.y, zDistance));
        //Vector3 startPoint = mainCamera.ScreenToWorldPoint(gridDataObj.transform.position);

        //// Convert the panel's current center (screen space) to a world position
        //Vector3 endPoint = mainCamera.ScreenToWorldPoint(new Vector3(rectTransform.position.x, rectTransform.position.y, zDistance));

        //lineRenderer.SetPosition(0, startPoint);
        //lineRenderer.SetPosition(1, endPoint);

        Vector3 screenPos = mainCamera.WorldToScreenPoint(gridDataObj.transform.position);

        DrawLineImg(screenPos);
    }

    public void GenerateLine(GameObject gridobj)
    {
        gridDataObj = gridobj;
        GridData griddata = gridDataObj.GetComponent<GridData>();
        Image img = lineimg.GetComponent<Image>();
        if (img != null)
        {
            //img.color = griddata.grid_color;
            img.color = panelColor;
        }
        //    // --- Setup the Line Object ---
        //    lineObject = new GameObject("DragLine");
        //    lineRenderer = lineObject.AddComponent<LineRenderer>();
        //    //ConfigureLine(lineRenderer);

        //    Debug.Log(griddata.grid_color);

        //    //Color line_color = new Color(griddata.grid_color.r, griddata.grid_color.g, griddata.grid_color.b, griddata.grid_color.a);

        //    lineRenderer.material = new Material(Shader.Find("Sprites/Default"));
        //    lineRenderer.startWidth = 0.05f;
        //    lineRenderer.endWidth = 0.05f;
        //    lineRenderer.startColor = griddata.grid_color;
        //    lineRenderer.endColor = griddata.grid_color;
        //    lineRenderer.positionCount = 2;
        //    // The line must use world space to connect two independent points
        //    lineRenderer.useWorldSpace = true;

        //    lineObject.SetActive(false); // Start with the line hidden
    }

    void DrawLineImg(Vector3 start)
    {
        // Position = midpoint between the two points
        //Vector3 start = gridDataObj.transform.position;

        float halfwidth = rectTransform.rect.width * 0.5f;
        float halfheight = rectTransform.rect.height * 0.5f;
        float offset = 5f;

        //Vector3 end = rectTransform.position;
        //Vector3 end = new Vector3( rectTransform.position.x - halfwidth + offset, rectTransform.position.y, rectTransform.position.z);
        
        Vector3 panel_left = new Vector3(rectTransform.position.x - halfwidth + offset, rectTransform.position.y, rectTransform.position.z);
        Vector3 panel_right = new Vector3(rectTransform.position.x + halfwidth - offset, rectTransform.position.y, rectTransform.position.z);
        //Vector3 panel_top = new Vector3(rectTransform.position.x, rectTransform.position.y + halfheight - offset, rectTransform.position.z);
        //Vector3 panel_bottom = new Vector3(rectTransform.position.x, rectTransform.position.y - halfheight + offset, rectTransform.position.z);

        Vector3 end = FindClosestPanel(start, panel_left, panel_right);

        Vector3 mid = (start + end) / 2f;

        Debug.Log($"draw lineimg from {start} to {end}");


        lineimg.position = mid;

        // Length = distance between the two points
        float length = Vector3.Distance(start, end);
        lineimg.sizeDelta = new Vector2(length, lineimg.sizeDelta.y);

        // Rotation = angle between points
        Vector3 dir = (end - start).normalized;
        float angle = Mathf.Atan2(dir.y, dir.x) * Mathf.Rad2Deg;
        lineimg.rotation = Quaternion.Euler(0, 0, angle);
    }

    public Vector3 FindClosestPanel(Vector3 start, params Vector3[] panels)
    {
        if (panels == null || panels.Length == 0)
        {
            Debug.LogWarning("No panel points provided!");
            return start; // or Vector3.zero
        }

        Vector3 closest = panels[0];
        float minDistanceSqr = (start - closest).sqrMagnitude;

        for (int i = 1; i < panels.Length; i++)
        {
            float distanceSqr = (start - panels[i]).sqrMagnitude;
            if (distanceSqr < minDistanceSqr)
            {
                minDistanceSqr = distanceSqr;
                closest = panels[i];
            }
        }

        return closest;
    }
}