// Adapted from Mochy-Music (GPL-3.0)
package com.yang.player.audio

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Parcelable
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class LdacQuality(val label: String, val kbps: Int?) {
    HIGH("Alta (990 kbps)", 990),
    STANDARD("Estándar (660 kbps)", 660),
    LOW("Estable (330 kbps)", 330),
    ADAPTIVE("Adaptativa", null)
}

data class BluetoothCodecInfo(
    val name: String,
    val sampleRate: Int?,
    val bits: Int?,
    val ldac: LdacQuality?,
    val alternatives: List<String>
) {
    val lossless: Boolean get() = name.contains("lossless", ignoreCase = true)

    val better: String?
        get() {
            val here = rank(name)
            return alternatives.maxByOrNull(::rank)?.takeIf { rank(it) > here && rank(it) >= Rank.getValue("aptx hd") }
        }

    companion object {
        fun fromStatus(status: Any): BluetoothCodecInfo? = runCatching {
            val config = status.javaClass.getMethod("getCodecConfig").invoke(status) ?: return null
            val selectable = when (val raw = status.javaClass.getMethod("getCodecsSelectableCapabilities").invoke(status)) {
                is Collection<*> -> raw.toList()
                is Array<*> -> raw.toList()
                else -> emptyList()
            }
            val name = nameOf(config) ?: return null
            BluetoothCodecInfo(
                name = name,
                sampleRate = int(config, "getSampleRate")?.let(::rateOf),
                bits = int(config, "getBitsPerSample")?.let(::bitsOf),
                ldac = if (int(config, "getCodecType") == 4) ldacOf(long(config, "getCodecSpecific1")) else null,
                alternatives = selectable.mapNotNull { it?.let(::nameOf) }.distinct().filter { it != name }
            )
        }.getOrNull()

        private fun nameOf(config: Any): String? {
            if (Build.VERSION.SDK_INT >= 35) {
                runCatching {
                    val extended = config.javaClass.getMethod("getExtendedCodecType").invoke(config)
                    (extended?.javaClass?.getMethod("getCodecName")?.invoke(extended) as? String)?.takeIf { it.isNotBlank() }
                }.getOrNull()?.let { return tidy(it) }
            }
            return when (int(config, "getCodecType")) {
                0 -> "SBC"
                1 -> "AAC"
                2 -> "aptX"
                3 -> "aptX HD"
                4 -> "LDAC"
                5 -> "LC3"
                6 -> "Opus"
                null -> null
                else -> runCatching { config.javaClass.getMethod("getCodecName").invoke(config) as? String }.getOrNull()?.let(::tidy)
            }
        }

        private fun tidy(name: String): String = name
            .replace("APTX", "aptX", ignoreCase = true)
            .replace("ADAPTIVE", "Adaptive", ignoreCase = true)
            .replace("LOSSLESS", "Lossless", ignoreCase = true)

        private fun int(target: Any, method: String): Int? =
            runCatching { (target.javaClass.getMethod(method).invoke(target) as? Number)?.toInt() }.getOrNull()

        private fun long(target: Any, method: String): Long? =
            runCatching { (target.javaClass.getMethod(method).invoke(target) as? Number)?.toLong() }.getOrNull()

        private fun rateOf(mask: Int): Int? = when {
            mask and 0x20 != 0 -> 192_000
            mask and 0x10 != 0 -> 176_400
            mask and 0x08 != 0 -> 96_000
            mask and 0x04 != 0 -> 88_200
            mask and 0x02 != 0 -> 48_000
            mask and 0x01 != 0 -> 44_100
            else -> null
        }

        private fun bitsOf(mask: Int): Int? = when {
            mask and 0x04 != 0 -> 32
            mask and 0x02 != 0 -> 24
            mask and 0x01 != 0 -> 16
            else -> null
        }

        private fun ldacOf(value: Long?): LdacQuality? = when (value?.let { it % 10 }) {
            0L -> LdacQuality.HIGH
            1L -> LdacQuality.STANDARD
            2L -> LdacQuality.LOW
            3L -> LdacQuality.ADAPTIVE
            else -> null
        }

        private val Rank = mapOf(
            "sbc" to 0,
            "aac" to 1,
            "lc3" to 1,
            "opus" to 1,
            "aptx" to 2,
            "aptx hd" to 3,
            "aptx adaptive" to 4,
            "ldac" to 5,
            "aptx lossless" to 6
        )

        private fun rank(name: String): Int {
            val lower = name.lowercase()
            if (lower.startsWith("lhdc")) return 5
            return Rank[lower] ?: Rank.entries.filter { lower.startsWith(it.key) }.maxOfOrNull { it.value } ?: 0
        }
    }
}

/** Observes the active Bluetooth A2DP/LE Audio codec and USB DAC output changes. */
class BluetoothCodecWatcher(context: Context) {

