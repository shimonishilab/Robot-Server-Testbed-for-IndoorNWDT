package jp.ac.osakau.d3c.RadioSignalMeasurement.ui.component

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun LabeledText(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    color: Color = LocalContentColor.current
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp)
    ) {
        Box(contentAlignment = Alignment.CenterStart) {
            Text(label)
        }
        Spacer(modifier = Modifier.weight(1.0f))
        Box(contentAlignment = Alignment.CenterEnd) {
            Text(value, color = color, modifier = modifier)
        }
    }
}

private val FIELD_HEIGHT = 44.dp
private val LABEL_WIDTH = 128.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LabeledTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    isError: Boolean,
    onErrorMessage: String = "",
    enabled: Boolean = true,
    trailingIcon: @Composable (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    // Shown on the label's line as "label : action".
    labelAction: @Composable (() -> Unit)? = null,
    // Puts the box after the label on one line instead of under it.
    inline: Boolean = false,
    // Small hint under the box.
    helperText: String? = null,
    placeholderColor: Color = Color.LightGray,
) {
    val labelStyle = LocalTextStyle.current.merge(fontWeight = FontWeight.Bold)
    val textColor = LocalContentColor.current
    val colors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = textColor,
        unfocusedTextColor = textColor,
        errorTextColor = textColor,
        focusedBorderColor = Color.Blue,
        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
        errorBorderColor = MaterialTheme.colorScheme.errorContainer,
        focusedLabelColor = Color.Blue,
        unfocusedLabelColor = MaterialTheme.colorScheme.outlineVariant,
        errorLabelColor = MaterialTheme.colorScheme.errorContainer
    )
    // OutlinedTextField has fixed inner padding that does not fit this height, so
    // the same box is built from its parts.
    val field: @Composable (Modifier) -> Unit = { fieldModifier ->
        val interactionSource = remember { MutableInteractionSource() }
        val textStyle = LocalTextStyle.current.merge(
            color = if (enabled) textColor else textColor.copy(alpha = 0.38f)
        )
        // Lets a trailing button fit inside the box instead of stretching it.
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                singleLine = true,
                textStyle = textStyle,
                cursorBrush = SolidColor(Color.Blue),
                interactionSource = interactionSource,
                // A minimum, so a large system font is not clipped.
                modifier = fieldModifier
                    .padding(vertical = 2.dp)
                    .heightIn(min = FIELD_HEIGHT),
                decorationBox = { innerTextField ->
                    OutlinedTextFieldDefaults.DecorationBox(
                        value = value,
                        innerTextField = innerTextField,
                        enabled = enabled,
                        singleLine = true,
                        visualTransformation = VisualTransformation.None,
                        interactionSource = interactionSource,
                        isError = isError,
                        placeholder = {
                            Text(text = placeholder, color = placeholderColor, maxLines = 1)
                        },
                        trailingIcon = trailingIcon,
                        colors = colors,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        container = {
                            OutlinedTextFieldDefaults.Container(
                                enabled = enabled,
                                isError = isError,
                                interactionSource = interactionSource,
                                colors = colors
                            )
                        }
                    )
                }
            )
        }
    }
    val errorText: @Composable (Modifier) -> Unit = { textModifier ->
        if (isError) Text(
            text = onErrorMessage,
            color = MaterialTheme.colorScheme.onError,
            style = MaterialTheme.typography.bodySmall,
            modifier = textModifier
        )
    }
    // Starts at the left edge, under the label.
    val helper: @Composable () -> Unit = {
        if (helperText != null) Text(text = helperText, style = MaterialTheme.typography.bodySmall)
    }
    if (inline) {
        Column(modifier = modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // The fixed width lines the boxes up.
                Text(text = label, style = labelStyle, modifier = Modifier.width(LABEL_WIDTH))
                field(Modifier.weight(1f))
            }
            errorText(Modifier.padding(start = LABEL_WIDTH))
            helper()
        }
    } else {
        Column(modifier = modifier) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (labelAction == null) label else "$label :",
                    style = labelStyle
                )
                labelAction?.invoke()
            }
            field(Modifier.fillMaxWidth())
            errorText(Modifier)
            helper()
        }
    }
}
