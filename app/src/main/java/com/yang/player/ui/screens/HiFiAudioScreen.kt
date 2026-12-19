package com.yang.player.ui.screens

import android.os.SystemClock
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.yang.player.audio.*
import com.yang.player.crossmix.CrossmixLength
import com.yang.player.crossmix.CrossmixStyle
import com.yang.player.crossmix.CrossmixTempoMatch
import com.yang.player.crossmix.TransportEffect
import com.yang.player.model.PlayerState
import com.yang.player.ui.components.YinBypassSegmentedControl
import com.yang.player.ui.components.YinPresetsRow
import com.yang.player.ui.theme.LocalArtworkAccent
import com.yang.player.ui.theme.LocalOverlaySurface
import java.util.Locale
import kotlin.math.*

@Composable
fun HiFiAudioScreen(playerState: PlayerState, bottomContentPadding: Dp) {
    val context = LocalContext.current
    val engine = remember { AudioEngineStore.get(context) }
    val yinConnector = remember { YinConnector.get(context) }
    val yin by yinConnector.state.collectAsState()
    val profiles by engine.profiles.collectAsState()
    val activeRoute by engine.route.collectAsState()
    val signal by engine.telemetry.collectAsState()
    val accent = LocalArtworkAccent.current

    var selectedRoute by remember(activeRoute) { mutableStateOf(activeRoute) }
    var draft by remember(selectedRoute, profiles) { mutableStateOf(profiles.getValue(selectedRoute)) }
    var bandIndex by remember { mutableIntStateOf(4) }
    var advancedEq by remember { mutableStateOf(false) }
    var section by rememberSaveable { mutableIntStateOf(0) }
    var yinSection by rememberSaveable { mutableIntStateOf(0) }

    val btWatcher = remember(context) { BluetoothCodecWatcher(context) }
    DisposableEffect(btWatcher) {
        btWatcher.start()
        onDispose { btWatcher.stop() }
    }
    val btState by btWatcher.state.collectAsState()
    val routeVersion by btWatcher.routeVersion.collectAsState()
    val usbDac = remember(context, routeVersion) { UsbDacReader.read(context) }
    val activeOutputSummary = remember(context, routeVersion) { UsbDacReader.activeOutputSummary(context) }

    fun save(value: EngineProfile = draft) {
        draft = value.valid()
        engine.save(draft)
    }

    // Keep spectrum observer alive for the whole Hi-Fi screen while playing
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(playerState.isPlaying, lifecycle) {
        if (playerState.isPlaying) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                MusicSpectrum.observe()
            }
        }
    }

    // External Yin Engine Mode — Organized 3-Tab Live Control Center
    if (yin.active || yin.ready) {
        val crossfadeBlocked = if (yin.dopActive) {
            "En pausa automática mientras reproduces DSD por DoP."
        } else null
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(top = 24.dp, bottom = bottomContentPadding + 84.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("Hi-Fi", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            com.yang.player.ui.components.YinConnectionVisual(yin.ready, playerState.isPlaying, accent)
            StudioAudioMonitor(playerState.isPlaying, accent)

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Yin & Señal", "Mezcla & FX", "Salida").forEachIndexed { index, title ->
                    FilterChip(
                        selected = yinSection == index,
                        onClick = { yinSection = index },
                        modifier = Modifier.weight(1f),
                        label = { Text(title, fontSize = 11.5.sp, maxLines = 1) },
                        colors = soundChipColors()
                    )
                }
            }

            Crossfade(targetState = yinSection, animationSpec = tween(180), label = "yinHifiSection") { activeTab ->
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    when (activeTab) {
                        0 -> {
                            // Live Signal
                            SoundCard {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text("Señal en vivo", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                    val liveTag = when {
                                        yin.dopActive -> "DoP"
                                        yin.dspBypass -> "BYPASS"
                                        yin.active -> "ACTIVO"
                                        else -> "LISTO"
                                    }
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(if (yin.dspBypass) Color(0xFFF59E0B).copy(alpha = 0.20f) else accent.copy(alpha = 0.18f))
                                            .padding(horizontal = 7.dp, vertical = 3.dp)
                                    ) {
                                        Text(
                                            text = liveTag,
                                            color = if (yin.dspBypass) Color(0xFFFBBF24) else accent,
                                            fontSize = 9.5.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                                Text(playerState.currentSong?.title ?: "Elige una canción", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                                playerState.currentSong?.let {
                                    if (it.audioQualityBadge.isNotBlank()) {
                                        Text("Origen: ${it.audioQualityBadge}", color = Color.White.copy(alpha = .58f), fontSize = 12.5.sp)
                                    }
                                }
                                val routeText = listOf(yin.profileName, yin.deviceName).filter { it.isNotBlank() }.joinToString(" · ")
                                if (routeText.isNotBlank()) SignalMetaRow("Ruta", routeText)
                                val outText = when {
                                    yin.dopActive -> "${if (yin.dsdRate == 5644800) "DSD128" else "DSD64"} · DoP (${formatYinRate(yin.rate)} · ${pcmName(yin.encoding)})"
                                    yin.rate > 0 -> "${formatYinRate(yin.rate)} · ${pcmName(yin.encoding)}"
                                    else -> yin.message.ifBlank { "Esperando flujo de audio" }
                                }
                                SignalMetaRow("Salida", outText)
                                SignalMetaRow(
                                    "Modo",
                                    when {
                                        yin.dopActive -> "DoP Bit-Perfect"
                                        yin.direct -> "Directo HAL / ALSA"
                                        else -> "AudioTrack · Sistema"
                                    }
                                )
                                SignalMetaRow("Motor", yin.engine.ifBlank { "libjamesdsp" })
                                if (!yin.ready) {
                                    Text(yin.message.ifBlank { "El audio espera a que Yin esté listo." }, color = accent, fontSize = 12.sp)
                                }
                            }

                            // Live DSP & Presets Control
                            SoundCard {
                                Text("Control en vivo de Yin", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                                YinBypassSegmentedControl(
                                    bypass = yin.dspBypass,
                                    dopActive = yin.dopActive,
                                    accent = accent,
                                    onSelect = yinConnector::setDspBypass
                                )
                                if (!yin.dopActive && yin.effectsSummary.isNotBlank()) {
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text("Efectos activos", color = Color.White.copy(alpha = .45f), fontSize = 11.sp)
                                        Text(yin.effectsSummary, color = Color.White.copy(alpha = .88f), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                    }
                                }
                                if (yin.presets.isNotEmpty()) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Text("Presets de Yin", color = Color.White.copy(alpha = .75f), fontSize = 13.sp, modifier = Modifier.weight(1f))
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
                                        onSelect = yinConnector::applyPreset
                                    )
                                }
                            }

                            // Full Yin Studio Launch
                            SoundCard {
                                Text("Estudio Yin Control", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "Abre Yin para editar el EQ de 15 bandas, AutoEq, ViPER DDC, Tube, Convolver IR y verificación ALSA/HAL.",
                                    color = Color.White.copy(alpha = .6f),
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp
                                )
                                Button(
                                    onClick = { yinConnector.openYinControl(context) },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color(0xFF111318))
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Abrir estudio completo en Yin", fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                        1 -> {
                            CrossfadeCard(accent = accent, blockedReason = crossfadeBlocked)
                            TransportEffectsCard(accent = accent, blockedReason = crossfadeBlocked)
                            NextRoomCard(accent = accent, blockedReason = if (yin.dopActive) "No disponible durante DSD por DoP." else null)
                            HapticsCard(accent = accent)
                        }
                        else -> {
                            HardwareOutputCard(
                                accent = accent,
                                activeOutputSummary = activeOutputSummary,
                                btState = btState,
                                usbDac = usbDac,
                                onRefresh = { btWatcher.refresh() }
                            )
                        }
                    }
                }
            }
        }
        return
    }

    // Native Yang Hi-Fi Studio Rack
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(top = 24.dp, bottom = bottomContentPadding + 84.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Hi-Fi", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)

        // DAC Route Selector Rack Bar
        RouteSelectorBar(
            routes = AudioRoute.entries,
            activeRoute = activeRoute,
            selectedRoute = selectedRoute,
            onSelect = { selectedRoute = it },
            accent = accent
        )

        // Selected Route Hardware Status Pill
        val isSelectedActive = selectedRoute == activeRoute
        val activeProfile = profiles.getValue(selectedRoute)
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = Color.White.copy(alpha = 0.035f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.weight(1f)) {
                    val displayBackend = if (isSelectedActive && signal.rate > 0) signal.backend
                        else if (activeProfile.backend == OutputBackend.AAUDIO) "AAudio (Baja latencia)"
                        else "Automático (AudioTrack)"
                    Text(
                        text = if (isSelectedActive && signal.rate > 0)
                            "Hardware: $displayBackend · ${hz(signal.rate.toFloat())} · ${pcmName(signal.encoding)}"
                        else
                            "$displayBackend · ${hz(activeProfile.rate.toFloat())} · ${pcmName(activeProfile.encoding)}",
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = if (isSelectedActive) "Salida activa actualmente" else "Perfil para cuando conectes ${selectedRoute.label}",
                        color = if (isSelectedActive) accent else Color.White.copy(alpha = 0.45f),
                        fontSize = 11.sp
                    )
                }
                if (isSelectedActive) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(accent.copy(alpha = 0.18f))
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                    ) {
                        Text("EN VIVO", color = accent, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Unified Studio Master Monitor (FFT RTA Spectrum + Dynamic Range + Dual Peak/RMS)
        StudioAudioMonitor(playerState.isPlaying, accent)

        // 4 Clean Studio Tabs (Native Yang mode)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("EQ", "Dinámica", "Mezcla", "Salida").forEachIndexed { index, title ->
                FilterChip(
                    selected = section == index,
                    onClick = { section = index },
                    modifier = Modifier.weight(1f),
                    label = { Text(title, fontSize = 11.5.sp, maxLines = 1) },
                    colors = soundChipColors()
                )
            }
        }

        // Tab Content
        Crossfade(targetState = section, animationSpec = tween(180), label = "hifiSection") { activeSection ->
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                when (activeSection) {
                    0 -> {
                        // TAB 0: Ecualizador
                        SoundCard {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("Ecualizador", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                Switch(
                                    checked = draft.eq,
                                    onCheckedChange = { save(draft.copy(eq = it)) },
                                    colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = Color(0xFF121317))
                                )
                            }

                            // Presets Row
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                standaloneEqPresets.forEach { preset ->
                                    OutlinedButton(
                                        onClick = {
                                            save(draft.copy(eq = true, bands = defaultBands.mapIndexed { i, band -> band.copy(gain = preset.gains[i]) }))
                                        },
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = accent),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)
                                    ) {
                                        Text(preset.label, fontSize = 11.5.sp)
                                    }
                                }
                            }

                            // 10 Precision Horizontal Faders
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                draft.bands.forEachIndexed { index, band ->
                                    HorizontalEqRow(
                                        band = band,
                                        enabled = draft.eq,
                                        accent = accent,
                                        onValue = { gain ->
                                            draft = draft.copy(bands = draft.bands.toMutableList().also { it[index] = band.copy(gain = gain) })
                                            engine.preview(draft)
                                        },
                                        onFinished = { save() }
                                    )
                                }
                            }

                            // Quick Reset to 0 dB
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = {
                                    save(draft.copy(bands = defaultBands.map { it.copy(gain = 0f) }))
                                }) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = null, tint = accent, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text("Poner a 0 dB", color = accent, fontSize = 12.sp)
                                }
                                TextButton(onClick = { advancedEq = !advancedEq }) {
                                    Text("Curva y Q", color = accent, fontSize = 12.sp)
                                    Icon(if (advancedEq) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = accent)
                                }
                            }

                            // Advanced Mode: Biquad Curve & Fine Q Tuning
                            if (advancedEq) {
                                EqResponse(if (selectedRoute == activeRoute && signal.rate > 0) draft.copy(rate = signal.rate) else draft, accent)
                                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    draft.bands.forEachIndexed { index, band ->
                                        FilterChip(
                                            selected = index == bandIndex,
                                            onClick = { bandIndex = index },
                                            label = { Text(hz(band.hz), fontSize = 11.sp) },
                                            colors = soundChipColors()
                                        )
                                    }
                                }
                                val band = draft.bands[bandIndex]
                                fun updateBand(value: EqBand) {
                                    draft = draft.copy(bands = draft.bands.toMutableList().also { it[bandIndex] = value })
                                }
                                SoundSlider("Ganancia", "${decimal(band.gain)} dB", band.gain, -12f..12f, 95, draft.eq, { updateBand(band.copy(gain = it)) }) { save() }
                                SoundSlider("Frecuencia", hz(band.hz), (ln(band.hz / 20f) / ln(1000f)).coerceIn(0f, 1f), 0f..1f, 0, draft.eq,
                                    { updateBand(band.copy(hz = 20f * 1000f.pow(it))) }) { save() }
                                SoundSlider("Ancho de banda · Q", decimal(band.q), band.q, 0.3f..6f, 56, draft.eq, { updateBand(band.copy(q = it)) }) { save() }
                                Text("Q bajo: ajuste amplio. Q alto: corte preciso.", color = Color.White.copy(alpha = 0.4f), fontSize = 11.sp)
                            }
                        }
                    }
                    1 -> {
                        // TAB 1: Procesamiento (DSP & Dinámica)
                        SoundCard {
                            Text("Ganancia y protección", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                            SoundSlider("Preamplificador", "${decimal(draft.preamp)} dB", draft.preamp, -24f..12f, 71, true, {
                                draft = draft.copy(preamp = it)
                                engine.preview(draft)
                            }) { save() }
                            SoundSwitch("Margen automático de EQ (Headroom)", draft.headroom) { save(draft.copy(headroom = it)) }
                            Text("Resta automáticamente el realce del EQ para evitar saturación digital.", color = Color.White.copy(alpha = 0.4f), fontSize = 11.5.sp)
                            SoundSwitch("Limitador de picos", draft.limiter) { save(draft.copy(limiter = it)) }
                            Text("Curva suave (soft-clipping) que redondea transitorios sin distorsión áspera.", color = Color.White.copy(alpha = 0.4f), fontSize = 11.5.sp)
                        }

                        SoundCard {
                            Text("Campo estéreo y volumen", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                            SoundSlider(
                                label = "Balance estéreo",
                                value = balanceLabel(draft.balance),
                                amount = draft.balance,
                                range = -1f..1f,
                                steps = 40,
                                enabled = true,
                                onValue = {
                                    val snapped = if (abs(it) < 0.05f) 0f else it
                                    draft = draft.copy(balance = snapped)
                                    engine.preview(draft)
                                },
                                onFinished = { save() }
                            )
                            if (draft.balance != 0f) {
                                TextButton(
                                    onClick = { draft = draft.copy(balance = 0f); save() },
                                    modifier = Modifier.align(Alignment.End)
                                ) {
                                    Text("Centrar balance", color = accent, fontSize = 12.sp)
                                }
                            }

                            SoundSwitch("Crossfeed (Acústica de altavoces)", draft.crossfeed) { save(draft.copy(crossfeed = it)) }
                            Text("Mezcla acústica de 700 Hz para auriculares. Disminuye la fatiga estéreo extrema.", color = Color.White.copy(alpha = 0.4f), fontSize = 11.5.sp)

                            SoundSwitch("Normalización de volumen (RMS)", draft.loudnessNorm) { save(draft.copy(loudnessNorm = it)) }
                            Text("Nivela dinámicamente canciones con volúmenes de grabación desiguales.", color = Color.White.copy(alpha = 0.4f), fontSize = 11.5.sp)
                        }

                    }
                    2 -> {
                        // TAB 2: Mezcla & FX
                        CrossfadeCard(accent = accent, blockedReason = null)
                        TransportEffectsCard(accent = accent, blockedReason = null)
                        NextRoomCard(accent = accent, blockedReason = null)
                        HapticsCard(accent = accent)
                    }
                    3 -> {
                        // TAB 3: Salida
                        HardwareOutputCard(
                            accent = accent,
                            activeOutputSummary = activeOutputSummary,
                            btState = btState,
                            usbDac = usbDac,
                            onRefresh = { btWatcher.refresh() }
                        )
                        val standaloneBackends = listOf(
                            OutputBackend.AUDIO_TRACK to "Automático (AudioTrack)",
                            OutputBackend.AAUDIO to "AAudio (Baja latencia)"
                        )
                        val selectedBackendLabel = standaloneBackends.firstOrNull { it.first == draft.backend }?.second
                            ?: "Automático (AudioTrack)"
                        SoundCard {
                            Text("Motor de salida · ${selectedRoute.label}", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                            SoundChoice("Motor de audio", selectedBackendLabel, standaloneBackends.map { it.second }) { selected ->
                                save(draft.copy(backend = standaloneBackends[selected].first))
                            }
                            val rates = listOf(44100, 48000, 88200, 96000, 176400, 192000).filter { it <= selectedRoute.ceiling }
                            SoundChoice("Frecuencia", hz(draft.rate.toFloat()), rates.map { hz(it.toFloat()) }) {
                                save(draft.copy(rate = rates[it]))
                            }
                            val encodings = when (selectedRoute) {
                                AudioRoute.SPEAKER -> listOf(2)
                                AudioRoute.BLUETOOTH -> listOf(2, 21)
                                else -> listOf(2, 21, 22, 4)
                            }
                            SoundChoice("Formato PCM", pcmName(draft.encoding), encodings.map(::pcmName)) {
                                save(draft.copy(encoding = encodings[it]))
                            }
                            val buffers = listOf(40, 80, 100, 200, 400, 800)
                            SoundChoice("Búfer", "${draft.bufferMs} ms", buffers.map { "$it ms" }) {
                                save(draft.copy(bufferMs = buffers[it]))
                            }
                            Text("Un búfer menor reduce la latencia; un búfer mayor resiste mejor las interrupciones.", color = Color.White.copy(alpha = 0.4f), fontSize = 11.5.sp)
                            Text(
                                "Sin Yin Control, Android enruta el audio por el mezclador del sistema. Activa Yin Control para acceso directo ALSA/Quad DAC y DoP.",
                                color = accent.copy(alpha = 0.80f),
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp
                            )
                        }

                        // Live Telemetry
                        SoundCard {
                            Text("Telemetría de señal en vivo", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                            if (signal.rate > 0) {
                                Text(signal.backend, color = accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                Text("${signal.device} · ${hz(signal.rate.toFloat())} · ${pcmName(signal.encoding)}", color = Color.White.copy(alpha = 0.75f), fontSize = 13.sp)
                                Text("Solicitado: ${hz(signal.requestedRate.toFloat())} · ${pcmName(signal.requestedEncoding)}", color = Color.White.copy(alpha = 0.45f), fontSize = 12.sp)
                                Text("Búfer: ${signal.bufferFrames} muestras (${signal.bufferFrames * 1000 / signal.rate} ms)" +
                                        if (signal.underruns >= 0) " · ${signal.underruns} cortes" else "", color = Color.White.copy(alpha = 0.5f), fontSize = 12.sp)
                                Text("PCM decodificado: ${hz(signal.inputRate.toFloat())} · ${pcmName(signal.inputEncoding)}", color = Color.White.copy(alpha = 0.5f), fontSize = 12.sp)
                                if (signal.decoder.isNotBlank()) Text("Decodificador: ${signal.decoder}", color = Color.White.copy(alpha = 0.4f), fontSize = 11.sp)
                                if (signal.bitrate > 0) Text("Bitrate de origen: ${signal.bitrate / 1000} kbps", color = Color.White.copy(alpha = 0.4f), fontSize = 11.sp)
                                if (signal.note.isNotBlank()) Text(signal.note, color = accent.copy(alpha = 0.8f), fontSize = 11.5.sp)
                            } else {
                                Text("Inicia la reproducción para inspeccionar la señal del hardware.", color = Color.White.copy(alpha = 0.45f), fontSize = 13.sp)
                            }
                        }

                        // Reset Profile
                        TextButton(
                            onClick = { save(EngineProfile(selectedRoute)) },
                            modifier = Modifier.align(Alignment.CenterHorizontally)
                        ) {
                            Text("Restablecer este perfil a valores predeterminados", color = accent, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TransportEffectsCard(accent: Color, blockedReason: String?) {
    val context = LocalContext.current
    val store = remember { CrossfadeStore.get(context) }
    val config by store.config.collectAsState()

    SoundCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Efectos de transporte", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "${config.transportEffect.label} · ${config.transportEffect.description}",
                    color = Color.White.copy(alpha = 0.55f),
                    fontSize = 12.sp
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TransportEffect.entries.forEach { effect ->
                FilterChip(
                    selected = config.transportEffect == effect,
                    onClick = { store.save(config.copy(transportEffect = effect)) },
                    label = { Text(effect.label, fontSize = 12.sp, maxLines = 1) },
                    colors = soundChipColors()
                )
            }
        }
        if (config.transportEffect != TransportEffect.OFF) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Duración del efecto", color = Color.White.copy(alpha = 0.78f), fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Text("${config.transportDurationMs} ms", color = accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                Slider(
                    value = config.transportDurationMs.toFloat(),
                    onValueChange = { store.save(config.copy(transportDurationMs = it.roundToInt())) },
                    valueRange = CrossfadeConfig.MIN_TRANSPORT_MS.toFloat()..CrossfadeConfig.MAX_TRANSPORT_MS.toFloat(),
                    colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent)
                )
            }
        }
        if (blockedReason != null) {
            Text(blockedReason, color = Color(0xFFFBBF24), fontSize = 11.5.sp, lineHeight = 16.sp)
        }
    }
}

@Composable
private fun HapticsCard(accent: Color) {
    val context = LocalContext.current
    val store = remember { HapticStore.get(context) }
    val config by store.config.collectAsState()

    SoundCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Audio háptico", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    text = if (config.enabled) "${config.focus.label} · Sensibilidad ${config.sensitivity.label}"
                    else "Vibración sutil sincronizada con graves y pulso",
                    color = Color.White.copy(alpha = 0.55f),
                    fontSize = 12.sp
                )
            }
            Switch(
                checked = config.enabled,
                onCheckedChange = { store.save(config.copy(enabled = it)) },
                colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = Color(0xFF121317))
            )
        }
        if (config.enabled) {
            Text("Enfoque de frecuencia", color = Color.White.copy(alpha = 0.65f), fontSize = 12.sp)
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HapticFocus.entries.forEach { focus ->
                    FilterChip(
                        selected = config.focus == focus,
                        onClick = { store.save(config.copy(focus = focus)) },
                        label = { Text(focus.label, fontSize = 12.sp, maxLines = 1) },
                        colors = soundChipColors()
                    )
                }
            }
            Text("Sensibilidad", color = Color.White.copy(alpha = 0.65f), fontSize = 12.sp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HapticSensitivity.entries.forEach { sens ->
                    FilterChip(
                        selected = config.sensitivity == sens,
                        onClick = { store.save(config.copy(sensitivity = sens)) },
                        modifier = Modifier.weight(1f),
                        label = { Text(sens.label, fontSize = 12.sp, maxLines = 1) },
                        colors = soundChipColors()
                    )
                }
            }
        }
    }
}