    sealed interface State {
        data object None : State
        data class NeedsPermission(val device: String) : State
        data class LeAudio(val device: String) : State
        data class Unknown(val device: String) : State
        data class Known(val device: String, val codec: BluetoothCodecInfo) : State
    }

    private val app = context.applicationContext
    private val audio = app.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var scope: CoroutineScope? = null
    private var proxy: BluetoothA2dp? = null

    private val _state = MutableStateFlow<State>(State.None)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _routeVersion = MutableStateFlow(0)
    val routeVersion: StateFlow<Int> = _routeVersion.asStateFlow()

    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            _routeVersion.value++
            refresh()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            _routeVersion.value++
            refresh()
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            @Suppress("DEPRECATION")
            val status = intent.getParcelableExtra<Parcelable>(ExtraCodecStatus)
            val parsed = status?.let(BluetoothCodecInfo::fromStatus)
            val device = (_state.value as? State.Known)?.device ?: (_state.value as? State.Unknown)?.device
            if (parsed != null && device != null) _state.value = State.Known(device, parsed) else refresh()
        }
    }

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            this@BluetoothCodecWatcher.proxy = proxy as? BluetoothA2dp
            refresh()
        }

        override fun onServiceDisconnected(profile: Int) {
            proxy = null
        }
    }

    fun start() {
        if (scope != null) return
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        runCatching { audio?.registerAudioDeviceCallback(devices, main) }
        val filter = IntentFilter().apply {
            addAction(ActionCodecChanged)
            addAction(ActionActiveDeviceChanged)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
        }
        runCatching { ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_EXPORTED) }
        connectProxy()
        refresh()
    }

    fun stop() {
        scope?.cancel()
        scope = null
        runCatching { audio?.unregisterAudioDeviceCallback(devices) }
        runCatching { app.unregisterReceiver(receiver) }
        proxy?.let { p ->
            runCatching {
                app.getSystemService(BluetoothManager::class.java)?.adapter?.closeProfileProxy(BluetoothProfile.A2DP, p)
            }
        }
        proxy = null
    }

    fun refresh() {
        val currentScope = scope ?: return
        currentScope.launch { _state.value = read() }
        if (proxy == null) connectProxy()
    }

    private fun connectProxy() {
        if (!hasPermission()) return
        runCatching {
            app.getSystemService(BluetoothManager::class.java)?.adapter
                ?.getProfileProxy(app, profileListener, BluetoothProfile.A2DP)
        }
    }

    private fun hasPermission(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        ContextCompat.checkSelfPermission(app, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun read(): State {
        val outputs = runCatching { audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.toList() }.getOrNull().orEmpty()
        val a2dp = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
        if (a2dp == null) {
            val le = outputs.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET || it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
            }
            return le?.let { State.LeAudio(it.productName?.toString().orEmpty().ifBlank { "Bluetooth LE Audio" }) } ?: State.None
        }
        val name = a2dp.productName?.toString()?.trim().orEmpty().ifEmpty { "Bluetooth" }
        if (!hasPermission()) return State.NeedsPermission(name)
        val codec = proxy?.let { p -> codecOf(p, a2dp) }
        val known = (_state.value as? State.Known)?.takeIf { it.device == name }
        return codec?.let { State.Known(name, it) } ?: known ?: State.Unknown(name)
    }

    @SuppressLint("MissingPermission")
    private fun codecOf(proxy: BluetoothA2dp, output: AudioDeviceInfo): BluetoothCodecInfo? = runCatching {
        val connected = proxy.connectedDevices
        val device = connected.firstOrNull {
            output.address.isNotEmpty() && it.address.equals(output.address, ignoreCase = true)
        } ?: connected.firstOrNull() ?: return null
        val status = proxy.javaClass.getMethod("getCodecStatus", BluetoothDevice::class.java).invoke(proxy, device)
        status?.let(BluetoothCodecInfo::fromStatus)
    }.onFailure {
        Log.i(TAG, "Bluetooth codec lookup refused: ${it.cause ?: it}")
    }.getOrNull()

    private companion object {
        const val TAG = "HardwareOutputInspector"
        const val ActionCodecChanged = "android.bluetooth.a2dp.profile.action.CODEC_CONFIG_CHANGED"
        const val ActionActiveDeviceChanged = "android.bluetooth.a2dp.profile.action.ACTIVE_DEVICE_CHANGED"
        const val ExtraCodecStatus = "android.bluetooth.extra.CODEC_STATUS"
    }
}

data class DacFormat(val sampleRate: Int, val bits: Int)

data class UsbDacDetails(
    val name: String,
    val maker: String?,
    val vendorId: Int?,
    val productId: Int?,
    val firmware: String?,
    val uacVersion: Int?,
    val asyncClock: Boolean?,
    val maxPowerMa: Int?,
    val hasMic: Boolean,
    val rates: List<Int>,
    val bitDepths: List<Int>,
    val bitPerfect: List<DacFormat>?,
    val androidOutput: Boolean
)

object UsbDacReader {

