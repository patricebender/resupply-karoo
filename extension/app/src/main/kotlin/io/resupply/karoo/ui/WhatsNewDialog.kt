package io.resupply.karoo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

/**
 * The "what's new in the offered release" popover, shown from the Update section's "What's new"
 * link. A custom [Dialog] (not an AlertDialog) so the whole surface goes to the notes: a slim
 * header row carries the glyph, the version title, and the dismiss X — no full-height icon disc
 * and no bottom button row eating the top and bottom fifths. The single action is an install pill
 * under the notes, so the rider can read what changed and update in one place.
 *
 * Mirrors [ResupplyGapDialog]'s geometry (surface + slim header + scrollable body) so the two
 * popovers read as one family.
 */
@Composable
fun WhatsNewDialog(
    version: String,
    notes: List<String>,
    // Whether the OS lets us drive the installer. False → the pill becomes "Allow installs" and
    // routes to the OS unknown-sources page instead, matching the Update card's rule.
    canInstall: Boolean,
    onInstall: () -> Unit,
    onAllowInstalls: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            // Cap the dialog to most of the (short, ~480dp) Karoo screen and let the NOTES absorb the
            // slack — the header and the install button keep their fixed space first, so the button is
            // never squeezed off-screen on a long changelog (it was, before: a labelless orange bar).
            Column(
                modifier = Modifier
                    .fillMaxHeight(0.9f)
                    .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 16.dp),
            ) {
                // Slim header: a small update glyph + "What's new in v…", with the X close pulled to
                // the far right. No hero disc, no centered title block, no bottom Close row.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Filled.SystemUpdateAlt,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.size(8.dp))
                    Text(
                        "What's new in v$version",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = "Close",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Spacer(Modifier.size(6.dp))
                // The notes get the reclaimed space: weight(1f) so they fill whatever's left between
                // the header and the button and scroll inside it — never pushing the button off-screen.
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(end = 8.dp), // balance the header's tighter end padding for the X
                ) {
                    notes.forEach { note ->
                        Row(modifier = Modifier.padding(vertical = 4.dp)) {
                            Text(
                                "•  ",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                note,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                Spacer(Modifier.size(16.dp))
                // Single full-width action: install straight from here, or route to the OS grant
                // when installs are blocked. The header X is the only dismiss.
                UpdatePrimaryButton(
                    label = if (canInstall) "Update now" else "Allow installs",
                    accent = MaterialTheme.colorScheme.primary,
                    onClick = if (canInstall) onInstall else onAllowInstalls,
                    modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
                )
            }
        }
    }
}