@Composable
private fun HardwareOutputCard(
    accent: Color,
    activeOutputSummary: String,
    btState: BluetoothCodecWatcher.State,
    usbDac: UsbDacDetails?,
    onRefresh: () -> Unit
) {
    SoundCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Inspector de salida", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text("Hardware conectado y mezclador Android", color = Color.White.copy(alpha = 0.55f), fontSize = 12.sp)
            }
            IconButton(onClick = onRefresh) {
                Icon(Icons.Rounded.Refresh, "Actualizar hardware", tint = accent)
            }
        }
        SignalMetaRow("Salida actual", activeOutputSummary)
        UsbDacReader.mixerRate()?.let { rate ->
            SignalMetaRow("Mezclador nativo", hz(rate.toFloat()))
        }

        when (btState) {
            is BluetoothCodecWatcher.State.Known -> {
                val c = btState.codec
                SignalMetaRow("Bluetooth", btState.device)
                val codecDetail = buildList {
                    add(c.name)
                    c.sampleRate?.let { add(hz(it.toFloat())) }
                    c.bits?.let { add("${it}-bit") }
                    c.ldac?.let { add(it.label) }
                }.joinToString(" · ")
                SignalMetaRow("Códec A2DP", codecDetail)
                if (c.alternatives.isNotEmpty()) {
                    SignalMetaRow("Disponibles", c.alternatives.joinToString(", "))
                }
                c.better?.let { better ->
                    Text(
                        "Tu dispositivo también soporta $better para mayor calidad.",
                        color = accent,
                        fontSize = 11.5.sp
                    )
                }
            }
            is BluetoothCodecWatcher.State.LeAudio -> {
                SignalMetaRow("Bluetooth LE", btState.device)
            }
            is BluetoothCodecWatcher.State.NeedsPermission -> {
                SignalMetaRow("Bluetooth", "${btState.device} (requiere permiso de dispositivos cercanos)")
            }
            is BluetoothCodecWatcher.State.Unknown -> {
                SignalMetaRow("Bluetooth", "${btState.device} (códec no expuesto por el sistema)")
            }
            BluetoothCodecWatcher.State.None -> Unit
        }

        if (usbDac != null) {
            HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
            SignalMetaRow("USB DAC", listOfNotNull(usbDac.maker, usbDac.name).joinToString(" · "))
            val specs = buildList {
                usbDac.uacVersion?.let { add("UAC $it") }
                usbDac.asyncClock?.let { add(if (it) "Reloj asíncrono" else "Síncrono") }
                usbDac.maxPowerMa?.let { add("${it} mA") }
            }.joinToString(" · ")
            if (specs.isNotBlank()) SignalMetaRow("Descriptor USB", specs)
            if (usbDac.rates.isNotEmpty()) {
                SignalMetaRow("Frecuencias", usbDac.rates.joinToString(" / ") { hz(it.toFloat()) })
            }
            if (usbDac.bitDepths.isNotEmpty()) {
                SignalMetaRow("Profundidad", usbDac.bitDepths.joinToString(" / ") { "${it}-bit" })
            }
            usbDac.bitPerfect?.takeIf { it.isNotEmpty() }?.let { formats ->
                val summary = formats.take(4).joinToString(", ") { "${hz(it.sampleRate.toFloat())}/${it.bits}b" }
                SignalMetaRow("Bit-Perfect A14+", summary)
            }
        }
    }
}

