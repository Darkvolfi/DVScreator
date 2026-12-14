package io.github.darkvolfi.dvscreator.core.whatsapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class OggOpusTest {
    /** En küçük Ogg Opus: OpusHead sayfası + son sayfa (verilen granül konumuyla). */
    private fun ogg(preSkip: Int, lastGranule: Long): ByteArray {
        fun page(granule: Long, body: ByteArray): ByteArray {
            val h = ByteArray(27 + 1)
            "OggS".forEachIndexed { i, c -> h[i] = c.code.toByte() }
            for (b in 0..7) h[6 + b] = (granule shr (8 * b)).toByte()
            h[26] = 1
            h[27] = body.size.toByte()
            return h + body
        }
        val head = ByteArray(19).also { b ->
            "OpusHead".forEachIndexed { i, c -> b[i] = c.code.toByte() }
            b[8] = 1; b[9] = 1
            b[10] = (preSkip and 0xFF).toByte(); b[11] = (preSkip shr 8).toByte()
        }
        return page(0, head) + page(0, ByteArray(10)) + page(lastGranule, ByteArray(20))
    }

    @Test fun durationSubtractsPreSkip() {
        // 3 sn = 144000 örnek @48 kHz, pre-skip 312
        assertEquals(3000L, OggOpus.durationMs(ogg(312, 144_000L + 312)))
    }

    @Test fun rejectsNonOgg() {
        assertFalse(OggOpus.isOggOpus(ByteArray(100)))
        assertNull(OggOpus.durationMs("RIFF....WAVE".toByteArray() + ByteArray(60)))
    }

    @Test fun zeroLengthIsNull() {
        assertNull(OggOpus.durationMs(ogg(312, 312)))
    }
}
