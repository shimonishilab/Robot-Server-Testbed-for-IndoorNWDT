using UnityEngine;

public class CameraController : MonoBehaviour
{
    private float rotateSpeed = 50f;
    private float moveSpeed = 50f;
    private float moveSpeedK = 20f;
    private float speedadj = 10f;
    private float speedadj2 = 1f;
    private float zoomSpeed = 10f; // Speed at which the camera moves forward/backward

    private float xRotation = 0f;
    private float yRotation = 0f;
    private float zRotation = 0f;

    void Start()
    {
        // Initialize all three rotation variables from the camera's starting orientation
        xRotation = transform.eulerAngles.x;
        yRotation = transform.eulerAngles.y;
        zRotation = transform.eulerAngles.z;
    }

    void Update()
    {
        if (Input.GetMouseButton(2) && (Input.GetKey(KeyCode.LeftShift)) )
        {
            RotateCameraZ(); // Move Z (CW,CCW)
        }
        else if (Input.GetMouseButton(2)) 
        {
            MoveCameraWithMouse(); // Move camera 
        }
        else if (Input.GetMouseButton(1)) 
        {
            RotateCameraXY(); // Move XY 
        }

        MoveCameraWithKeyboard();
        ZoomCamera();
    }

    void RotateCameraXY()
    {
        float mouseX = Input.GetAxis("Mouse X") * rotateSpeed * Time.deltaTime * speedadj;
        float mouseY = Input.GetAxis("Mouse Y") * rotateSpeed * Time.deltaTime * speedadj;

        xRotation -= mouseY;
        xRotation = Mathf.Clamp(xRotation, 10f, 170f);
        yRotation += mouseX;

        transform.localRotation = Quaternion.Euler(xRotation, yRotation, zRotation);
    }
    void RotateCameraZ()
    {
        float mouseX = Input.GetAxis("Mouse X") * rotateSpeed * Time.deltaTime * speedadj;

        zRotation += mouseX;

        transform.localRotation = Quaternion.Euler(xRotation, yRotation, zRotation);
    }

    void MoveCameraWithKeyboard()
    {
        float moveX = Input.GetAxis("Horizontal"); // A and D or Left and Right Arrow
        float moveZ = Input.GetAxis("Vertical");   // W and S or Up and Down Arrow

        Vector3 move = transform.right * moveX + transform.forward * moveZ;
        transform.position += move * moveSpeedK * Time.deltaTime;
    }

    void ZoomCamera()
    {
        float scrollInput = Input.GetAxis("Mouse ScrollWheel");
        if (scrollInput != 0.0f)
        {
            Vector3 move = transform.forward * scrollInput;
            transform.position += move * moveSpeed * Time.deltaTime * zoomSpeed;
        }
    }

    void MoveCameraWithMouse()
    {
        float mouseX = Input.GetAxis("Mouse X") * -moveSpeed * Time.deltaTime * speedadj2;
        float mouseY = Input.GetAxis("Mouse Y") * -moveSpeed * Time.deltaTime * speedadj2;

        transform.position += transform.right * mouseX;
        transform.position += transform.up * mouseY;
    }
}