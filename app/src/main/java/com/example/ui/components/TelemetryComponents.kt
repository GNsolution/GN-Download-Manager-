package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.db.DownloadSegmentEntity
import com.example.data.db.DownloadStatus
import com.example.data.db.SegmentStatus
import com.example.download.ActiveTransferSummary
import com.example.ui.theme.gnColors
import com.example.util.FormatUtils
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun AmbientGradientBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val bg = MaterialTheme.colorScheme.background
    val gn = MaterialTheme.gnColors

    val orbTransition = rememberInfiniteTransition(label = "ambient_cyan_orbs")
    val phase by orbTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * Math.PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 16000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orb_phase"
    )

    Box(
        modifier = modifier.background(bg)
    ) {
        // Smooth feathered animated radial orbs (avoids expensive 60fps full-screen RenderEffect blur stalls)
        Canvas(
            modifier = Modifier.fillMaxSize()
        ) {
            val w = size.width
            val h = size.height
            val sinP = sin(phase)
            val cosP = cos(phase)

            // Dynamic shifting subtle linear gradient wash
            drawRect(
                brush = Brush.linearGradient(
                    colors = listOf(
                        gn.ambientGlowTop.copy(alpha = gn.ambientGlowTop.alpha * 0.45f),
                        Color.Transparent,
                        gn.ambientGlowBottom.copy(alpha = gn.ambientGlowBottom.alpha * 0.55f)
                    ),
                    start = Offset(w * (0.2f + 0.15f * sinP), 0f),
                    end = Offset(w * (0.8f - 0.15f * cosP), h)
                )
            )

            // Top-left Electric Cyan orb
            val orb1Center = Offset(
                x = w * (0.22f + 0.14f * cosP),
                y = h * (0.16f + 0.08f * sinP)
            )
            val orb1Radius = (w * 0.72f).coerceAtLeast(260f)
            drawCircle(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0.0f to gn.ambientGlowTop,
                        0.42f to gn.ambientGlowTop.copy(alpha = gn.ambientGlowTop.alpha * 0.55f),
                        0.75f to gn.ambientGlowTop.copy(alpha = gn.ambientGlowTop.alpha * 0.18f),
                        1.0f to Color.Transparent
                    ),
                    center = orb1Center,
                    radius = orb1Radius
                ),
                radius = orb1Radius,
                center = orb1Center
            )

            // Mid-right Teal Cyan orb
            val orb2Center = Offset(
                x = w * (0.82f - 0.16f * sinP),
                y = h * (0.48f + 0.11f * cosP)
            )
            val orb2Radius = (w * 0.66f).coerceAtLeast(240f)
            drawCircle(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0.0f to gn.ambientGlowMid,
                        0.42f to gn.ambientGlowMid.copy(alpha = gn.ambientGlowMid.alpha * 0.52f),
                        0.75f to gn.ambientGlowMid.copy(alpha = gn.ambientGlowMid.alpha * 0.16f),
                        1.0f to Color.Transparent
                    ),
                    center = orb2Center,
                    radius = orb2Radius
                ),
                radius = orb2Radius,
                center = orb2Center
            )

            // Bottom-left Azure Cyan orb
            val orb3Center = Offset(
                x = w * (0.34f + 0.18f * sinP),
                y = h * (0.86f - 0.09f * cosP)
            )
            val orb3Radius = (w * 0.78f).coerceAtLeast(280f)
            drawCircle(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0.0f to gn.ambientGlowBottom,
                        0.42f to gn.ambientGlowBottom.copy(alpha = gn.ambientGlowBottom.alpha * 0.52f),
                        0.75f to gn.ambientGlowBottom.copy(alpha = gn.ambientGlowBottom.alpha * 0.16f),
                        1.0f to Color.Transparent
                    ),
                    center = orb3Center,
                    radius = orb3Radius
                ),
                radius = orb3Radius,
                center = orb3Center
            )
        }

        content()
    }
}

@Composable
fun FrostedSheetBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val gn = MaterialTheme.gnColors
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(gn.glassSheetSurface)
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        gn.accentGradientStart.copy(alpha = 0.13f),
                        Color.Transparent
                    ),
                    center = Offset(220f, 40f),
                    radius = 850f
                )
            )
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        gn.glassInnerHighlight.copy(alpha = 0.08f),
                        Color.Transparent,
                        gn.accentGradientEnd.copy(alpha = 0.09f)
                    )
                )
            )
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            content = content
        )
    }
}

