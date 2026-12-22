using System.Collections;
using System.Collections.Generic;
using UnityEngine;

public class ConfigRoboPosition : MonoBehaviour
{
    float time;
    Camera cam;

    // Start is called before the first frame update
    void Start()
    {
        cam = Camera.main;
    }

    // Update is called once per frame
    void Update()
    {
        time += Time.deltaTime;

        Vector3 cpos = cam.transform.position;
        if (Input.GetMouseButtonDown(0))
        {
            Vector3 mousePos = Input.mousePosition;
            Vector3 tar = Camera.main.ScreenToWorldPoint(new Vector3(mousePos.x, mousePos.y, cpos.y));
            
        }
    }
}
