package io.resupply.karoo.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

// The one header geometry shared by every view, so all headers read as one family: 16dp edge
// insets, 6dp top/bottom, a 36dp back-arrow/action slot holding a 26dp glyph, and a titleMedium
// title. The overview (WaybookScreen) has its own wordmark + action cluster but reuses the same
// [AppHeaderAction] slot so its icons match these exactly.

/**
 * One header icon: a 36dp tappable slot holding a 26dp glyph tinted by [tint]. The slot hugs the
 * glyph so icons sit close with tight, even spacing instead of being marooned in oversized boxes.
 * The single shared shape for every header action (back arrow, settings gear, favorites star, the
 * resupply-gap warning, trashcan, refresh, …) so all are the SAME size across all views. [tint]
 * carries any state; the slot geometry and glyph size never change. [enabled] false greys the tap
 * out — pass an already-muted [tint] to match.
 */
@Composable
fun AppHeaderAction(
    icon: ImageVector,
    contentDescription: String?,
    tint: Color,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(36.dp)) {
        Icon(icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(26.dp))
    }
}

/**
 * The shared back-nav top bar: a 36dp back-arrow slot, the page [title] in titleMedium (flexing so it
 * never pushes the trailing actions off-screen and ellipsizing if it must), then any [trailing]
 * actions — tight and evenly spaced, same as the overview's icon cluster. Same insets and icon sizing
 * as the overview header so every view's header is identical in geometry.
 */
@Composable
fun AppTopBar(
    title: String,
    onBack: () -> Unit,
    trailing: @Composable (RowScope.() -> Unit) = {},
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppHeaderAction(
            icon = Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = "Back",
            tint = MaterialTheme.colorScheme.onSurface,
            onClick = onBack,
        )
        Spacer(Modifier.size(8.dp))
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        trailing()
    }
}