    fun read(context: Context): UsbDacDetails? {
        val audio = context.getSystemService(AudioManager::class.java)
        val output = audio?.let(::usbOutput)
        val usb = context.getSystemService(UsbManager::class.java)?.let(::audioDevice)
        if (output == null && usb == null) return null

        val streaming = usb?.let(::streamingInterfaces).orEmpty()
        val outEndpoints = streaming.flatMap { iface ->
            (0 until iface.endpointCount).map(iface::getEndpoint).filter { ep ->
                ep.direction == UsbConstants.USB_DIR_OUT && ep.type == UsbConstants.USB_ENDPOINT_XFER_ISOC
            }
        }
        val hasMic = streaming.any { iface ->
            (0 until iface.endpointCount).map(iface::getEndpoint).any { ep ->
                ep.direction == UsbConstants.USB_DIR_IN && ep.type == UsbConstants.USB_ENDPOINT_XFER_ISOC &&
                    (ep.attributes shr 4) and 3 == 0
            }
        } || output?.type == AudioDeviceInfo.TYPE_USB_HEADSET

        return UsbDacDetails(
            name = usb?.productName?.trim()?.takeIf { it.isNotEmpty() }
                ?: output?.productName?.toString()?.removePrefix("USB-Audio - ")?.trim()?.takeIf { it.isNotEmpty() }
                ?: "USB DAC",
            maker = usb?.manufacturerName?.trim()?.takeIf { it.isNotEmpty() },
            vendorId = usb?.vendorId,
            productId = usb?.productId,
            firmware = usb?.version?.takeIf { it.isNotBlank() },
            uacVersion = usb?.let(::uacVersion),
            asyncClock = outEndpoints.takeIf { it.isNotEmpty() }?.any { (it.attributes shr 2) and 3 == 1 },
            maxPowerMa = usb?.takeIf { it.configurationCount > 0 }?.getConfiguration(0)?.maxPower,
            hasMic = hasMic,
            rates = output?.sampleRates?.distinct()?.sorted().orEmpty(),
            bitDepths = output?.encodings?.toList().orEmpty().mapNotNull(::bitDepthOf).distinct().sorted(),
            bitPerfect = when {
                Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> null
                output == null || audio == null -> emptyList()
                else -> MixerFormats.bitPerfect(audio, output)
            },
            androidOutput = output != null
        )
    }

    fun mixerRate(): Int? = runCatching { AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC) }
        .getOrNull()?.takeIf { it > 0 }

    fun activeOutputSummary(context: Context): String {
        val audio = context.getSystemService(AudioManager::class.java) ?: return "Salida estándar"
        val outputs = runCatching { audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList() }.getOrDefault(emptyList())
        return when {
            outputs.any { isUsbAudio(it.type) } -> "USB DAC"
            outputs.any { it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET } -> "Jack 3.5 mm / Cableado"
            outputs.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET || it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER } -> "Bluetooth"
            else -> "Altavoz del teléfono"
        }
    }

    private fun isUsbAudio(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_USB_DEVICE ||
            type == AudioDeviceInfo.TYPE_USB_HEADSET ||
            type == AudioDeviceInfo.TYPE_USB_ACCESSORY

    private fun usbOutput(audio: AudioManager): AudioDeviceInfo? =
        runCatching { audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList() }.getOrDefault(emptyList())
            .firstOrNull { it.isSink && isUsbAudio(it.type) }

    private fun audioDevice(usb: UsbManager): UsbDevice? =
        runCatching { usb.deviceList.values.toList() }.getOrDefault(emptyList())
            .sortedBy { it.deviceId }
            .firstOrNull { streamingInterfaces(it).isNotEmpty() }

    private fun streamingInterfaces(device: UsbDevice) =
        (0 until device.interfaceCount).map(device::getInterface)
            .filter { it.interfaceClass == UsbConstants.USB_CLASS_AUDIO && it.interfaceSubclass == 2 }

    private fun uacVersion(device: UsbDevice): Int? =
        (0 until device.interfaceCount).map(device::getInterface)
            .firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_AUDIO }
            ?.let { when (it.interfaceProtocol) { 0x20 -> 2; 0x30 -> 3; else -> 1 } }

    internal fun bitDepthOf(encoding: Int): Int? = when (encoding) {
        AudioFormat.ENCODING_PCM_8BIT -> 8
        AudioFormat.ENCODING_PCM_16BIT -> 16
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
        AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 32
        else -> null
    }
}

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private object MixerFormats {
    fun bitPerfect(audio: AudioManager, device: AudioDeviceInfo): List<DacFormat> =
        runCatching { audio.getSupportedMixerAttributes(device) }.getOrDefault(emptyList())
            .filter { it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT }
            .mapNotNull { attr -> UsbDacReader.bitDepthOf(attr.format.encoding)?.let { DacFormat(attr.format.sampleRate, it) } }
            .distinct()
            .sortedWith(compareBy({ it.bits }, { it.sampleRate }))
}