@Composable
private fun CrossfadeCard(accent: Color, blockedReason: String?) {
    val context = LocalContext.current
    val store = remember { CrossfadeStore.get(context) }
    val config by store.config.collectAsState()
    val liveStatus by store.status.collectAsState()
    val activeStyleLabel = config.selectedStyle?.label ?: "Automático"

    SoundCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Crossmix · Motor DJ", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    text = if (config.enabled) {
                        if (config.smartMix) "$activeStyleLabel · ${config.length.label} · BPM ${config.tempoMatch.label}"
                        else "$activeStyleLabel · ${config.durationSec} s"
                    } else "27 estilos DJ de Mochy, BPM y cruce sin cortes",
                    color = Color.White.copy(alpha = 0.55f),
                    fontSize = 12.sp
                )
            }
            Switch(
                checked = config.enabled,
                onCheckedChange = { store.save(config.copy(enabled = it)) },
                colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = Color(0xFF121317))
            )
        }

        if (config.enabled) {
            if (liveStatus.isNotBlank()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(accent.copy(alpha = 0.12f))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Rounded.GraphicEq, null, tint = accent, modifier = Modifier.size(16.dp))
                    Text(liveStatus, color = Color.White.copy(alpha = 0.9f), fontSize = 12.sp, maxLines = 2)
                }
            }

            // Quick style chips
            val quickStyles: List<Pair<String, CrossmixStyle?>> = listOf(
                "Automático" to null,
                "Silk blend" to CrossmixStyle.SilkBlend,
                "Bass swap" to CrossmixStyle.BassSwap,
                "Filter sweep" to CrossmixStyle.FilterSweep,
                "Dampen" to CrossmixStyle.Dampen,
                "Echo out" to CrossmixStyle.EchoOut,
                "Reverb wash" to CrossmixStyle.ReverbWash,
                "Tape stop" to CrossmixStyle.TapeStop,
                "Backspin" to CrossmixStyle.Backspin
            )
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                quickStyles.forEach { (label, style) ->
                    FilterChip(
                        selected = config.selectedStyle == style,
                        onClick = { store.save(config.copy(styleName = style?.name)) },
                        label = { Text(label, fontSize = 12.sp, maxLines = 1) },
                        colors = soundChipColors()
                    )
                }
            }

            // Full 27-style selector
            val allStyleEntries = remember { listOf<CrossmixStyle?>(null) + CrossmixStyle.entries }
            val allStyleLabels = remember { allStyleEntries.map { it?.label ?: "Automático" } }
            val selectedStyleIndex = allStyleEntries.indexOf(config.selectedStyle).coerceAtLeast(0)
            SoundChoice(
                label = "Todos los estilos (27)",
                value = allStyleLabels[selectedStyleIndex],
                values = allStyleLabels
            ) { index ->
                store.save(config.copy(styleName = allStyleEntries[index]?.name))
            }

            SoundSwitch("Análisis DJ automático (BPM y compases)", config.smartMix) {
                store.save(config.copy(smartMix = it))
            }

            if (config.smartMix) {
                Text("Duración de mezcla", color = Color.White.copy(alpha = 0.72f), fontSize = 12.5.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CrossmixLength.entries.forEach { len ->
                        FilterChip(
                            selected = config.length == len,
                            onClick = { store.save(config.copy(length = len)) },
                            modifier = Modifier.weight(1f),
                            label = { Text(len.label, fontSize = 12.sp, maxLines = 1) },
                            colors = soundChipColors()
                        )
                    }
                }

                Text("Emparejar tempo (BPM)", color = Color.White.copy(alpha = 0.72f), fontSize = 12.5.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CrossmixTempoMatch.entries.forEach { mode ->
                        FilterChip(
                            selected = config.tempoMatch == mode,
                            onClick = { store.save(config.copy(tempoMatch = mode)) },
                            modifier = Modifier.weight(1f),
                            label = { Text(mode.label, fontSize = 12.sp, maxLines = 1) },
                            colors = soundChipColors()
                        )
                    }
                }

                if (config.selectedStyle == null) {
                    SoundSwitch("Efectos creativos (Backspin, Tape Stop)", config.stunts) {
                        store.save(config.copy(stunts = it))
                    }
                }

                SoundSwitch("Respetar álbumes continuos", config.respectContinuousAlbums) {
                    store.save(config.copy(respectContinuousAlbums = it))
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (config.smartMix) "Duración manual / sin BPM" else "Duración del cruce",
                        color = Color.White.copy(alpha = 0.78f),
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Text("${config.durationSec} s", color = accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                Slider(
                    value = config.durationSec.toFloat(),
                    onValueChange = { store.save(config.copy(durationSec = it.roundToInt())) },
                    valueRange = CrossfadeConfig.MIN_DURATION_SEC.toFloat()..CrossfadeConfig.MAX_DURATION_SEC.toFloat(),
                    steps = CrossfadeConfig.MAX_DURATION_SEC - CrossfadeConfig.MIN_DURATION_SEC - 1,
                    colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent)
                )
            }

            SoundSwitch("Mezclar al saltar canción", config.manualSkipFade) {
                store.save(config.copy(manualSkipFade = it))
            }

            OutlinedButton(
                onClick = { store.requestTestMix() },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, accent.copy(alpha = 0.55f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = accent)
            ) {
                Text("Probar mezcla ahora", fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
            }

            if (blockedReason != null) {
                Text(
                    text = blockedReason,
                    color = Color(0xFFFBBF24),
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp
                )
            }
        }
    }
}

