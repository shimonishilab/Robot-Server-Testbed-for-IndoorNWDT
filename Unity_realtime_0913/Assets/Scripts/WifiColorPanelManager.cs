using System.Collections;
using System.Collections.Generic;
using Unity.VisualScripting;
using UnityEngine;
using UnityEngine.UI;

public class WifiColorPanelManager : MonoBehaviour
{
    //SensorGameObjectManager createSphere;
    public Canvas myCanvas;
    //private GameObject panel;
    private List<GameObject> panels = new List<GameObject>(11);
    private Text text_data_desc;

    void Awake()
    {

        
        for (int i = 0; i < 11; i++)
        {
            GameObject panel = myCanvas.transform.Find("ui_holder/c" + i).gameObject;
            //print(panel.name);
            panels.Add(panel);
        }



    }
    public void UpdateTextDataDescription(string newtext)
    {
        text_data_desc.text = newtext;
    }

    public void ChangePanelColorFromIndex(int i, Color c)
    {
        //print("ChangePanelColorFromIndex " + panels[i].name);
        ChangePanelColor(panels[i], c);
    }

    private void ChangePanelColor(GameObject panel, Color c)
    {
        Image panelImage;
        panelImage = panel.GetComponent<Image>();
        if (panelImage != null)
        {
            // Change the color of the panel (e.g., to red)
            panelImage.color = c;// Color.red;
        }
    }

    // Update is called once per frame
    void Update()
    {
        
    }
}
