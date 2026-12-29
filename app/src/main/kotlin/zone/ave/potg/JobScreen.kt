// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg

import android.app.Activity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

/** Shows a job as a page coming out of the printer. */
@Composable
fun JobScreen(job: JobState) {
    val (color, onColor) = when {
        job.result == JobState.Result.FAILED -> Red to Color.White
        job.stalled -> Amber to Color.White
        else -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
    }
    StatusBarFor(color)
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxWidth().background(color).statusBarsPadding().heightIn(min = 140.dp).padding(horizontal = 24.dp, vertical = 20.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            Arrangement.spacedBy(6.dp, Alignment.Bottom),
        ) {
            val (title, detail) = job.texts()
            Text(
                title, Modifier.semantics { heading() }, color = onColor,
                style = MaterialTheme.typography.headlineMedium.copy(lineBreak = LineBreak.Heading),
            )
            if (detail != null) Text(detail, color = onColor)
        }
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.TopCenter) {
            Box(Modifier.fillMaxWidth().height(26.dp).background(color))
            // The slot, with the paper coming out from behind its lower half
            Box(Modifier.padding(top = 13.dp).widthIn(max = 420.dp).fillMaxWidth(0.76f).height(6.dp).background(Color(0xFF081412), RoundedCornerShape(3.dp)))
            Box(Modifier.padding(top = 16.dp).fillMaxSize().clipToBounds(), Alignment.TopCenter) { Paper(job) }
        }
        Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)) {
            Column(Modifier.navigationBarsPadding().padding(horizontal = 20.dp).padding(top = 22.dp, bottom = 20.dp), Arrangement.spacedBy(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        job.name, Modifier.weight(1f).padding(end = 12.dp),
                        style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                    )
                    if (job.pages > 0) Muted("${job.sent} of ${job.pages} ${if (job.pages == 1) "page" else "pages"} sent")
                }
                if (job.result == null) {
                    val bar = Modifier.fillMaxWidth().height(8.dp)
                    val track = MaterialTheme.colorScheme.outlineVariant
                    if (job.pages > 0) LinearProgressIndicator({ job.sent.toFloat() / job.pages }, bar, trackColor = track, drawStopIndicator = {})
                    else LinearProgressIndicator(bar, trackColor = track)
                    var cancelling by remember(job.id) { mutableStateOf(false) }
                    SecondButton(if (cancelling) "Canceling" else "Cancel", Modifier.fillMaxWidth(), !cancelling) {
                        cancelling = true
                        PrintJobs.cancel(job.id)
                    }
                } else {
                    BigButton(if (job.result == JobState.Result.FAILED) "Close" else "Done", onClick = { PrintJobs.dismiss(job.id) })
                }
            }
        }
    }
}

@Composable
private fun Paper(job: JobState) {
    // How much of the page is still inside the printer. Printers do not say, so this only follows whole pages.
    val inside = remember(job.id) { Animatable(1.05f) }
    LaunchedEffect(job.id, job.sent, job.result) {
        if (job.result == JobState.Result.DONE) {
            inside.animateTo(-0.05f, tween(900, easing = FastOutSlowInEasing))
        } else if (job.result == null) {
            inside.snapTo(1.05f)
            inside.animateTo(0.4f, tween(2400, easing = FastOutSlowInEasing))
        }
    }
    val preview = job.own?.preview
    val ratio = if (preview != null) preview.width.toFloat() / preview.height else 210 / 297f
    Sheet(
        preview, null,
        Modifier.widthIn(max = 420.dp).fillMaxWidth(0.68f).aspectRatio(ratio).graphicsLayer { translationY = -inside.value * size.height },
        job.own?.isGray == true,
    )
}

private fun JobState.texts(): Pair<String, String?> {
    val printer = own?.printer
    return when (result) {
        JobState.Result.DONE -> "Sent to the printer" to (status?.let { "The printer now says: $it" } ?: printer)
        JobState.Result.CANCELLED -> "Canceled" to printer
        JobState.Result.FAILED -> "Printing failed" to status
        null -> when {
            stalled -> {
                val title = "The printer is not taking data"
                val reason = status.orEmpty().removePrefix(title).removePrefix(". ").ifEmpty { "Is it out of paper?" }
                title to reason + (if (reason.last() in ".?!") "" else ".") + " Printing goes on once the printer is ready."
            }
            pages == 0 -> (status ?: "Starting") to printer
            sent == pages -> "Waiting for the printer" to (status?.takeIf { it != "Waiting for the printer" } ?: printer)
            else -> "Sending page $page" to (status ?: printer?.let { "to $it" })
        }
    }
}

/** Keeps the clock and icons in the status bar readable on [color]. */
@Composable
private fun StatusBarFor(color: Color) {
    val view = LocalView.current
    val window = (view.context as? Activity)?.window ?: return
    DisposableEffect(color) {
        val bars = WindowCompat.getInsetsController(window, view)
        val before = bars.isAppearanceLightStatusBars
        bars.isAppearanceLightStatusBars = color.luminance() > 0.4f
        onDispose { bars.isAppearanceLightStatusBars = before }
    }
}