@Composable
private fun NextRoomCard(accent: Color, blockedReason: String?) {
    val context = LocalContext.current
    val store = remember { NextRoomStore.get(context) }
    val config by store.config.collectAsState()
    val pct = (config.intensity * 100f).roundToInt()

    SoundCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Efecto otro cuarto", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    text = if (config.enabled) "Puerta cerrada · $pct% de aislamiento"
                    else "Suena como música detrás de una pared o puerta cerrada",
                    color = Color.White.copy(alpha = 0.55f),
                    fontSize = 12.sp
                )
            }
            Switch(
                checked = config.enabled,
                onCheckedChange = { store.save(config.copy(enabled = it)) },
                colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = Color(0xFF121317))
            )
        }

        if (config.enabled) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Grosor de pared", color = Color.White.copy(alpha = 0.78f), fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Text("$pct%", color = accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                Slider(
                    value = config.intensity,
                    onValueChange = { store.save(config.copy(intensity = it)) },
                    valueRange = NextRoomConfig.MIN_INTENSITY..NextRoomConfig.MAX_INTENSITY,
                    colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent)
                )
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val presets = listOf(
                    "Entreabierta" to 0.30f,
                    "Puerta cerrada" to 0.65f,
                    "Fiesta afuera" to 0.90f
                )
                presets.forEach { (label, level) ->
                    val selected = kotlin.math.abs(config.intensity - level) < 0.04f
                    FilterChip(
                        selected = selected,
                        onClick = { store.save(config.copy(intensity = level)) },
                        modifier = Modifier.weight(1f),
                        label = { Text(label, fontSize = 11.5.sp, maxLines = 1) },
                        colors = soundChipColors()
                    )
                }
            }

            if (blockedReason != null) {
                Text(
                    text = blockedReason,
                    color = Color(0xFFFBBF24),
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp
                )
            }
        }
    }
}

