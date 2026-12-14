package io.github.darkvolfi.dvscreator.core.imaging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class AudioDspTest {
    @Test
    fun stereo_mono_ortalamasi() {
        val m = AudioDsp.downmixToMono(floatArrayOf(1f, 0f, 0.5f, 0.5f, -1f, 1f), 2)
        assertEquals(listOf(0.5f, 0.5f, 0f), m.toList())
    }

    @Test
    fun resample_uzunluk_ve_deger() {
        val src = FloatArray(44100) { sin(2 * PI * 440 * it / 44100).toFloat() }
        val out = AudioDsp.resampleLinear(src, 44100, 48000)
        assertEquals(48000, out.size)
        for (i in listOf(100, 5000, 30000)) {
            val expect = sin(2 * PI * 440 * i / 48000).toFloat()
            assertEquals(expect, out[i], 0.02f)
        }
        assertEquals(src.size, AudioDsp.resampleLinear(src, 44100, 44100).size)
    }

    @Test
    fun normalize_rms_hedefine_gider() {
        val s = FloatArray(48000) { 0.05f * sin(2 * PI * 300 * it / 48000).toFloat() }
        AudioDsp.normalize(s)
        val rms = sqrt(s.sumOf { it.toDouble() * it } / s.size)
        assertEquals(0.1259, rms, 0.005)
        assertTrue(s.maxOf { abs(it) } <= 0.8914f)
    }

    @Test
    fun tepe_siniri_ve_sessizlik() {
        val spiky = FloatArray(1000) { if (it == 0) 0.8f else 0.01f }
        assertTrue(AudioDsp.normalizeGain(spiky) * 0.8f <= 0.8914f)
        assertEquals(1f, AudioDsp.normalizeGain(FloatArray(100)), 0f)
        assertTrue(AudioDsp.normalizeGain(FloatArray(100) { 0.001f }) <= 10f)
    }
}
