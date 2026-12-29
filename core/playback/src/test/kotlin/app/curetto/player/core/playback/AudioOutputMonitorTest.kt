package app.curetto.player.core.playback

import android.media.AudioFormat
import app.curetto.player.core.model.AudioOutputInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioOutputMonitorTest {
    @Test
    fun `initializes audio output and clears on matching release`() {
        val monitor = AudioOutputMonitor()
        assertNull(monitor.audioOutput.value)

        monitor.onAudioTrackInitialized(
            encoding = AudioFormat.ENCODING_PCM_FLOAT,
            sampleRateHz = 96_000,
            channelConfig = AudioFormat.CHANNEL_OUT_STEREO,
            isOffload = false
        )
        assertEquals(
            AudioOutputInfo(
                encoding = "PCM 32-bit Float",
                sampleRateHz = 96_000,
                channelCount = 2,
                isOffload = false,
                isSleepingForOffload = false
            ),
            monitor.audioOutput.value
        )

        monitor.onAudioTrackReleased(
            encoding = AudioFormat.ENCODING_PCM_FLOAT,
            sampleRateHz = 96_000,
            channelConfig = AudioFormat.CHANNEL_OUT_STEREO,
            isOffload = false
        )
        assertNull(monitor.audioOutput.value)
    }

    @Test
    fun `ignores release from stale audio track config`() {
        val monitor = AudioOutputMonitor()

        monitor.onAudioTrackInitialized(
            encoding = AudioFormat.ENCODING_PCM_16BIT,
            sampleRateHz = 44_100,
            channelConfig = AudioFormat.CHANNEL_OUT_STEREO,
            isOffload = false
        )
        monitor.onAudioTrackInitialized(
            encoding = AudioFormat.ENCODING_PCM_FLOAT,
            sampleRateHz = 48_000,
            channelConfig = AudioFormat.CHANNEL_OUT_STEREO,
            isOffload = false
        )
        monitor.onAudioTrackReleased(
            encoding = AudioFormat.ENCODING_PCM_16BIT,
            sampleRateHz = 44_100,
            channelConfig = AudioFormat.CHANNEL_OUT_STEREO,
            isOffload = false
        )

        assertEquals(
            AudioOutputInfo(
                encoding = "PCM 32-bit Float",
                sampleRateHz = 48_000,
                channelCount = 2,
                isOffload = false,
                isSleepingForOffload = false
            ),
            monitor.audioOutput.value
        )
    }

    @Test
    fun `tracks offload sleep only when current output is offloaded`() {
        val monitor = AudioOutputMonitor()

        monitor.onSleepingForOffloadChanged(true)
        assertNull(monitor.audioOutput.value)

        monitor.onAudioTrackInitialized(
            encoding = AudioFormat.ENCODING_PCM_16BIT,
            sampleRateHz = 44_100,
            channelConfig = AudioFormat.CHANNEL_OUT_STEREO,
            isOffload = false
        )
        monitor.onSleepingForOffloadChanged(true)
        assertEquals(false, monitor.audioOutput.value?.isSleepingForOffload)

        monitor.onAudioTrackInitialized(
            encoding = AudioFormat.ENCODING_MP3,
            sampleRateHz = 44_100,
            channelConfig = AudioFormat.CHANNEL_OUT_STEREO,
            isOffload = true
        )
        assertEquals(false, monitor.audioOutput.value?.isSleepingForOffload)

        monitor.onSleepingForOffloadChanged(true)
        assertEquals(true, monitor.audioOutput.value?.isSleepingForOffload)

        monitor.onSleepingForOffloadChanged(false)
        assertEquals(false, monitor.audioOutput.value?.isSleepingForOffload)

        monitor.onSleepingForOffloadChanged(true)
        monitor.onAudioTrackInitialized(
            encoding = AudioFormat.ENCODING_MP3,
            sampleRateHz = 48_000,
            channelConfig = AudioFormat.CHANNEL_OUT_STEREO,
            isOffload = true
        )
        assertEquals(false, monitor.audioOutput.value?.isSleepingForOffload)
    }

    @Test
    fun `clear resets active state and allows subsequent stale release to be ignored`() {
        val monitor = AudioOutputMonitor()
        monitor.onAudioTrackInitialized(
            encoding = AudioFormat.ENCODING_AAC_LC,
            sampleRateHz = 48_000,
            channelConfig = AudioFormat.CHANNEL_OUT_STEREO,
            isOffload = true
        )
        monitor.onSleepingForOffloadChanged(true)

        monitor.clear()
        assertNull(monitor.audioOutput.value)

        monitor.onAudioTrackReleased(
            encoding = AudioFormat.ENCODING_AAC_LC,
            sampleRateHz = 48_000,
            channelConfig = AudioFormat.CHANNEL_OUT_STEREO,
            isOffload = true
        )
        assertNull(monitor.audioOutput.value)
    }

    @Test
    fun `formats known audio encodings and returns empty string for unknown`() {
        assertEquals("PCM 32-bit Float", formatAudioEncoding(AudioFormat.ENCODING_PCM_FLOAT))
        assertEquals("PCM 32-bit", formatAudioEncoding(AudioFormat.ENCODING_PCM_32BIT))
        assertEquals("PCM 24-bit", formatAudioEncoding(AudioFormat.ENCODING_PCM_24BIT_PACKED))
        assertEquals("PCM 16-bit", formatAudioEncoding(AudioFormat.ENCODING_PCM_16BIT))
        assertEquals("PCM 8-bit", formatAudioEncoding(AudioFormat.ENCODING_PCM_8BIT))
        assertEquals("MP3", formatAudioEncoding(AudioFormat.ENCODING_MP3))
        assertEquals("AAC-LC", formatAudioEncoding(AudioFormat.ENCODING_AAC_LC))
        assertEquals("HE-AAC", formatAudioEncoding(AudioFormat.ENCODING_AAC_HE_V1))
        assertEquals("HE-AAC v2", formatAudioEncoding(AudioFormat.ENCODING_AAC_HE_V2))
        assertEquals("AAC-ELD", formatAudioEncoding(AudioFormat.ENCODING_AAC_ELD))
        assertEquals("xHE-AAC", formatAudioEncoding(AudioFormat.ENCODING_AAC_XHE))
        assertEquals("Opus", formatAudioEncoding(AudioFormat.ENCODING_OPUS))
        assertEquals("AC-3", formatAudioEncoding(AudioFormat.ENCODING_AC3))
        assertEquals("E-AC-3", formatAudioEncoding(AudioFormat.ENCODING_E_AC3))
        assertEquals("DTS", formatAudioEncoding(AudioFormat.ENCODING_DTS))
        assertEquals("DTS-HD", formatAudioEncoding(AudioFormat.ENCODING_DTS_HD))
        assertEquals("TrueHD", formatAudioEncoding(AudioFormat.ENCODING_DOLBY_TRUEHD))
        assertEquals("AC-4", formatAudioEncoding(AudioFormat.ENCODING_AC4))
        assertEquals("", formatAudioEncoding(AudioFormat.ENCODING_INVALID))
        assertEquals("", formatAudioEncoding(999_999))
    }

    @Test
    fun `computes channel count from channel config bitmask`() {
        assertEquals(0, channelCountFromConfig(0))
        assertEquals(0, channelCountFromConfig(-1))
        assertEquals(1, channelCountFromConfig(AudioFormat.CHANNEL_OUT_MONO))
        assertEquals(2, channelCountFromConfig(AudioFormat.CHANNEL_OUT_STEREO))
        assertEquals(6, channelCountFromConfig(AudioFormat.CHANNEL_OUT_5POINT1))
    }
}