/** Studio Route Selector Pill Bar */
@Composable
private fun RouteSelectorBar(
    routes: List<AudioRoute>,
    activeRoute: AudioRoute,
    selectedRoute: AudioRoute,
    onSelect: (AudioRoute) -> Unit,
    accent: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        routes.forEach { route ->
            val isCurrentActive = route == activeRoute
            val isSelected = route == selectedRoute
            val pillBg = when {
                isSelected -> accent.copy(alpha = 0.20f)
                isCurrentActive -> Color.White.copy(alpha = 0.08f)
                else -> Color.White.copy(alpha = 0.035f)
            }
            val borderCol = when {
                isSelected -> accent.copy(alpha = 0.75f)
                isCurrentActive -> accent.copy(alpha = 0.35f)
                else -> Color.Transparent
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = pillBg,
                modifier = Modifier
                    .border(1.dp, borderCol, RoundedCornerShape(12.dp))
                    .clickable { onSelect(route) }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (isCurrentActive) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(accent))
                    }
                    Text(
                        text = route.label,
                        color = if (isSelected) Color.White else Color.White.copy(alpha = 0.7f),
                        fontSize = 13.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                    )
                    if (isCurrentActive) {
                        Text(
                            text = "ACTIVO",
                            color = accent,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StudioAudioMonitor(
    isPlaying: Boolean,
    accent: Color,
    modifier: Modifier = Modifier
) {
    val spectrum = MusicSpectrum.frame.collectAsState()
    val measuredLevels by remember(spectrum) { derivedStateOf { spectrum.value.levels } }
    val levels = measuredLevels.takeIf { isPlaying }
    var drawTrigger by remember { mutableLongStateOf(0L) }
    val animBands = remember { FloatArray(24) }
    val peakBands = remember { FloatArray(24) }
    val peakDecay = remember { FloatArray(24) }

    LaunchedEffect(isPlaying) {
        if (!isPlaying) {
            animBands.fill(0f)
            peakBands.fill(0f)
            peakDecay.fill(0f)
            drawTrigger++
            return@LaunchedEffect
        }
        var lastNanos = 0L
        while (true) {
            withFrameNanos { nowNanos ->
                val frame = MusicSpectrum.frame.value
                val bands = frame.bands

                if (lastNanos != 0L) {
                    val dt = ((nowNanos - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                    for (i in 0 until 24) {
                        val target = if (i < bands.size) bands[i].coerceIn(0f, 1f) else 0f
                        val speed = if (target > animBands[i]) 32f else 11f
                        animBands[i] += (target - animBands[i]) * (speed * dt).coerceIn(0f, 1f)

                        if (animBands[i] >= peakBands[i]) {
                            peakBands[i] = animBands[i]
                            peakDecay[i] = 0f
                        } else {
                            peakDecay[i] += dt * 0.85f
                            peakBands[i] = (peakBands[i] - peakDecay[i] * dt).coerceAtLeast(animBands[i])
                        }
                    }
                }
                lastNanos = nowNanos
                drawTrigger = nowNanos
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(Color.White.copy(alpha = 0.045f))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.GraphicEq, contentDescription = null, tint = accent, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(7.dp))
            Text("Monitor de Audio", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(accent.copy(alpha = 0.18f))
                    .padding(horizontal = 9.dp, vertical = 3.dp)
            ) {
                Text(
                    text = levels?.let { String.format(Locale.getDefault(), "Cresta %.1f dB", it.crestDb) } ?: "Cresta —",
                    color = if (levels != null) accent else Color.White.copy(alpha = 0.45f),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Text("Cresta = pico − RMS · PCM de entrada en bloques de 400 ms", color = Color.White.copy(alpha = 0.45f), fontSize = 11.5.sp)

        // 24-Band FFT Spectrum Analyzer Canvas
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(96.dp)
        ) {
            val _tick = drawTrigger
            val width = size.width
            val height = size.height
            val numBands = 24
            val spacing = 2.5.dp.toPx()
            val totalSpacing = spacing * (numBands - 1)
            val barWidth = ((width - totalSpacing) / numBands).coerceAtLeast(1f)

            // Horizontal reference lines (-12dB, -24dB, -36dB)
            listOf(0.25f, 0.50f, 0.75f).forEach { step ->
                val y = height * (1f - step)
                drawLine(
                    color = Color.White.copy(alpha = 0.05f),
                    start = Offset(0f, y),
                    end = Offset(width, y),
                    strokeWidth = 1.dp.toPx()
                )
            }

            // Frequency bars
            for (i in 0 until numBands) {
                val x = i * (barWidth + spacing)
                val level = animBands[i].coerceIn(0f, 1f)
                val barHeight = (height * level).coerceAtLeast(2.dp.toPx())
                val y = height - barHeight

                val brush = Brush.verticalGradient(
                    colors = listOf(accent, accent.copy(alpha = 0.28f)),
                    startY = y,
                    endY = height
                )

                drawRoundRect(
                    brush = brush,
                    topLeft = Offset(x, y),
                    size = Size(barWidth, barHeight),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                )

                val peak = peakBands[i].coerceIn(0f, 1f)
                if (peak > 0.04f) {
                    val peakY = height - (height * peak).coerceAtLeast(2.dp.toPx())
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.85f),
                        topLeft = Offset(x, peakY),
                        size = Size(barWidth, 2.dp.toPx()),
                        cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx())
                    )
                }
            }
        }

        // Frequency Labels
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            listOf("32Hz", "64", "125", "250", "500", "1k", "2k", "4k", "8k", "16k").forEach { label ->
                Text(label, color = Color.White.copy(alpha = 0.35f), fontSize = 9.5.sp)
            }
        }

        val peakDbfs = levels?.peakDbfs
        val rmsDbfs = levels?.rmsDbfs
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(Modifier.weight(1f)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Pico", color = Color.White.copy(alpha = 0.40f), fontSize = 10.5.sp)
                    Text(
                        text = peakDbfs?.let { String.format(Locale.getDefault(), "%.1f dBFS", it) } ?: "—",
                        color = Color.White.copy(alpha = 0.70f),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                val peakProgress = (((peakDbfs ?: -60f) + 60f) / 60f).coerceIn(0f, 1f)
                LinearProgressIndicator(
                    progress = { peakProgress },
                    modifier = Modifier.fillMaxWidth().height(3.5.dp).padding(top = 3.dp).clip(CircleShape),
                    color = if (peakDbfs != null && peakDbfs > -1f) Color(0xFFEF4444) else accent,
                    trackColor = Color.White.copy(alpha = 0.08f)
                )
            }
            Column(Modifier.weight(1f)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("RMS", color = Color.White.copy(alpha = 0.40f), fontSize = 10.5.sp)
                    Text(
                        text = rmsDbfs?.let { String.format(Locale.getDefault(), "%.1f dBFS", it) } ?: "—",
                        color = Color.White.copy(alpha = 0.70f),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                val rmsProgress = (((rmsDbfs ?: -60f) + 60f) / 60f).coerceIn(0f, 1f)
                LinearProgressIndicator(
                    progress = { rmsProgress },
                    modifier = Modifier.fillMaxWidth().height(3.5.dp).padding(top = 3.dp).clip(CircleShape),
                    color = accent.copy(alpha = 0.8f),
                    trackColor = Color.White.copy(alpha = 0.08f)
                )
            }
        }
    }
}

private fun balanceLabel(balance: Float): String {
    val rounded = (balance * 100).roundToInt()
    return when {
        abs(rounded) <= 2 -> "Centro"
        rounded < 0 -> "Izq ${abs(rounded)}%"
        else -> "Der ${rounded}%"
    }
}

@Composable
private fun SoundCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(Color.White.copy(alpha = 0.045f))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp),
        content = content
    )
}

@Composable
private fun SoundChoice(label: String, value: String, values: List<String>, onSelect: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Color.White.copy(alpha = 0.75f), fontSize = 13.5.sp, modifier = Modifier.weight(1f))
        Box {
            TextButton(onClick = { open = true }) {
                Text(value, color = LocalArtworkAccent.current, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = LocalOverlaySurface.current) {
                values.forEachIndexed { index, text ->
                    DropdownMenuItem(
                        text = { Text(text, color = if (text == value) LocalArtworkAccent.current else Color.White) },
                        onClick = { open = false; onSelect(index) }
                    )
                }
            }
        }
    }
}

