package jp.ac.osakau.d3c.RadioSignalMeasurement.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.withStyle
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.PermissionState

import jp.ac.osakau.d3c.RadioSignalMeasurement.R

@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun makePermissionList(
    permissions: List<PermissionState>
): AnnotatedString {
    val textStyle = LocalTextStyle.current
    val textMeasurer = rememberTextMeasurer()
    val bullet = "\u2022\t\t"
    val bulletWidth = remember(textStyle, textMeasurer) {
        textMeasurer.measure(text = bullet, style = textStyle).size.width
    }
    val restLine = with(LocalDensity.current) { bulletWidth.toSp() }
    val paragraphStyle = ParagraphStyle(textIndent = TextIndent(restLine = restLine))

    return buildAnnotatedString {
        permissions.forEach { perm ->
            withStyle(style = paragraphStyle) {
                append(bullet)
                append(perm.permission)
            }
        }
    }
}

@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun PermissionDialog(
    title: String,
    permissions: List<PermissionState>,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    if (permissions.isNotEmpty()) {
        AlertDialog(
            icon = { Icon(Icons.Default.Info, contentDescription = null) },
            title = { Text(title) },
            text = {
                Column {
                    Text("%s requires the following permissions.\n".format(stringResource(R.string.app_name)))
                    Text(text = makePermissionList(permissions))
                }
            },
            onDismissRequest = onDismiss,
            confirmButton = {
                TextButton(
                    onClick = onConfirm
                ) {
                    Text("OK")
                }
            }
        )
    }
}
