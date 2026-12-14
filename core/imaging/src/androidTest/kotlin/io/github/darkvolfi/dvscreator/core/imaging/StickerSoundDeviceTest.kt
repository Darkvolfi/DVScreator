package io.github.darkvolfi.dvscreator.core.imaging

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.time.Duration.Companion.minutes

/** Sticker sesi kodlayıcısı: kendi ürettiği stereo 44.1 kHz AAC (m4a) sinüsünü Opus/Ogg yapar. `adb logcat -s WSC_SOUND` */
@RunWith(AndroidJUnit4::class)
class StickerSoundDeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun uc_ve_oniki_saniyelik_parca() = runTest(timeout = 5.minutes) {
        assumeTrue(StickerSound.isSupported)
        val src = makeSineAac(File(context.cacheDir, "sound_src.m4a"), seconds = 15)
        val uri = Uri.fromFile(src)
        assertTrue(StickerSound.hasAudio(context, uri))
        val d = StickerSound.audioDurationMs(context, uri)!!
        assertTrue("süre $d", d in 14_900..15_200)

        for ((start, req, expect) in listOf(Triple(2_000L, 3_000L, 3_000L), Triple(1_000L, 12_000L, 10_000L))) {
            val bytes = StickerSound.encode(context, uri, start, req)
            assertNotNull(bytes)
            bytes!!
            val head = String(bytes, 0, 4, Charsets.ISO_8859_1)
            assertEquals("OggS", head)
            assertTrue("OpusHead yok", String(bytes, Charsets.ISO_8859_1).contains("OpusHead"))
            assertTrue("boyut ${bytes.size}", bytes.size in 1..1_000_000)

            val pages = parsePages(bytes)
            assertTrue("sayfa ${pages.size}", pages.size >= 3)
            assertEquals("BOS", 0x02, pages.first().headerType)
            assertEquals("EOS", 0x04, pages.last().headerType)
            assertTrue(pages.drop(1).dropLast(1).all { it.headerType == 0 })
            assertEquals(0L, pages[0].granule)
            assertEquals(0L, pages[1].granule)
            assertTrue("OpusTags", String(pages[1].body, 0, 8, Charsets.ISO_8859_1) == "OpusTags")
            val hb = pages[0].body
            assertEquals("OpusHead", String(hb, 0, 8, Charsets.ISO_8859_1))
            val preSkip = (hb[10].toInt() and 0xFF) or ((hb[11].toInt() and 0xFF) shl 8)
            assertTrue("preSkip $preSkip", preSkip in 1..3840)
            assertTrue("ilk ses granülü", pages[2].granule >= preSkip)
            var prev = 0L
            var maxJump = 0L
            for (p in pages.drop(2)) {
                assertTrue("granül geri gitti: $prev -> ${p.granule}", p.granule > prev)
                maxJump = maxOf(maxJump, p.granule - prev)
                prev = p.granule
            }
            assertTrue("büyük granül sıçraması $maxJump", maxJump <= 48_000)
            val whatsappMs = (prev - preSkip) * 1000 / 48_000      // OggOpus.durationMs ile aynı formül
            assertTrue("granül süresi $whatsappMs beklenen $expect", kotlin.math.abs(whatsappMs - expect) <= 100)

            val f = File(context.cacheDir, "sound_out_$expect.opus").apply { writeBytes(bytes) }
            val ex = MediaExtractor().apply { setDataSource(f.absolutePath) }
            val fmt = ex.getTrackFormat(0)
            assertEquals(1, fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
            assertEquals("audio/opus", fmt.getString(MediaFormat.KEY_MIME))
            val outMs = fmt.getLong(MediaFormat.KEY_DURATION) / 1000
            Log.i("WSC_SOUND", "start=$start istenen=$req -> ${bytes.size} bayt, süre=$outMs ms, granülSüre=$whatsappMs ms, preSkip=$preSkip, sayfa=${pages.size}, sonGranül=$prev, maxSıçrama=$maxJump")
            assertTrue("süre $outMs beklenen $expect", kotlin.math.abs(outMs - expect) <= 100)
            ex.release()
            f.delete()
        }
        src.delete()
    }

