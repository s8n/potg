// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

object Icons {
    val Printer = icon("M7 8V3h10v5M7 17H4v-7a2 2 0 0 1 2-2h12a2 2 0 0 1 2 2v7h-3M7 14h10v7H7z")
    val Next = icon("M9 5l7 7l-7 7")
    val Back = icon("M15 5l-7 7l7 7")
    val Check = icon("M5 12l5 5l9-10")
    val Plus = icon("M12 5v14M5 12h14")
    val Close = icon("M6 6l12 12M18 6l-12 12")
    val Minus = icon("M5 12h14")
    val Adjust = icon("M4 7h9M19 7h1M4 17h1M11 17h9M16 4.5v5M8 14.5v5")

    val Settings = icon("M12 9a3 3 0 1 0 0 6a3 3 0 0 0 0-6zM10.3 3h3.4l.5 2.6l1.9 1.1l2.5-.9l1.7 3l-2 1.7v2.2l2 1.7l-1.7 3l-2.5-.9l-1.9 1.1l-.5 2.6h-3.4l-.5-2.6l-1.9-1.1l-2.5.9l-1.7-3l2-1.7v-2.2l-2-1.7l1.7-3l2.5.9l1.9-1.1z")

    private fun icon(path: String) = ImageVector.Builder(
        defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
    ).addPath(
        addPathNodes(path), stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f,
        strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
    ).build()
}

@Composable
fun BigButton(text: String, enabled: Boolean = true, onClick: () -> Unit) = Button(
    onClick, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = enabled, shape = RoundedCornerShape(16.dp),
) { Text(text, style = MaterialTheme.typography.titleMedium) }

@Composable
fun SecondButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) = OutlinedButton(
    onClick, modifier.heightIn(min = 48.dp), enabled = enabled, shape = RoundedCornerShape(14.dp),
    border = BorderStroke(1.5.dp, if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
    contentPadding = PaddingValues(horizontal = 18.dp),
) { Text(text) }

@Composable
fun ScreenTitle(title: String, onBack: () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(start = 8.dp, end = 20.dp, top = 12.dp, bottom = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    IconButton(onBack) { Icon(Icons.Back, "Back") }
    Text(
        title, Modifier.padding(start = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun Muted(text: String, modifier: Modifier = Modifier, textAlign: TextAlign? = null) = Text(
    text, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, textAlign = textAlign,
)

/** A titled card with one row for each thing in it. */
@Composable
fun Group(title: String, content: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(
        title, Modifier.padding(start = 16.dp).semantics { heading() },
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleSmall,
    )
    Card(content)
}

@Composable
fun Card(content: @Composable () -> Unit) = Surface(
    Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(20.dp),
) { Column { content() } }

@Composable
fun MessageBar(message: String, onDismiss: () -> Unit) = Surface(
    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(16.dp),
) {
    Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(message, Modifier.weight(1f).padding(vertical = 12.dp))
        TextButton(onDismiss) { Text("Dismiss") }
    }
}

@Composable
fun Line() = HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

@Composable
fun Toggle(label: String, checked: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange).then(modifier).heightIn(min = 52.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(label, Modifier.weight(1f))
    Switch(checked, onCheckedChange = null)
}

@Composable
fun <T> Choice(label: String, value: String, choices: List<T>, name: (T) -> String, modifier: Modifier = Modifier, onChoose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.DropdownList) { open = true }.then(modifier).heightIn(min = 52.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.padding(end = 16.dp))
        Box {
            Text(
                value, Modifier.widthIn(max = 240.dp).padding(vertical = 8.dp),
                color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.End,
            )
            DropdownMenu(open, onDismissRequest = { open = false }) {
                choices.forEach { choice ->
                    DropdownMenuItem(text = { Text(name(choice)) }, onClick = {
                        open = false
                        onChoose(choice)
                    })
                }
            }
        }
    }
}
