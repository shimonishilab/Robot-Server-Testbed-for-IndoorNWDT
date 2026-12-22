package jp.ac.osakau.d3c.RadioSignalMeasurement.ui.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.unit.dp

@Composable
private fun ExpandableSectionHeader(
    text: String = "No Name",
    isExpanded: Boolean = true,
    onClicked: () -> Unit
) {
    Row(
        modifier = Modifier
            .clickable { onClicked() }
            .background(MaterialTheme.colorScheme.secondary)
            .padding(vertical = 4.dp, horizontal = 8.dp)
    ) {
        val rotation by animateFloatAsState(
            targetValue = if (isExpanded) 0f else -180f,
            animationSpec = tween(500),
            label = text
        )

        Icon(
            Icons.Default.KeyboardArrowUp,
            modifier = Modifier.rotate(rotation),
            contentDescription = null
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = text,
            modifier = Modifier.weight(1.0f)
        )
    }
}

@Composable
private fun ExpandableSectionItem(
    isExpanded: Boolean = true,
    content: @Composable () -> Unit
) {
    AnimatedVisibility(
        visible = isExpanded,
        enter = fadeIn(animationSpec = tween(500)) +
                expandVertically(animationSpec = tween(500)),
        exit = fadeOut(animationSpec = tween(500)) +
                shrinkVertically(animationSpec = tween(500))
    ) {
        Column (
            modifier = Modifier
                .background(MaterialTheme.colorScheme.tertiary)
                .padding(vertical = 4.dp, horizontal = 16.dp)
        ) {
            content()
        }
    }
}

@Composable
fun ExpandableSection(
    name: String = "No Name",
    initiallyExpanded: Boolean = true,
    content: @Composable () -> Unit
) {
    var isExpanded by remember { mutableStateOf(initiallyExpanded) }

    Column {
        ExpandableSectionHeader(
            text = name,
            isExpanded = isExpanded,
            onClicked = { isExpanded = !isExpanded }
        )
        HorizontalDivider(
            thickness = 2.dp,
            color = MaterialTheme.colorScheme.outline
        )
        ExpandableSectionItem(
            isExpanded = isExpanded
        ) {
            content()
        }
    }
}
