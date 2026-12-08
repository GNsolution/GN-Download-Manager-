package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Hd
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.media.ResolvedMediaVariant
import com.example.media.StreamKind
import com.example.ui.theme.gnColors
import com.example.util.FormatUtils
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UnifiedQualityPickerSheet(
    title: String,
    sourceDomain: String,
    thumbnailUrl: String?,
    isResolving: Boolean,
    variants: List<ResolvedMediaVariant>,
    isProtectedBlobSite: Boolean,
    noticeMessage: String?,
    defaultSegments: Int,
    resolvingStageText: String = "Parsing video resolutions (1080p, 720p, 360p) and audio tracks...",
    onRescan: (() -> Unit)? = null,
    onWatchFree: (() -> Unit)? = null,
    onSearchOpenMedia: ((String) -> Unit)? = null,
    onOpenInBrowser: (() -> Unit)? = null,
    onPlayToCapture: (() -> Unit)? = null,
    onReloadCleanMode: (() -> Unit)? = null,
    onPreviewVariant: (ResolvedMediaVariant) -> Unit,
    onDownloadVariant: (ResolvedMediaVariant, Int, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var selectedVariantId by remember(variants) {
        mutableStateOf(variants.firstOrNull()?.id)
    }
    LaunchedEffect(variants) {
        if (variants.none { it.id == selectedVariantId }) {
            selectedVariantId = variants.firstOrNull()?.id
        }
    }

    var segmentSlider by rememberSaveable { mutableFloatStateOf(defaultSegments.coerceIn(1, 8).toFloat()) }
    var extractAudioAfter by rememberSaveable { mutableStateOf(false) }

    val selectedVariant = variants.firstOrNull { it.id == selectedVariantId } ?: variants.firstOrNull()
    val gn = MaterialTheme.gnColors

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = gn.glassSheetSurface
    ) {
        FrostedSheetBackdrop {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
            // Frosted Gradient Header Card
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = Color.Transparent,
                border = BorderStroke(
                    1.dp,
                    Brush.linearGradient(listOf(gn.glassBorderTop, gn.glassBorderBottom))
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    gn.accentGradientStart.copy(alpha = 0.14f),
                                    gn.glassElevated,
                                    gn.glassSurface
                                )
                            )
                        )
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (!thumbnailUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = thumbnailUrl,
                            contentDescription = title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(10.dp))
                        )
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = title.ifBlank { "Select Quality & Format" },
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (sourceDomain.isNotBlank()) {
                            Text(
                                text = sourceDomain.uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    if (onRescan != null) {
                        TextButton(
                            onClick = onRescan,
                            modifier = Modifier.testTag("quality_sheet_rescan")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Rescan")
                        }
                    }
                }
            }

            if (isResolving) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = gn.glassElevated,
                    border = BorderStroke(1.dp, gn.glassBorderBottom)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(
                            text = resolvingStageText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            if (!noticeMessage.isNullOrBlank() && (!isResolving || variants.isEmpty())) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = Color.Transparent,
                    border = BorderStroke(
                        1.dp,
                        Brush.linearGradient(
                            listOf(
                                MaterialTheme.gnColors.warning.copy(alpha = 0.5f),
                                gn.glassBorderBottom
                            )
                        )
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.linearGradient(
                                    listOf(
                                        MaterialTheme.gnColors.warning.copy(alpha = 0.10f),
                                        gn.glassElevated
                                    )
                                )
                            )
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Default.WarningAmber,
                                contentDescription = null,
                                tint = MaterialTheme.gnColors.warning,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = noticeMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        if (variants.isEmpty()) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (onWatchFree != null) {
                                        GradientActionButton(
                                            onClick = onWatchFree,
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(48.dp)
                                                .testTag("quality_watch_free_button")
                                        ) {
                                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Watch Free", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    } else if (onPlayToCapture != null) {
                                        GradientActionButton(
                                            onClick = onPlayToCapture,
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(48.dp)
                                                .testTag("quality_play_to_capture_button")
                                        ) {
                                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Play & Capture", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                    if (onOpenInBrowser != null) {
                                        if (onWatchFree == null && onPlayToCapture == null) {
                                            GradientActionButton(
                                                onClick = onOpenInBrowser,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(48.dp)
                                                    .testTag("quality_open_browser_button")
                                            ) {
                                                Icon(Icons.Default.Language, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("IDM Browser", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                        } else {
                                            OutlinedButton(
                                                onClick = onOpenInBrowser,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(48.dp)
                                                    .testTag("quality_open_browser_button")
                                            ) {
                                                Icon(Icons.Default.Language, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("IDM Browser", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                        }
                                    } else if (onReloadCleanMode != null) {
                                        OutlinedButton(
                                            onClick = onReloadCleanMode,
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(48.dp)
                                                .testTag("quality_reload_clean_button")
                                        ) {
                                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Clean Mode", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                                if (onSearchOpenMedia != null && onWatchFree == null) {
                                    OutlinedButton(
                                        onClick = { onSearchOpenMedia(title) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(48.dp)
                                            .testTag("quality_search_discover_button")
                                    ) {
                                        Icon(Icons.Default.Explore, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Search Open Media", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (variants.isNotEmpty()) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(variants, key = { it.id }) { variant ->
                        val isSelected = variant.id == selectedVariant?.id
                        val rowBorder = if (isSelected) {
                            Brush.linearGradient(listOf(gn.accentGradientStart, gn.accentGradientEnd))
                        } else {
                            Brush.linearGradient(listOf(gn.glassBorderTop, gn.glassBorderBottom))
                        }
                        val rowBg = if (isSelected) {
                            Brush.linearGradient(
                                listOf(
                                    gn.accentGradientStart.copy(alpha = 0.20f),
                                    gn.glassElevated
                                )
                            )
                        } else {
                            Brush.linearGradient(listOf(gn.glassElevated, gn.glassSurface))
                        }
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = Color.Transparent,
                            border = BorderStroke(1.dp, rowBorder),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.small)
                                .clickable { selectedVariantId = variant.id }
                                .testTag("variant_row_${variant.id}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(rowBg)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                    contentDescription = null,
                                    tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                                Icon(
                                    imageVector = if (variant.isAudioOnly) Icons.Default.MusicNote else Icons.Default.Hd,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = variant.label,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    val sizeLabel = if (variant.sizeBytes > 0L) {
                                        " • ${FormatUtils.formatBytes(variant.sizeBytes)}"
                                    } else if (variant.streamKind == StreamKind.HLS) {
                                        " • Auto-Merge MP4"
                                    } else ""
                                    Text(
                                        text = "${variant.formatTag}$sizeLabel",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(
                                    onClick = { onPreviewVariant(variant) },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("preview_variant_${variant.id}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.PlayArrow,
                                        contentDescription = "Preview stream",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }

                if (selectedVariant != null) {
                    if (!selectedVariant.isAudioOnly) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = gn.glassElevated,
                            border = BorderStroke(1.dp, gn.glassBorderBottom)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        Icons.Default.AudioFile,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Column {
                                        Text(
                                            text = "Also extract audio (.m4a)",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = "Save standalone audio alongside video",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                Switch(
                                    checked = extractAudioAfter,
                                    onCheckedChange = { extractAudioAfter = it },
                                    modifier = Modifier.testTag("extract_audio_after_switch")
                                )
                            }
                        }
                    }

                    if (selectedVariant.streamKind == StreamKind.PROGRESSIVE) {
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("Parallel Connections", style = MaterialTheme.typography.labelLarge)
                                Text(
                                    text = "${segmentSlider.roundToInt()} threads",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Slider(
                                value = segmentSlider,
                                onValueChange = { segmentSlider = it },
                                valueRange = 1f..8f,
                                steps = 6
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = { onPreviewVariant(selectedVariant) },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("unified_quality_preview_button")
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Preview")
                        }
                        GradientActionButton(
                            onClick = {
                                onDownloadVariant(
                                    selectedVariant,
                                    segmentSlider.roundToInt(),
                                    extractAudioAfter
                                )
                            },
                            modifier = Modifier
                                .weight(1.3f)
                                .height(48.dp)
                                .testTag("unified_quality_download_button")
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Download")
                        }
                    }
                }
            }
            }
        }
    }
}