@Composable
fun GradientActionButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit
) {
    val start = MaterialTheme.gnColors.accentGradientStart
    val end = MaterialTheme.gnColors.accentGradientEnd
    val shape = RoundedCornerShape(14.dp)
    val bgBrush = if (enabled) {
        Brush.horizontalGradient(listOf(start, end))
    } else {
        Brush.horizontalGradient(
            listOf(
                MaterialTheme.colorScheme.surfaceVariant,
                MaterialTheme.colorScheme.surfaceVariant
            )
        )
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = shape,
        color = Color.Transparent,
        contentColor = if (enabled) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        border = if (enabled) {
            BorderStroke(1.dp, Color.White.copy(alpha = 0.28f))
        } else {
            BorderStroke(1.dp, MaterialTheme.gnColors.borderSubtle)
        },
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .background(bgBrush)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
            content = content
        )
    }
}

@Composable
fun TechnicalSurfaceCard(
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    val gn = MaterialTheme.gnColors
    val borderBrush = if (highlighted) {
        Brush.linearGradient(
            colors = listOf(
                gn.accentGradientStart.copy(alpha = 0.90f),
                gn.glassBorderTop,
                gn.accentGradientEnd.copy(alpha = 0.55f)
            )
        )
    } else {
        Brush.linearGradient(
            colors = listOf(
                gn.glassBorderTop,
                gn.glassBorderBottom
            )
        )
    }
    val glassBrush = Brush.linearGradient(
        colors = if (highlighted) {
            listOf(
                gn.accentGradientStart.copy(alpha = 0.16f),
                gn.glassElevated,
                gn.glassSurface
            )
        } else {
            listOf(
                gn.glassElevated,
                gn.glassSurface
            )
        }
    )
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = Color.Transparent,
        border = BorderStroke(1.dp, borderBrush)
    ) {
        Box(modifier = Modifier.background(glassBrush)) {
            // Subtle specular glass highlight along the top edge
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                Color.Transparent,
                                gn.glassInnerHighlight,
                                gn.accentGradientStart.copy(alpha = 0.25f),
                                Color.Transparent
                            )
                        )
                    )
            )
            Column(
                modifier = Modifier.fillMaxWidth(),
                content = content
            )
        }
    }
}

