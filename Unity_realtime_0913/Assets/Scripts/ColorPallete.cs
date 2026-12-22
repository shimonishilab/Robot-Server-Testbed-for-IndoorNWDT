using System.Collections;
using System.Collections.Generic;
using Unity.VisualScripting.FullSerializer;
using UnityEngine;

public class ColorPallete : MonoBehaviour
{
    // The static "Instance" that will hold the single object.
    //public static ColorPallete Instance { get; private set; }

    private Color[] colors = new Color[8];
    //private List<Color> jetColors = new List<Color>();
    private List<Color> jetRBColors = new List<Color>();
    private List<Color> jetRBMetColors = new List<Color>();

    public Material black_mat;
    //public Material[] jet_materials = new Material[11];
    public Material[] jetRB_materials = new Material[11];
    public Material[] jetRBmet_materials = new Material[11];



    void Awake()
    {
        //if (Instance != null && Instance != this)
        //{
        //    Destroy(this.gameObject);
        //}
        //else
        //{
        //    // Otherwise, set the Instance to this object.
        //    Instance = this;
        //}

        //JetColorPalette();
        JetRBColorPalette();
        JetRBMetColorPalette();

        black_mat = new Material(Shader.Find("Standard"));
        black_mat.color = new Color(0.0f, 0.0f, 0.0f, 1.0f);
    }




    public Color JetColorMap(float value, float alpha) // float value between 0 and 1
    {
        // "jet_r" colormap approximation
        float r = Mathf.Clamp01(1.5f - Mathf.Abs(4.0f * value - 1.0f));
        float g = Mathf.Clamp01(1.5f - Mathf.Abs(4.0f * value - 2.0f));
        float b = Mathf.Clamp01(1.5f - Mathf.Abs(4.0f * value - 3.0f));
        return new Color(r, g, b, alpha);
    }

    private void JetRBMetColorPalette()
    {

        for (int i = 0; i < jetRBmet_materials.Length; i++)
        {
            float colorvalue = i * 0.1f;
            jetRBMetColors.Add(JetColorMap(colorvalue, 0.7f)); //red to blue

            jetRBmet_materials[i] = new Material(Shader.Find("Standard")); // Create a new material with the Standard shader

            // --- 1. Set up for Transparency --- 
            // This is the standard setup to switch a material to transparent mode via code.
            jetRBmet_materials[i].SetOverrideTag("RenderType", "Transparent");
            jetRBmet_materials[i].SetInt("_SrcBlend", (int)UnityEngine.Rendering.BlendMode.SrcAlpha);
            jetRBmet_materials[i].SetInt("_DstBlend", (int)UnityEngine.Rendering.BlendMode.OneMinusSrcAlpha);
            jetRBmet_materials[i].SetInt("_ZWrite", 0);
            jetRBmet_materials[i].DisableKeyword("_ALPHATEST_ON");
            jetRBmet_materials[i].EnableKeyword("_ALPHABLEND_ON");
            jetRBmet_materials[i].DisableKeyword("_ALPHAPREMULTIPLY_ON");
            jetRBmet_materials[i].renderQueue = (int)UnityEngine.Rendering.RenderQueue.Transparent;

            // --- 2. Make it look Metallic --- 
            // Set the Metallic property (0 = non-metal, 1 = full metal)
            jetRBmet_materials[i].SetFloat("_Metallic", 0.5f);
            // Set the Smoothness/Glossiness property (0 = rough, 1 = smooth/shiny)
            jetRBmet_materials[i].SetFloat("_Glossiness", 0.1f);

            jetRBmet_materials[i].color = jetRBMetColors[i]; // Assign a random color
        }
    }
    private void JetRBColorPalette()
    {

        for (int i = 0; i < jetRB_materials.Length; i++)
        {
            float colorvalue = i * 0.1f;
            jetRBColors.Add(JetColorMap(colorvalue,1.0f)); //red to blue

            jetRB_materials[i] = new Material(Shader.Find("Standard")); // Create a new material with the Standard shader


            jetRB_materials[i].color = jetRBColors[i]; // Assign a random color
        }
    }

    //private void JetColorPalette()
    //{
    //    jetColors.Add(new Color(0.0f, 0.0f, 0.5f)); // Dark Blue
    //    jetColors.Add(new Color(0.0f, 0.0f, 1.0f)); // Blue
    //    jetColors.Add(new Color(0.0f, 0.5f, 1.0f)); // Cyan-Blue
    //    jetColors.Add(new Color(0.0f, 1.0f, 1.0f)); // Cyan
    //    jetColors.Add(new Color(0.0f, 1.0f, 0.0f)); // Green
    //    jetColors.Add(new Color(1.0f, 1.0f, 0.0f)); // Yellow
    //    jetColors.Add(new Color(1.0f, 0.75f, 0.0f)); // Orange
    //    jetColors.Add(new Color(1.0f, 0.4f, 0.0f)); // Red-Orange
    //    jetColors.Add(new Color(1.0f, 0.0f, 0.0f)); // Red
    //    jetColors.Add(new Color(0.5f, 0.0f, 0.0f)); // Dark Red
    //    jetColors.Add(new Color(0.3f, 0.0f, 0.0f)); // Deep Dark Red
    //    for (int i = 0; i < jet_materials.Length; i++)
    //    {
    //        float colorvalue = i * 0.1f;
    //        jet_materials[i] = new Material(Shader.Find("Standard")); // Create a new material with the Standard shader
    //        jet_materials[i].color = jetColors[i]; // Assign a random color
    //    }
    //}


}

