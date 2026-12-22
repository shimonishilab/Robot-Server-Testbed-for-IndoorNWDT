package jp.ac.osakau.d3c.RadioSignalMeasurement

import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview

import jp.ac.osakau.d3c.RadioSignalMeasurement.ui.theme.D3TrafficDigitalTwinTheme
import jp.ac.osakau.d3c.RadioSignalMeasurement.ui.screen.TopScreen
import jp.ac.osakau.d3c.RadioSignalMeasurement.ui.screen.MainScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            D3TrafficDigitalTwinTheme {
                TopScreen(
                    modifier = Modifier.fillMaxSize()
                ) {
                    MainScreen()
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
fun LightActivityPreview() {
    D3TrafficDigitalTwinTheme {
        TopScreen(modifier = Modifier.fillMaxSize()) {
            MainScreen()
        }
    }
}

@Preview(showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun DarkActivityPreview() {
    D3TrafficDigitalTwinTheme {
        TopScreen(modifier = Modifier.fillMaxSize()) {
            MainScreen()
        }
    }
}