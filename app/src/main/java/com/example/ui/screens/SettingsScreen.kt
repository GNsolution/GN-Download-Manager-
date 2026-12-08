package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PlayCircleOutline
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.prefs.AppLanguage
import com.example.data.prefs.ThemeMode
import com.example.ui.components.TechnicalSurfaceCard
import com.example.ui.theme.gnColors
import com.example.ui.viewmodel.SettingsViewModel
import com.example.util.FormatUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private val DEFAULT_SPEEDS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val prefs = state.preferences
    val context = LocalContext.current

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 840.dp),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.settings_title),
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = "Customize theme, language, live previews, and transfer concurrency",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // 1. Appearance & Theme
                item {
                    TechnicalSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            SectionHeader(
                                icon = Icons.Default.Palette,
                                title = stringResource(R.string.settings_appearance)
                            )

                            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                                val modes = listOf(
                                    Triple(ThemeMode.LIGHT, "Light", Icons.Default.LightMode),
                                    Triple(ThemeMode.DARK, "Dark", Icons.Default.DarkMode),
                                    Triple(ThemeMode.SYSTEM, "System", Icons.Default.BrightnessAuto)
                                )
                                modes.forEachIndexed { idx, (mode, label, icon) ->
                                    SegmentedButton(
                                        selected = prefs.themeMode == mode,
                                        onClick = { viewModel.setThemeMode(mode) },
                                        shape = SegmentedButtonDefaults.itemShape(idx, modes.size),
                                        icon = {
                                            Icon(
                                                imageVector = icon,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        },
                                        modifier = Modifier.testTag("theme_mode_${mode.name.lowercase()}")
                                    ) {
                                        Text(label, maxLines = 1)
                                    }
                                }
                            }

                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                HorizontalDivider(color = MaterialTheme.gnColors.borderSubtle)
                                SwitchSettingRow(
                                    title = "Material You Dynamic Color",
                                    subtitle = "Adapt accent palette from your device wallpaper",
                                    checked = prefs.dynamicColor,
                                    testTag = "pref_dynamic_color_switch",
                                    onCheckedChange = { viewModel.setDynamicColor(it) }
                                )
                            }
                        }
                    }
                }

                // 2. Language & Region
                item {
                    TechnicalSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            SectionHeader(
                                icon = Icons.Default.Language,
                                title = stringResource(R.string.settings_language)
                            )
                            Text(
                                text = "Applies instantly across navigation, labels, and RTL/LTR layout",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                AppLanguage.entries.forEach { lang ->
                                    FilterChip(
                                        selected = prefs.appLanguage == lang,
                                        onClick = {
                                            viewModel.setAppLanguage(lang)
                                            onShowMessage("Language set to ${lang.nativeLabel}")
                                        },
                                        label = { Text(lang.nativeLabel) },
                                        modifier = Modifier.testTag("lang_chip_${lang.name.lowercase()}")
                                    )
                                }
                            }
                        }
                    }
                }

                // 3. Preview & Player Controls
                item {
                    TechnicalSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            SectionHeader(
                                icon = Icons.Default.PlayCircleOutline,
                                title = stringResource(R.string.settings_playback)
                            )
                            SwitchSettingRow(
                                title = "Inline Card Live Preview",
                                subtitle = "Stream muted live preview directly inside Discover cards before opening full player",
                                checked = prefs.inlineLivePreview,
                                testTag = "pref_inline_preview_switch",
                                onCheckedChange = { viewModel.setInlineLivePreview(it) }
                            )
                            HorizontalDivider(color = MaterialTheme.gnColors.borderSubtle)
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Speed,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "Default Player Speed",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    DEFAULT_SPEEDS.forEach { spd ->
                                        FilterChip(
                                            selected = prefs.defaultPlaybackSpeed == spd,
                                            onClick = { viewModel.setDefaultPlaybackSpeed(spd) },
                                            label = { Text("${spd}x") },
                                            modifier = Modifier.testTag("pref_speed_$spd")
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 4. Download Engine & Browser
                item {
                    TechnicalSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            SectionHeader(
                                icon = Icons.Default.Tune,
                                title = stringResource(R.string.settings_engine)
                            )

                            SliderSettingRow(
                                title = "Default Parallel Segments",
                                valueLabel = "${prefs.defaultSegmentCount} threads",
                                value = prefs.defaultSegmentCount.toFloat(),
                                range = 1f..8f,
                                steps = 6,
                                testTag = "pref_segments_slider",
                                onValueChange = { viewModel.setDefaultSegments(it.roundToInt()) }
                            )

                            SliderSettingRow(
                                title = "Max Simultaneous Transfers",
                                valueLabel = "${prefs.maxConcurrentDownloads} tasks",
                                value = prefs.maxConcurrentDownloads.toFloat(),
                                range = 1f..4f,
                                steps = 2,
                                testTag = "pref_concurrent_slider",
                                onValueChange = { viewModel.setMaxConcurrent(it.roundToInt()) }
                            )

                            SliderSettingRow(
                                title = "Auto-Retry on Socket Drop",
                                valueLabel = "${prefs.autoRetryCount} retries",
                                value = prefs.autoRetryCount.toFloat(),
                                range = 0f..5f,
                                steps = 4,
                                testTag = "pref_retry_slider",
                                onValueChange = { viewModel.setAutoRetry(it.roundToInt()) }
                            )

                            HorizontalDivider(color = MaterialTheme.gnColors.borderSubtle)

                            SwitchSettingRow(
                                title = "Wi-Fi Only Transfers",
                                subtitle = "Pause or defer downloads on metered cellular connections",
                                checked = prefs.wifiOnly,
                                testTag = "pref_wifi_switch",
                                onCheckedChange = { viewModel.setWifiOnly(it) }
                            )

                            SwitchSettingRow(
                                title = "Task Recovery on Launch",
                                subtitle = "Mark interrupted active transfers as recoverable in SQLite on restart",
                                checked = prefs.autoRecoverOnLaunch,
                                testTag = "pref_recover_switch",
                                onCheckedChange = { viewModel.setAutoRecoverOnLaunch(it) }
                            )

                            SwitchSettingRow(
                                title = "Desktop Browser User-Agent",
                                subtitle = "Request desktop video players in the WebView sniffer",
                                checked = prefs.desktopUserAgent,
                                testTag = "pref_ua_switch",
                                onCheckedChange = { viewModel.setDesktopUserAgent(it) }
                            )
                        }
                    }
                }

                // 5. Storage & Maintenance
                item {
                    TechnicalSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                SectionHeader(
                                    icon = Icons.Default.Storage,
                                    title = stringResource(R.string.settings_storage)
                                )
                                Text(
                                    text = "${FormatUtils.formatBytes(state.availableStorageBytes)} free",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        viewModel.clearCompletedDownloads()
                                        onShowMessage("Cleared completed transfer entries")
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("clear_completed_button")
                                ) {
                                    Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Completed (${state.completedCount})")
                                }
                                OutlinedButton(
                                    onClick = {
                                        viewModel.clearSniffedLog()
                                        onShowMessage("Cleared sniffed stream cache")
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("clear_sniffed_button")
                                ) {
                                    Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Sniffer (${state.sniffedCount})")
                                }
                            }
                        }
                    }
                }

                // 6. Error Handler & Diagnostics
                item {
                    TechnicalSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                SectionHeader(
                                    icon = Icons.Default.WarningAmber,
                                    title = "Error Handler & Diagnostics"
                                )
                                Text(
                                    text = "${state.errorLogs.size} events",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (state.errorLogs.isEmpty()) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.gnColors.warning
                                    }
                                )
                            }

                            if (state.errorLogs.isEmpty()) {
                                Text(
                                    text = "No errors recorded in this session. Stream transfers and playback are healthy.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
                                state.errorLogs.take(5).forEach { rec ->
                                    Surface(
                                        shape = MaterialTheme.shapes.small,
                                        color = MaterialTheme.gnColors.elevatedSurface,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(10.dp),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Text(
                                                text = "[${fmt.format(Date(rec.timestampMs))}] ${rec.source} • ${rec.title}",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.gnColors.warning,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = rec.detail,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        cm?.setPrimaryClip(
                                            ClipData.newPlainText(
                                                "GN Downloader Diagnostics",
                                                viewModel.formatErrorDiagnostics()
                                            )
                                        )
                                        onShowMessage("Copied error diagnostics log")
                                    },
                                    enabled = state.errorLogs.isNotEmpty(),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("copy_diagnostics_button")
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Copy Log")
                                }
                                OutlinedButton(
                                    onClick = {
                                        viewModel.clearErrorLogs()
                                        onShowMessage("Cleared error diagnostics log")
                                    },
                                    enabled = state.errorLogs.isNotEmpty(),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("clear_diagnostics_button")
                                ) {
                                    Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Clear Log")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(icon: ImageVector, title: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun SliderSettingRow(
    title: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    testTag: String,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = range,
            steps = steps,
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
private fun SwitchSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}
