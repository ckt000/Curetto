package app.curetto.player.core.playback

import android.media.AudioFormat
import app.curetto.player.core.model.AudioOutputInfo
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Tracks the active ExoPlayer [android.media.AudioTrack] configuration and offload sleep state.
 */
@Singleton
class AudioOutputMonitor @Inject constructor() {
    private val lock = Any()
    private var activeKey: AudioTrackKey? = null
    private val _audioOutput = MutableStateFlow<AudioOutputInfo?>(null)

    val audioOutput: StateFlow<AudioOutputInfo?> = _audioOutput.asStateFlow()

    fun onAudioTrackInitialized(
        encoding: Int,
        sampleRateHz: Int,
        channelConfig: Int,
        isOffload: Boolean
    ) {
        val key = AudioTrackKey(encoding, sampleRateHz, channelConfig, isOffload)
        val info = AudioOutputInfo(
            encoding = formatAudioEncoding(encoding),
            sampleRateHz = sampleRateHz,
            channelCount = channelCountFromConfig(channelConfig),
            isOffload = isOffload,
            isSleepingForOffload = false
        )
        synchronized(lock) {
            activeKey = key
            _audioOutput.value = info
        }
    }

    fun onAudioTrackReleased(
        encoding: Int,
        sampleRateHz: Int,
        channelConfig: Int,
        isOffload: Boolean
    ) {
        val key = AudioTrackKey(encoding, sampleRateHz, channelConfig, isOffload)
        synchronized(lock) {
            if (activeKey == key) {
                activeKey = null
                _audioOutput.value = null
            }
        }
    }

    fun onSleepingForOffloadChanged(isSleeping: Boolean) {
        synchronized(lock) {
            val current = _audioOutput.value ?: return
            if (!current.isOffload || current.isSleepingForOffload == isSleeping) return
            _audioOutput.value = current.copy(isSleepingForOffload = isSleeping)
        }
    }

    fun clear() {
        synchronized(lock) {
            activeKey = null
            _audioOutput.value = null
        }
    }

    private data class AudioTrackKey(
        val encoding: Int,
        val sampleRateHz: Int,
        val channelConfig: Int,
        val isOffload: Boolean
    )
}

internal fun formatAudioEncoding(encoding: Int): String = when (encoding) {
    AudioFormat.ENCODING_PCM_FLOAT -> "PCM 32-bit Float"
    AudioFormat.ENCODING_PCM_32BIT -> "PCM 32-bit"
    AudioFormat.ENCODING_PCM_24BIT_PACKED -> "PCM 24-bit"
    AudioFormat.ENCODING_PCM_16BIT -> "PCM 16-bit"
    AudioFormat.ENCODING_PCM_8BIT -> "PCM 8-bit"
    AudioFormat.ENCODING_MP3 -> "MP3"
    AudioFormat.ENCODING_AAC_LC -> "AAC-LC"
    AudioFormat.ENCODING_AAC_HE_V1 -> "HE-AAC"
    AudioFormat.ENCODING_AAC_HE_V2 -> "HE-AAC v2"
    AudioFormat.ENCODING_AAC_ELD -> "AAC-ELD"
    AudioFormat.ENCODING_AAC_XHE -> "xHE-AAC"
    AudioFormat.ENCODING_OPUS -> "Opus"
    AudioFormat.ENCODING_AC3 -> "AC-3"
    AudioFormat.ENCODING_E_AC3 -> "E-AC-3"
    AudioFormat.ENCODING_DTS -> "DTS"
    AudioFormat.ENCODING_DTS_HD -> "DTS-HD"
    AudioFormat.ENCODING_DOLBY_TRUEHD -> "TrueHD"
    AudioFormat.ENCODING_AC4 -> "AC-4"
    else -> ""
}

internal fun channelCountFromConfig(channelConfig: Int): Int =
    if (channelConfig > 0) Integer.bitCount(channelConfig) else 0
