package com.yang.player.audio

import android.content.*
import android.content.pm.PackageManager
import android.os.*
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.view.KeyEvent
import com.yang.bridge.YinProtocol
import com.yang.player.BuildConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest

data class YinPresetOption(val id: String, val name: String)

data class YinState(
    val installed: Boolean = false,
    val ready: Boolean = false,
    val dopReady: Boolean = false,
    val active: Boolean = false,
    val dopActive: Boolean = false,
    val message: String = "",
    val output: String = "",
    val enabled: Boolean? = null,
    val rate: Int = 0,
    val encoding: Int = 0,
    val direct: Boolean = false,
    val dsdRate: Int = 0,
    val profileName: String = "",
    val deviceName: String = "",
    val engine: String = "",
    val dspBypass: Boolean = false,
    val effectsSummary: String = "",
    val activePresetId: String = "",
    val activePresetName: String = "",
    val presets: List<YinPresetOption> = emptyList()
)

fun formatYinRate(rate: Int): String {
    if (rate <= 0) return ""
    return if (rate % 1000 == 0) "${rate / 1000} kHz"
    else "${String.format(java.util.Locale.ROOT, "%.1f", rate / 1000f)} kHz"
}

fun formatShortBits(encoding: Int): String = when (encoding) {
    2 -> "16b"
    21 -> "24b"
    22 -> "32b"
    4 -> "F32"
    else -> ""
}