@Composable
fun TelemetryHeaderBanner(
    summary: ActiveTransferSummary,
    availableStorageBytes: Long,
    recoverableCount: Int,
    onPauseAll: () -> Unit,
    onResumeAllRecoverable: () -> Unit,
    modifier: Modifier = Modifier
) {
    val gn = MaterialTheme.gnColors
    val primary = MaterialTheme.colorScheme.primary

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(
            1.dp,
            Brush.linearGradient(
                listOf(
                    gn.accentGradientStart.copy(alpha = 0.62f),
                    gn.glassBorderTop,
                    gn.accentGradientEnd.copy(alpha = 0.42f)
                )
            )
        ),
        color = Color.Transparent
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.linearGradient(
                        colors = listOf(
                            gn.accentGradientStart.copy(alpha = 0.24f),
                            gn.glassElevated,
                            gn.accentGradientEnd.copy(alpha = 0.16f)
                        )
                    )
                )
                .padding(16.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = CircleShape,
                        color = gn.glassSurface,
                        border = BorderStroke(1.dp, primary.copy(alpha = 0.35f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (summary.activeCount > 0) primary
                                        else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                            )
                            Text(
                                text = if (summary.activeCount > 0) {
                                    "${summary.activeCount} ACTIVE TRANSFER${if (summary.activeCount > 1) "S" else ""}"
                                } else {
                                    "ENGINE STANDBY"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = if (summary.activeCount > 0) primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Surface(
                        shape = CircleShape,
                        color = gn.glassSurface,
                        border = BorderStroke(1.dp, gn.borderSubtle.copy(alpha = 0.6f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Storage,
                                contentDescription = "Available storage",
                                tint = primary,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "${FormatUtils.formatBytes(availableStorageBytes)} free",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom
                ) {
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Speed,
                                contentDescription = "Aggregate download speed",
                                tint = primary,
                                modifier = Modifier.size(22.dp)
                            )
                            Text(
                                text = FormatUtils.formatSpeed(summary.aggregateSpeedBytesPerSec),
                                style = MaterialTheme.typography.headlineSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        if (summary.primaryFileName.isNotBlank()) {
                            Text(
                                text = summary.primaryFileName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (recoverableCount > 0) {
                            FilledTonalButton(
                                onClick = onResumeAllRecoverable,
                                modifier = Modifier.testTag("resume_recoverable_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("Recover ($recoverableCount)")
                            }
                        }
                        if (summary.activeCount > 0) {
                            FilledTonalButton(
                                onClick = onPauseAll,
                                modifier = Modifier.testTag("pause_all_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Pause,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("Pause All")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DownloadStatusBadge(status: DownloadStatus) {
    val (label, tint) = when (status) {
        DownloadStatus.ACTIVE -> "ACTIVE" to MaterialTheme.colorScheme.primary
        DownloadStatus.QUEUED -> "QUEUED" to MaterialTheme.colorScheme.secondary
        DownloadStatus.PROBING -> "PROBING" to MaterialTheme.colorScheme.primary
        DownloadStatus.PAUSED -> "PAUSED" to MaterialTheme.gnColors.warning
        DownloadStatus.RECOVERABLE -> "RECOVER" to MaterialTheme.gnColors.warning
        DownloadStatus.COMPLETED -> "DONE" to MaterialTheme.gnColors.success
        DownloadStatus.FAILED -> "FAILED" to MaterialTheme.gnColors.danger
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = tint.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.50f))
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = tint,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
fun SegmentedProgressStrip(
    segments: List<DownloadSegmentEntity>,
    overallStatus: DownloadStatus,
    modifier: Modifier = Modifier
) {
    val activeColor = MaterialTheme.colorScheme.primary
    val completedColor = MaterialTheme.gnColors.success
    val pausedColor = MaterialTheme.gnColors.warning
    val failedColor = MaterialTheme.gnColors.danger
    val trackColor = MaterialTheme.gnColors.elevatedSurface

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(8.dp)
    ) {
        val count = segments.size.coerceAtLeast(1)
        val gap = if (count > 1) 4.dp.toPx() else 0f
        val totalGap = gap * (count - 1)
        val segWidth = ((size.width - totalGap) / count).coerceAtLeast(2f)
        val radius = CornerRadius(4.dp.toPx(), 4.dp.toPx())

        if (segments.isEmpty()) {
            drawRoundRect(
                color = if (overallStatus == DownloadStatus.COMPLETED) completedColor else trackColor,
                topLeft = Offset.Zero,
                size = size,
                cornerRadius = radius
            )
            return@Canvas
        }

        segments.sortedBy { it.segmentIndex }.forEachIndexed { index, seg ->
            val left = index * (segWidth + gap)
            drawRoundRect(
                color = trackColor,
                topLeft = Offset(left, 0f),
                size = Size(segWidth, size.height),
                cornerRadius = radius
            )
            val segTotal = if (seg.endByte >= seg.startByte) seg.endByte - seg.startByte + 1L else -1L
            val fraction = when {
                overallStatus == DownloadStatus.COMPLETED || seg.status == SegmentStatus.COMPLETED -> 1f
                segTotal > 0L -> (seg.downloadedBytes.toFloat() / segTotal.toFloat()).coerceIn(0f, 1f)
                seg.downloadedBytes > 0L -> 0.5f
                else -> 0f
            }
            if (fraction > 0f) {
                val fillColor = when {
                    overallStatus == DownloadStatus.COMPLETED || seg.status == SegmentStatus.COMPLETED -> completedColor
                    overallStatus == DownloadStatus.FAILED || seg.status == SegmentStatus.FAILED -> failedColor
                    overallStatus == DownloadStatus.PAUSED || overallStatus == DownloadStatus.RECOVERABLE || seg.status == SegmentStatus.PAUSED -> pausedColor
                    else -> activeColor
                }
                drawRoundRect(
                    color = fillColor,
                    topLeft = Offset(left, 0f),
                    size = Size(segWidth * fraction, size.height),
                    cornerRadius = radius
                )
            }
        }
    }
}
