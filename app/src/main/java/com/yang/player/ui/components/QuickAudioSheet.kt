package com.yang.player.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yang.player.audio.*
import com.yang.player.model.Song
import com.yang.player.ui.theme.LocalOverlaySurface

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickAudioSheet(
    song: Song,
    yin: YinState,
    accent: Color,
    onSetYinBypass: (Boolean) -> Unit,
    onApplyYinPreset: (String) -> Unit,
    onOpenYinApp: () -> Unit,
    onOpenHiFi: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val yinMode = yin.active || yin.ready

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = LocalOverlaySurface.current,
        contentColor = Color.White
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (yinMode) {
                val modeBadge = when {
                    yin.dopActive -> "DoP BIT-PERFECT"
                    yin.dspBypass -> "BYPASS A/B"
                    else -> "libjamesdsp"
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.GraphicEq, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
                        Text(
                            text = "Cadena de audio · Yin Control",
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (yin.dspBypass) Color(0xFFF59E0B).copy(alpha = 0.18f) else accent.copy(alpha = 0.18f))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = modeBadge,
                            color = if (yin.dspBypass) Color(0xFFFBBF24) else accent,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // 3-step Signal Chain Card
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.White.copy(alpha = 0.05f))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ChainRow("Origen", song.audioQualityBadge.ifBlank { "Audio" })
                    ChainRow(
                        "Motor",
                        if (yin.dopActive) {
                            val dsdLabel = if (yin.dsdRate == 5644800) "DSD128" else "DSD64"
                            "DSD Nativo ($dsdLabel)"
                        } else {
                            "libjamesdsp en vivo"
                        }
                    )
                    val outParts = buildList {
                        if (yin.profileName.isNotBlank()) add(yin.profileName)
                        if (yin.deviceName.isNotBlank()) add(yin.deviceName)
                        if (yin.rate > 0) add(formatYinRate(yin.rate))
                        if (yin.encoding != 0) add(pcmName(yin.encoding))
                        if (yin.direct) add("Directo")
                    }
                    ChainRow(
                        "Salida",
                        outParts.joinToString(" · ").ifBlank { yin.message.ifBlank { "Esperando flujo de audio" } }
                    )
                }

                YinBypassSegmentedControl(
                    bypass = yin.dspBypass,
                    dopActive = yin.dopActive,
                    accent = accent,
                    onSelect = onSetYinBypass
                )

                if (!yin.dopActive && yin.effectsSummary.isNotBlank()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.White.copy(alpha = 0.04f))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text("Efectos activos", color = Color.White.copy(alpha = 0.45f), fontSize = 11.sp)
                        Text(yin.effectsSummary, color = Color.White.copy(alpha = 0.88f), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }

                if (yin.presets.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Presets de Yin", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            if (yin.activePresetName.isNotBlank() && !yin.dspBypass && !yin.dopActive) {
                                Text(yin.activePresetName, color = accent, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                        YinPresetsRow(
                            presets = yin.presets,
                            activePresetId = yin.activePresetId,
                            dspBypass = yin.dspBypass,
                            enabled = !yin.dopActive,
                            accent = accent,
                            onSelect = onApplyYinPreset
                        )
                    }
                }

                Button(
                    onClick = {
                        onDismiss()
                        onOpenYinApp()
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color(0xFF111318))
                ) {
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Abrir estudio completo en Yin", fontWeight = FontWeight.SemiBold)
                }
            } else {
                val engine = remember { AudioEngineStore.get(context) }
                val signal by engine.telemetry.collectAsState()
                val activeRoute by engine.route.collectAsState()
                val profiles by engine.profiles.collectAsState()
                val profile = profiles.getValue(activeRoute)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Rounded.Tune, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
                    Text(
                        text = "Cadena de audio · Yang",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.White.copy(alpha = 0.05f))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ChainRow("Origen", song.audioQualityBadge.ifBlank { "Audio" })
                    ChainRow("Motor", "DSP Yang (${activeRoute.label})")
                    val outText = if (signal.rate > 0) {
                        listOfNotNull(
                            signal.device.takeIf { it.isNotBlank() },
                            signal.backend.takeIf { it.isNotBlank() },
                            formatYinRate(signal.rate).takeIf { it.isNotBlank() },
                            pcmName(signal.encoding)
                        ).joinToString(" · ")
                    } else {
                        "${activeRoute.label} · Mezclador del sistema"
                    }
                    ChainRow("Salida", outText)
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = 0.045f))
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Ecualizador rápido", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Switch(
                        checked = profile.eq,
                        onCheckedChange = { engine.save(profile.copy(eq = it)) },
                        colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = Color(0xFF121317))
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    standaloneEqPresets.forEach { preset ->
                        val selected = profile.eq && profile.bands.zip(preset.gains).all { (b, g) -> kotlin.math.abs(b.gain - g) < 0.05f }
                        FilterChip(
                            selected = selected,
                            onClick = {
                                engine.save(
                                    profile.copy(
                                        eq = preset.label != "Plano" || profile.eq,
                                        bands = defaultBands.mapIndexed { i, band -> band.copy(gain = preset.gains[i]) }
                                    )
                                )
                            },
                            label = { Text(preset.label, fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = accent.copy(alpha = 0.22f),
                                selectedLabelColor = accent,
                                labelColor = Color.White.copy(alpha = 0.72f)
                            )
                        )
                    }
                }

                Button(
                    onClick = {
                        onDismiss()
                        onOpenHiFi()
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color(0xFF111318))
                ) {
                    Text("Abrir ajustes Hi-Fi", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun ChainRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            color = Color.White.copy(alpha = 0.48f),
            fontSize = 12.5.sp,
            modifier = Modifier.width(66.dp)
        )
        Text(
            text = value,
            color = Color.White.copy(alpha = 0.90f),
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
internal fun YinBypassSegmentedControl(
    bypass: Boolean,
    dopActive: Boolean,
    accent: Color,
    onSelect: (Boolean) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color.White.copy(alpha = 0.05f))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            val options = listOf(false to "DSP Activo", true to "Bypass A/B")
            options.forEach { (isBypassOption, label) ->
                val active = !dopActive && (bypass == isBypassOption)
                val pillColor = when {
                    !active -> Color.Transparent
                    isBypassOption -> Color(0xFFF59E0B).copy(alpha = 0.24f)
                    else -> accent.copy(alpha = 0.24f)
                }
                val textColor = when {
                    dopActive -> Color.White.copy(alpha = 0.35f)
                    active && isBypassOption -> Color(0xFFFBBF24)
                    active -> accent
                    else -> Color.White.copy(alpha = 0.62f)
                }
                val borderColor = when {
                    !active -> Color.Transparent
                    isBypassOption -> Color(0xFFF59E0B).copy(alpha = 0.60f)
                    else -> accent.copy(alpha = 0.60f)
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(pillColor)
                        .border(1.dp, borderColor, RoundedCornerShape(10.dp))
                        .clickable(enabled = !dopActive) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelect(isBypassOption)
                        }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(label, color = textColor, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        if (dopActive) {
            Text(
                text = "En modo DoP nativo el DSP se omite para preservar el bitstream DSD.",
                color = Color.White.copy(alpha = 0.48f),
                fontSize = 11.5.sp
            )
        }
    }
}

@Composable
internal fun YinPresetsRow(
    presets: List<YinPresetOption>,
    activePresetId: String,
    dspBypass: Boolean,
    enabled: Boolean,
    accent: Color,
    onSelect: (String) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        presets.forEach { preset ->
            val selected = enabled && !dspBypass && preset.id == activePresetId
            FilterChip(
                selected = selected,
                enabled = enabled,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSelect(preset.id)
                },
                label = { Text(preset.name, fontSize = 12.sp) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = accent.copy(alpha = 0.22f),
                    selectedLabelColor = accent,
                    labelColor = Color.White.copy(alpha = 0.72f),
                    disabledLabelColor = Color.White.copy(alpha = 0.30f),
                    disabledContainerColor = Color.White.copy(alpha = 0.03f)
                )
            )
        }
    }
}
