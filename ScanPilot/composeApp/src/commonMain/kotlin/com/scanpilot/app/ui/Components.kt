package com.scanpilot.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scanpilot.core.live.Sample
import com.scanpilot.core.profile.Confidence
import com.scanpilot.core.util.fmt

private val Accent = Color(0xFF29B6F6)
private val Warn = Color(0xFFFFB300)
val Danger = Color(0xFFE53935)
val Ok = Color(0xFF43A047)

@Composable
fun ScanPilotTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme = if (dark) darkColorScheme(
        primary = Accent, secondary = Color(0xFF80CBC4), tertiary = Warn, error = Danger,
        background = Color(0xFF0E1116), surface = Color(0xFF151A21), surfaceVariant = Color(0xFF1E252E),
    ) else lightColorScheme(primary = Color(0xFF0277BD), secondary = Color(0xFF00796B), tertiary = Color(0xFFF57C00), error = Danger)
    MaterialTheme(colorScheme = scheme) { Surface(color = MaterialTheme.colorScheme.background, content = content) }
}

@Composable
fun SectionCard(title: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null, content: @Composable () -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth().padding(vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                action?.invoke()
            }
            Spacer(Modifier.padding(top = 6.dp))
            content()
        }
    }
}

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String = "Continue", danger: Boolean = false, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = { onDismiss(); onConfirm() }) {
                Text(confirm, color = if (danger) Danger else MaterialTheme.colorScheme.primary)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun ConfidenceTag(c: Confidence) {
    val color = when (c) {
        Confidence.STANDARD, Confidence.VERIFIED -> Ok
        Confidence.COMMUNITY -> Warn
        Confidence.EXPERIMENTAL -> Danger
    }
    Text(c.label, color = color, style = MaterialTheme.typography.labelSmall)
}

/** 240° arc gauge. */
@Composable
fun Gauge(value: Double?, min: Double, max: Double, label: String, unit: String, modifier: Modifier = Modifier) {
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    val fraction = if (value == null || value.isNaN() || max <= min) 0f else ((value - min) / (max - min)).toFloat().coerceIn(0f, 1f)
    val color = when {
        fraction > 0.9f -> Danger
        fraction > 0.75f -> Warn
        else -> Accent
    }
    Box(modifier.aspectRatio(1f).padding(6.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val stroke = size.minDimension * 0.09f
            val d = size.minDimension - stroke
            val topLeft = Offset((size.width - d) / 2, (size.height - d) / 2)
            drawArc(track, 150f, 240f, false, topLeft, Size(d, d), style = Stroke(stroke, cap = StrokeCap.Round))
            if (fraction > 0f) drawArc(color, 150f, 240f * fraction, false, topLeft, Size(d, d), style = Stroke(stroke, cap = StrokeCap.Round))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                value?.let { formatValue(it) } ?: "—",
                fontSize = 26.sp, fontWeight = FontWeight.Bold, maxLines = 1,
            )
            Text(unit, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center, modifier = Modifier.width(110.dp))
        }
    }
}

fun formatValue(v: Double): String = when {
    v.isNaN() -> "—"
    kotlin.math.abs(v) >= 100 -> v.fmt(0)
    kotlin.math.abs(v) >= 10 -> v.fmt(1)
    else -> v.fmt(2)
}

/** Simple line chart of recent samples. */
@Composable
fun LineChart(samples: List<Sample>, min: Double, max: Double, modifier: Modifier = Modifier, convert: (Double) -> Double = { it }) {
    val grid = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)
    val line = MaterialTheme.colorScheme.primary
    Canvas(modifier.fillMaxWidth()) {
        for (i in 0..4) {
            val y = size.height * i / 4
            drawLine(grid, Offset(0f, y), Offset(size.width, y), 1f)
        }
        if (samples.size < 2) return@Canvas
        val t0 = samples.first().t; val t1 = samples.last().t
        val span = (t1 - t0).coerceAtLeast(1).toFloat()
        val values = samples.map { convert(it.v) }
        val lo = minOf(min, values.minOrNull() ?: min); val hi = maxOf(max, values.maxOrNull() ?: max)
        val range = (hi - lo).takeIf { it > 0 } ?: 1.0
        val path = Path()
        samples.forEachIndexed { i, s ->
            val x = (s.t - t0) / span * size.width
            val y = size.height - ((values[i] - lo) / range).toFloat() * size.height
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, line, style = Stroke(3f))
    }
}

@Composable
fun KeyValue(key: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(key, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), modifier = Modifier.weight(0.45f))
        Text(value, modifier = Modifier.weight(0.55f), textAlign = TextAlign.End)
    }
}