    @Test
    fun ses_izi_olmayan_kaynak_null_doner() = runTest {
        val f = File(context.cacheDir, "not_audio.txt").apply { writeText("merhaba") }
        val uri = Uri.fromFile(f)
        assertTrue(!StickerSound.hasAudio(context, uri))
        assertNull(StickerSound.audioDurationMs(context, uri))
        assertNull(StickerSound.encode(context, uri, 0, 1000))
        f.delete()
    }

    private class OggPage(val granule: Long, val headerType: Int, val body: ByteArray)

    /** Sayfaları ayrıştırır; CRC-32, sıra numarası ve tek seri numarasını doğrular. */
    private fun parsePages(b: ByteArray): List<OggPage> {
        val out = ArrayList<OggPage>()
        var p = 0
        var serial: Int? = null
        while (p + 27 <= b.size) {
            assertEquals("OggS @$p", "OggS", String(b, p, 4, Charsets.ISO_8859_1))
            val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
            val type = b[p + 5].toInt() and 0xFF
            val granule = bb.getLong(p + 6)
            val ser = bb.getInt(p + 14)
            if (serial == null) serial = ser else assertEquals(serial, ser)
            assertEquals("sıra no", out.size, bb.getInt(p + 18))
            val crc = bb.getInt(p + 22)
            val segs = b[p + 26].toInt() and 0xFF
            var size = 0
            for (i in 0 until segs) size += b[p + 27 + i].toInt() and 0xFF
            val end = p + 27 + segs + size
            val copy = b.copyOfRange(p, end)
            ByteBuffer.wrap(copy).order(ByteOrder.LITTLE_ENDIAN).putInt(22, 0)
            assertEquals("CRC sayfa ${out.size}", crcOf(copy), crc)
            out += OggPage(granule, type, b.copyOfRange(p + 27 + segs, end))
            p = end
        }
        assertEquals(b.size, p)
        return out
    }

    private fun crcOf(data: ByteArray): Int {
        var c = 0
        for (x in data) {
            c = c xor ((x.toInt() and 0xFF) shl 24)
            repeat(8) { c = if (c < 0) (c shl 1) xor 0x04C11DB7 else c shl 1 }
        }
        return c
    }
    private fun makeSineAac(file: File, seconds: Int): File {
        val rate = 44100
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        var frames = 0L
        val total = rate.toLong() * seconds
        var inDone = false
        var outDone = false
        val info = MediaCodec.BufferInfo()
        try {
            while (!outDone) {
                if (!inDone) {
                    val ii = codec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val buf = codec.getInputBuffer(ii)!!.apply { clear(); order(ByteOrder.nativeOrder()) }
                        val n = minOf(buf.capacity() / 4L, total - frames).toInt()
                        val pts = frames * 1_000_000L / rate
                        if (n <= 0) {
                            codec.queueInputBuffer(ii, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true
                        } else {
                            val sb = buf.asShortBuffer()
                            for (i in 0 until n) {
                                val t = (frames + i).toDouble() / rate
                                sb.put((sin(2 * PI * 440 * t) * 9000).toInt().toShort())          // sol 440 Hz
                                sb.put((sin(2 * PI * 660 * t) * 9000).toInt().toShort())          // sağ 660 Hz
                            }
                            codec.queueInputBuffer(ii, 0, n * 4, pts, 0)
                            frames += n
                        }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { track = muxer.addTrack(codec.outputFormat); muxer.start() }
                    oi >= 0 -> {
                        val out = codec.getOutputBuffer(oi)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0) { out.position(info.offset); out.limit(info.offset + info.size); muxer.writeSampleData(track, out, info) }
                        codec.releaseOutputBuffer(oi, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                    }
                }
            }
        } finally {
            codec.stop(); codec.release(); muxer.stop(); muxer.release()
        }
        return file
    }
}