@Composable
private fun SoundSwitch(label: String, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Switch(
            checked = enabled,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = LocalArtworkAccent.current, checkedThumbColor = Color(0xFF121317))
        )
    }
}

@Composable
private fun SoundSlider(
    label: String,
    value: String,
    amount: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    enabled: Boolean,
    onValue: (Float) -> Unit,
    onFinished: () -> Unit
) {
    Column {
        Row(Modifier.fillMaxWidth()) {
            Text(label, color = Color.White.copy(alpha = 0.65f), fontSize = 12.sp, modifier = Modifier.weight(1f))
            Text(value, color = LocalArtworkAccent.current, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
        Slider(
            value = amount,
            onValueChange = onValue,
            onValueChangeFinished = onFinished,
            valueRange = range,
            steps = steps,
            enabled = enabled,
            colors = SliderDefaults.colors(
                thumbColor = LocalArtworkAccent.current,
                activeTrackColor = LocalArtworkAccent.current,
                inactiveTrackColor = Color.White.copy(alpha = 0.1f),
                activeTickColor = Color(0xFF121317).copy(alpha = 0.6f),
                inactiveTickColor = LocalArtworkAccent.current.copy(alpha = 0.3f),
                disabledThumbColor = Color.White.copy(alpha = 0.3f),
                disabledActiveTrackColor = Color.White.copy(alpha = 0.15f),
                disabledInactiveTrackColor = Color.White.copy(alpha = 0.06f),
                disabledActiveTickColor = Color.Transparent,
                disabledInactiveTickColor = Color.Transparent
            )
        )
    }
}

@Composable
private fun soundChipColors() = FilterChipDefaults.filterChipColors(
    selectedContainerColor = LocalArtworkAccent.current.copy(alpha = 0.18f),
    selectedLabelColor = LocalArtworkAccent.current,
    labelColor = Color.White.copy(alpha = 0.55f)
)

@Composable
private fun SignalMetaRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        Text(label, color = Color.White.copy(alpha = 0.48f), fontSize = 12.5.sp, modifier = Modifier.width(56.dp))
        Text(value, color = Color.White.copy(alpha = 0.88f), fontSize = 12.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun HorizontalEqRow(
    band: EqBand,
    enabled: Boolean,
    accent: Color,
    onValue: (Float) -> Unit,
    onFinished: () -> Unit
) {
    val freqLabel = if (band.hz >= 1000f) "${decimal(band.hz / 1000f).removeSuffix(".0")}k Hz" else "${band.hz.roundToInt()} Hz"
    Row(
        modifier = Modifier.fillMaxWidth().height(34.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = freqLabel,
            color = Color.White.copy(alpha = if (enabled) 0.72f else 0.35f),
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.width(52.dp)
        )
        Slider(
            value = band.gain,
            onValueChange = { raw ->
                val stepped = (raw * 2f).roundToInt() / 2f
                val snapped = if (abs(stepped) < 0.25f) 0f else stepped
                onValue(snapped.coerceIn(-12f, 12f))
            },
            onValueChangeFinished = onFinished,
            valueRange = -12f..12f,
            steps = 47,
            enabled = enabled,
            modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = Color.White.copy(alpha = 0.1f),
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent,
                disabledThumbColor = Color.White.copy(alpha = 0.25f),
                disabledActiveTrackColor = Color.White.copy(alpha = 0.12f),
                disabledInactiveTrackColor = Color.White.copy(alpha = 0.05f),
                disabledActiveTickColor = Color.Transparent,
                disabledInactiveTickColor = Color.Transparent
            )
        )
        Text(
            text = String.format(Locale.ROOT, "%+.1f", band.gain),
            color = if (enabled && band.gain != 0f) accent else Color.White.copy(alpha = 0.40f),
            fontSize = 11.5.sp,
            fontWeight = if (band.gain != 0f) FontWeight.Bold else FontWeight.Normal,
            textAlign = TextAlign.End,
            modifier = Modifier.width(44.dp)
        )
    }
}

private fun decimal(value: Float) = String.format(Locale.ROOT, "%.1f", value)
private fun hz(value: Float) = if (value >= 1000) "${String.format(Locale.ROOT, "%.1f", value / 1000)} kHz" else "${value.roundToInt()} Hz"

@Composable
private fun EqResponse(profile: EngineProfile, accent: Color) {
    val curve = remember(profile.bands, profile.eq, profile.rate) {
        (0..160).map { point ->
            val frequency = 20.0 * 1000.0.pow(point / 160.0)
            var db = 0.0
            if (profile.eq && frequency < profile.rate / 2) {
                profile.bands.filter { it.hz < profile.rate * 0.48 }.forEach { band ->
                    val a = 10.0.pow(band.gain / 40.0)
                    val w = 2 * PI * band.hz / profile.rate
                    val alpha = sin(w) / (2 * band.q)
                    val a0 = 1 + alpha / a
                    val b0 = (1 + alpha * a) / a0
                    val b1 = -2 * cos(w) / a0
                    val b2 = (1 - alpha * a) / a0
                    val a1 = -2 * cos(w) / a0
                    val a2 = (1 - alpha / a) / a0
                    val f = 2 * PI * frequency / profile.rate
                    val nr = b0 + b1 * cos(f) + b2 * cos(2 * f)
                    val ni = -b1 * sin(f) - b2 * sin(2 * f)
                    val dr = 1 + a1 * cos(f) + a2 * cos(2 * f)
                    val di = -a1 * sin(f) - a2 * sin(2 * f)
                    db += 10 * log10(((nr * nr + ni * ni) / (dr * dr + di * di)).coerceAtLeast(1e-12))
                }
            }
            db.coerceIn(-24.0, 24.0).toFloat()
        }
    }
    Canvas(Modifier.fillMaxWidth().height(130.dp)) {
        for (line in -2..2) {
            val y = size.height / 2 - line * size.height / 4
            drawLine(Color.White.copy(alpha = if (line == 0) 0.16f else 0.06f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
        }
        val path = Path()
        curve.forEachIndexed { i, value ->
            val x = size.width * i / 160
            val y = size.height / 2 - value * size.height / 48
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, accent.copy(alpha = 0.12f), style = Stroke(10.dp.toPx()))
        drawPath(path, accent, style = Stroke(2.dp.toPx()))
    }
}