/** Explicit authenticated binding; installed/running alone never disables Yang's output. */
class YinConnector private constructor(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(YinState(installed = trusted()))
    val state = _state.asStateFlow()
    @Volatile private var remote: IBinder? = null
    @Volatile private var retryAfter = 0L
    @Volatile private var protectedSession = false
    @Volatile private var currentMediaButtons: IBinder? = null
    private var mediaButtonHandler: ((Int) -> Unit)? = null
    private var bound = false
    private var poll: Job? = null
    @Volatile private var source = Bundle()
    fun updateSource(value: Bundle) { source = Bundle(value) }
    internal fun sourceSnapshot(): Bundle = source
    internal fun setMediaButtonHandler(handler: ((Int) -> Unit)?) {
        mediaButtonHandler = handler
    }

    private fun mediaButtonReceiver(): IBinder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != YinProtocol.MEDIA_BUTTON) return super.onTransact(code, data, reply, flags)
            val uid = Binder.getCallingUid()
            if (currentMediaButtons !== this || !trusted() ||
                runCatching { context.packageManager.getPackageUid(YinProtocol.PACKAGE, 0) }.getOrNull() != uid
            ) throw SecurityException("Control multimedia de Yin no autorizado")

            data.enforceInterface(YinProtocol.MEDIA_BUTTON_DESCRIPTOR)
            val key = data.readInt()
            when (key) {
                KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP,
                KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    main.post { if (currentMediaButtons === this) mediaButtonHandler?.invoke(key) }
                }
            }
            return true
        }
    }
    private val reconnect = Runnable { bind() }
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            if (!trusted()) { disconnect(); return }
            remote = service
            runCatching { service.linkToDeath({ main.post { disconnect() } }, 0) }
            poll?.cancel()
            poll = scope.launch {
                while (isActive && remote === service) {
                    try {
                        val result = YinProtocol.call(service, YinProtocol.HELLO, null)
                        acceptHello(result)
                    } catch (_: Exception) { main.post { disconnect() }; break }
                    delay(1000)
                }
            }
        }
        override fun onServiceDisconnected(name: ComponentName) { disconnect() }
        override fun onBindingDied(name: ComponentName) { disconnect() }
        override fun onNullBinding(name: ComponentName) { disconnect() }
    }
    init { main.post { bind() } }
    private fun trusted(): Boolean = runCatching {
        val info = context.packageManager.getPackageInfo(YinProtocol.PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES)
        info.signingInfo?.apkContentsSigners?.any { signature -> MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) } == BuildConfig.YIN_CERT_SHA256 } == true
    }.getOrDefault(false)
    private fun bind() {
        if (bound) return
        main.removeCallbacks(reconnect)
        val intent = Intent().setComponent(ComponentName(YinProtocol.PACKAGE, YinProtocol.SERVICE))
        if (trusted() && context.packageManager.resolveService(intent, 0) != null) {
            bound = runCatching { context.bindService(intent, connection, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
            _state.update { it.copy(installed = true) }
        } else _state.value = YinState()
        if (!bound) main.postDelayed(reconnect, 5000)
    }
    private fun disconnect() {
        poll?.cancel(); remote = null
        currentMediaButtons = null
        if (bound) runCatching { context.unbindService(connection) }
        bound = false
        _state.update { it.copy(ready = false, dopReady = false, active = protectedSession, dopActive = false, message = "Yin se desconectó · esperando sin reproducir audio sin efectos") }
        main.removeCallbacks(reconnect); main.postDelayed(reconnect, 1500)
    }
    fun canOpen() = _state.value.ready && SystemClock.elapsedRealtime() >= retryAfter && remote?.isBinderAlive == true
    fun canOpenDop() = canOpen() && _state.value.dopReady
    /** Protect audio already handed to Yin while allowing local playback during initial discovery. */
    fun mustWaitForYin() = protectedSession && _state.value.enabled != false
    private fun acceptHello(result: Bundle) {
        val enabled = if (result.containsKey("enabled")) result.getBoolean("enabled") else if (result.getBoolean("ready")) true else _state.value.enabled
        if (enabled == false) { protectedSession = false; retryAfter = 0; currentMediaButtons = null }
        val ready = result.getInt("version") == YinProtocol.VERSION && result.getBoolean("ready") && SystemClock.elapsedRealtime() >= retryAfter
        val dopReady = ready && result.getBoolean("dopReady", false)
        val hasSession = result.containsKey("session")
        val ids = result.getStringArray("presetIds")
        val names = result.getStringArray("presetNames")
        _state.update {
            val parsedPresets = if (ids != null && names != null) {
                (0 until minOf(ids.size, names.size)).map { idx -> YinPresetOption(ids[idx], names[idx]) }
            } else it.presets
            val isDop = enabled != false && hasSession && result.getBoolean("dop", false)
            it.copy(
                installed = true,
                enabled = enabled,
                ready = ready,
                dopReady = dopReady,
                active = if (enabled == false) false else it.active,
                dopActive = if (enabled == false) false else if (hasSession) isDop else it.dopActive,
                message = if (SystemClock.elapsedRealtime() < retryAfter) it.message else result.getString("message").orEmpty(),
                rate = if (hasSession && enabled != false) result.getInt("rate", 0) else 0,
                encoding = if (hasSession && enabled != false) result.getInt("encoding", 0) else 0,
                direct = hasSession && enabled != false && result.getBoolean("direct", false),
                dsdRate = if (isDop) result.getInt("dsdRate", 0) else 0,
                profileName = result.getString("profileName", it.profileName),
                deviceName = if (hasSession && enabled != false) result.getString("device", "") else "",
                engine = result.getString("engine", it.engine),
                dspBypass = result.getBoolean("dspBypass", it.dspBypass),
                effectsSummary = result.getString("effects", it.effectsSummary),
                activePresetId = result.getString("activePresetId", it.activePresetId),
                activePresetName = result.getString("activePresetName", it.activePresetName),
                presets = parsedPresets
            )
        }
    }
    fun open(rate: Int, channels: Int, encoding: Int, volume: Float, playing: Boolean): YinChannel {
        val service = remote?.takeIf { canOpen() } ?: throw IOException("Yin no está listo")
        val token = Binder()
        val mediaButtons = mediaButtonReceiver()
        val args = Bundle().apply { putInt("version", YinProtocol.VERSION); putInt("rate", rate); putInt("channels", channels); putInt("encoding", encoding); putFloat("volume", volume); putBoolean("playing", playing); putBinder("client", token) }
        args.putBundle("source", sourceSnapshot())
        args.putBinder(YinProtocol.MEDIA_BUTTON_BINDER, mediaButtons)
        val result = YinProtocol.call(service, YinProtocol.OPEN, args)
        if (!result.getBoolean("ok")) {
            runCatching { result.getParcelable<ParcelFileDescriptor>("fd")?.close() }
            runCatching { YinProtocol.call(service, YinProtocol.CLOSE, Bundle().apply { putString("session", result.getString("session")) }) }
            throw IOException(result.getString("message", "Yin no pudo abrir su motor"))
        }
        val fd = result.getParcelable<ParcelFileDescriptor>("fd") ?: throw IOException("Yin no entregó el canal PCM")
        try {
            Os.fcntlInt(fd.fileDescriptor, OsConstants.F_SETFL, Os.fcntlInt(fd.fileDescriptor, OsConstants.F_GETFL, 0) or OsConstants.O_NONBLOCK)
            return YinChannel(service, token, fd, result, this, rate, channels, encoding).also {
                val outRate = result.getInt("rate")
                val outEncoding = result.getInt("encoding")
                val output = "${outRate / 1000f} kHz · ${pcmName(outEncoding)}\n${result.getString("message").orEmpty()}"
                protectedSession = true
                currentMediaButtons = mediaButtons
                _state.update {
                    it.copy(
                        active = true,
                        dopActive = false,
                        enabled = true,
                        output = output,
                        rate = outRate,
                        encoding = outEncoding,
                        direct = result.getBoolean("direct", false),
                        dsdRate = 0,
                        deviceName = result.getString("device", it.deviceName),
                        engine = result.getString("engine", "libjamesdsp"),
                        dspBypass = result.getBoolean("dspBypass", it.dspBypass),
                        effectsSummary = result.getString("effects", it.effectsSummary)
                    )
                }
            }
        } catch (failure: Exception) {
            runCatching { YinProtocol.call(service, YinProtocol.CLOSE, Bundle().apply { putString("session", result.getString("session")) }) }
            fd.close(); throw failure
        }
    }
    fun openDop(pfd: ParcelFileDescriptor, offsetMs: Long, playing: Boolean, sourceOverride: Bundle? = null): YinDopChannel {
        val service = remote?.takeIf { canOpenDop() } ?: run {
            runCatching { pfd.close() }
            throw IOException("Yin DoP no está listo")
        }
        val token = Binder()
        val mediaButtons = mediaButtonReceiver()
        val args = Bundle().apply {
            putInt("version", YinProtocol.VERSION)
            putParcelable("fd", pfd)
            putLong("offsetMs", offsetMs.coerceAtLeast(0L))
            putBoolean("playing", playing)
            putBinder("client", token)
            putBundle("source", sourceOverride ?: sourceSnapshot())
            putBinder(YinProtocol.MEDIA_BUTTON_BINDER, mediaButtons)
        }
        val result = try {
            YinProtocol.call(service, YinProtocol.OPEN_DOP, args)
        } finally {
            // Binder already duplicated the file descriptor into Yin; close Yang's copy cleanly.
            runCatching { pfd.close() }
        }
        if (!result.getBoolean("ok")) {
            runCatching { YinProtocol.call(service, YinProtocol.CLOSE, Bundle().apply { putString("session", result.getString("session")) }) }
            throw IOException(result.getString("message", "Yin no pudo abrir DoP"))
        }
        val dsdRate = result.getInt("dsdRate", 5644800)
        val carrierRate = result.getInt("rate", 352800)
        val carrierEncoding = result.getInt("encoding")
        val dsdLabel = if (dsdRate == 5644800) "DSD128" else "DSD64"
        val output = "$dsdLabel · DoP · ${carrierRate / 1000f} kHz · ${pcmName(carrierEncoding)}\n${result.getString("message").orEmpty()}"
        protectedSession = true
        currentMediaButtons = mediaButtons
        _state.update {
            it.copy(
                active = true,
                dopActive = true,
                enabled = true,
                output = output,
                rate = carrierRate,
                encoding = carrierEncoding,
                direct = true,
                dsdRate = dsdRate,
                deviceName = result.getString("device", it.deviceName),
                effectsSummary = result.getString("effects", "Bypass completo")
            )
        }
        return YinDopChannel(service, token, result, this)
    }
    fun setDspBypass(bypass: Boolean) {
        val service = remote?.takeIf { it.isBinderAlive } ?: return
        _state.update { it.copy(dspBypass = bypass) }
        scope.launch {
            runCatching {
                val args = Bundle().apply { putBoolean("bypass", bypass) }
                acceptHello(YinProtocol.call(service, YinProtocol.SET_BYPASS, args))
            }
        }
    }

    fun applyPreset(presetId: String) {
        val service = remote?.takeIf { it.isBinderAlive } ?: return
        val presetName = _state.value.presets.firstOrNull { it.id == presetId }?.name.orEmpty()
        _state.update {
            it.copy(
                activePresetId = presetId,
                activePresetName = if (presetName.isNotEmpty()) presetName else it.activePresetName,
                dspBypass = false
            )
        }
        scope.launch {
            runCatching {
                val args = Bundle().apply { putString("presetId", presetId) }
                acceptHello(YinProtocol.call(service, YinProtocol.APPLY_PRESET, args))
            }
        }
    }

    fun openYinControl(context: Context) {
        context.packageManager.getLaunchIntentForPackage(YinProtocol.PACKAGE)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?.let(context::startActivity)
    }

    fun stopped() {
        currentMediaButtons = null
        _state.update { it.copy(active = protectedSession && it.enabled != false, dopActive = false, dsdRate = 0) }
    }
    fun failed(reason: String) {
        retryAfter = SystemClock.elapsedRealtime() + 300
        _state.update { it.copy(ready = false, active = protectedSession, message = "$reason · esperando a Yin en silencio") }
        scope.launch {
            delay(320)
            remote?.let { service -> runCatching { acceptHello(YinProtocol.call(service, YinProtocol.HELLO, null)) } }
        }
    }
    companion object {
        @Volatile private var instance: YinConnector? = null
        fun get(context: Context) = instance ?: synchronized(this) { instance ?: YinConnector(context.applicationContext).also { instance = it } }
    }
}

class YinChannel internal constructor(private val remote: IBinder, @Suppress("unused") private val lifetime: IBinder,
    private val fd: ParcelFileDescriptor, initial: Bundle, private val owner: YinConnector, private val inputRate: Int, private val inputChannels: Int, inputEncoding: Int) {
    private val frameBytes = inputChannels * when(inputEncoding) { 3 -> 1; 2 -> 2; 21 -> 3; else -> 4 }
    private val session = initial.getString("session") ?: throw IOException("Sesión de Yin inválida")
    private var cached = initial
    private var polledAt = 0L
    private var changedAt = SystemClock.elapsedRealtime()
    private var previousPosition = 0L
    var written = 0L; private set
    var eos = false; private set
    private var closed = false
    private var playing = false
    private var partialFrame = 0
    private var sentSource: Bundle? = null
    private fun args() = Bundle().apply { putString("session", session) }
    fun status(force: Boolean = false): Bundle {
        if (closed || !remote.isBinderAlive || !lifetime.isBinderAlive) throw IOException("Yin se desconectó")
        val now = SystemClock.elapsedRealtime()
        if (force || now - polledAt > 50) {
            val source = owner.sourceSnapshot()
            val request = args().apply { if (sentSource !== source) putBundle("source", source) }
            cached = YinProtocol.call(remote, YinProtocol.STATUS, request); polledAt = now; sentSource = source
            if (!cached.getBoolean("ok")) throw IOException(cached.getString("message", "Falló el motor Yin"))
            // Seal on a complete PCM frame. Already accepted data still runs through
            // the old graph; the caller retains the next buffer for the new graph.
            if (cached.getBoolean("reconfigure") && partialFrame == 0 && !eos) finish()
            val position = cached.getLong("positionUs")
            if (position != previousPosition || !playing || position + 20_000 >= written * 1_000_000L / (inputRate.toLong() * frameBytes) || cached.getBoolean("drained")) { previousPosition = position; changedAt = now }
            if (playing && written > 0 && now - changedAt > 5000) throw IOException("El motor Yin dejó de avanzar")
        }
        return cached
    }
    fun write(buffer: ByteBuffer): Boolean {
        val state = status()
        if (eos) return false
        val start = buffer.position()
        val transitioning = state.getBoolean("reconfigure")
        val playedBytes = state.getLong("positionUs") * inputRate / 1_000_000L * frameBytes
        val inFlight = (written - playedBytes).coerceAtLeast(0)
        val budget = inputRate.toLong() * frameBytes * 400 / 1000 - inFlight
        if (!transitioning && budget < frameBytes && partialFrame == 0) return false
        val frameBudget = (budget / frameBytes).coerceAtLeast(1L).coerceAtMost(Int.MAX_VALUE.toLong() / frameBytes).toInt()
        val countLimit = minOf(buffer.remaining() - partialFrame,
            if (transitioning) frameBytes - partialFrame else frameBudget * frameBytes - partialFrame)
        if (countLimit <= 0) return !buffer.hasRemaining()
        val slice = buffer.duplicate().apply { position(start + partialFrame); limit(position() + countLimit) }
        try {
            val count = Os.write(fd.fileDescriptor, slice)
            val accepted = partialFrame + count
            buffer.position(start + accepted / frameBytes * frameBytes)
            partialFrame = accepted % frameBytes
            written += count
            if (transitioning && partialFrame == 0) finish()
        } catch (error: ErrnoException) { if (error.errno != OsConstants.EAGAIN) throw IOException("Se cerró el PCM de Yin", error) }
        return !buffer.hasRemaining()
    }
    fun state(play: Boolean, volume: Float) {
        playing = play; changedAt = SystemClock.elapsedRealtime()
        val response = YinProtocol.call(remote, YinProtocol.STATE, args().apply { putBoolean("playing", play); putFloat("volume", volume) })
        if (!response.getBoolean("ok")) throw IOException(response.getString("message", "Yin perdió la sesión"))
    }
    fun finish() { if (!eos) { Os.shutdown(fd.fileDescriptor, OsConstants.SHUT_WR); eos = true; YinProtocol.call(remote, YinProtocol.EOS, args()) } }
    fun close() {
        if (closed) return
        closed = true
        runCatching { YinProtocol.call(remote, YinProtocol.CLOSE, args()) }
        runCatching { fd.close() }; owner.stopped()
    }
}

class YinDopChannel internal constructor(
    private val remote: IBinder,
    @Suppress("unused") private val lifetime: IBinder,
    initial: Bundle,
    private val owner: YinConnector
) {
    private val session = initial.getString("session") ?: throw IOException("Sesión DoP de Yin inválida")
    val durationMs: Long = (initial.getLong("durationUs", 0L) / 1000L).coerceAtLeast(0L)
    private var cached = initial
    private var closed = false
    private var sentSource: Bundle? = null

    private fun args() = Bundle().apply { putString("session", session) }

    fun status(): Bundle {
        if (closed || !remote.isBinderAlive || !lifetime.isBinderAlive) throw IOException("Yin se desconectó")
        val source = owner.sourceSnapshot()
        val request = args().apply { if (sentSource !== source) putBundle("source", source) }
        cached = YinProtocol.call(remote, YinProtocol.STATUS, request)
        sentSource = source
        if (!cached.getBoolean("ok")) throw IOException(cached.getString("message", "Falló el motor DoP de Yin"))
        return cached
    }

    fun state(play: Boolean) {
        if (closed || !remote.isBinderAlive || !lifetime.isBinderAlive) throw IOException("Yin se desconectó")
        val response = YinProtocol.call(remote, YinProtocol.STATE, args().apply {
            putBoolean("playing", play)
            putFloat("volume", 1f)
        })
        if (!response.getBoolean("ok")) throw IOException(response.getString("message", "Yin perdió la sesión DoP"))
        cached = response
    }

    fun seek(positionMs: Long) {
        if (closed || !remote.isBinderAlive || !lifetime.isBinderAlive) throw IOException("Yin se desconectó")
        val response = YinProtocol.call(remote, YinProtocol.SEEK, args().apply {
            putLong("positionMs", positionMs.coerceAtLeast(0L))
        })
        if (!response.getBoolean("ok")) throw IOException(response.getString("message", "Falló la búsqueda DoP"))
        cached = response
    }

    fun close() {
        if (closed) return
        closed = true
        runCatching { YinProtocol.call(remote, YinProtocol.CLOSE, args()) }
        owner.stopped()
    }
}
