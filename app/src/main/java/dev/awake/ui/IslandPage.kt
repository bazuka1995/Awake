package dev.awake.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.awake.Island

/** An expanded pill in the Island: what's happening, and buttons two in a row. [press] gets the button's id. */
@Composable
fun IslandPage(page: Island.Page, press: (String) -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(painterResource(page.icon), null, Modifier.size(28.dp), tint = c.onSurface)
            Column(Modifier.weight(1f)) {
                Text(page.title, color = c.onSurface, style = MaterialTheme.typography.titleMedium)
                Text(page.body, color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            }
        }
        page.buttons.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { b ->
                    Surface({ press(b.id) }, Modifier.weight(1f).heightIn(min = 52.dp).semantics { selected = b.on }, shape = RoundedCornerShape(20.dp),
                        color = if (b.on) c.primary else c.surfaceContainerHighest, contentColor = if (b.on) c.onPrimary else c.onSurface) {
                        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
                            if (b.on) Icon(Icons.Rounded.Check, null, Modifier.size(18.dp))
                            Text(b.label, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}
