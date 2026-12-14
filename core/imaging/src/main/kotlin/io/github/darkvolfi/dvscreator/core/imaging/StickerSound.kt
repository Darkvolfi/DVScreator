package io.github.darkvolfi.dvscreator.core.imaging

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * WhatsApp sticker sesi: videonun/ses dosyasının bir aralığını mono, normalize, 48 kHz, ~32 kbps
 * Opus/Ogg (`.opus`) yapar. Çözme `MediaCodec`, kodlama `MediaCodec` (audio/opus), kapsülleme
 * kendi Ogg yazıcımız (MediaMuxer OGG çıktısını WhatsApp reddetti). Opus kodlayıcı Android 10 (API 29) ile geldi; daha eskide
 * [isSupported] false'tur ve [encode] null döner.
 */
object StickerSound {
    const val MAX_DURATION_MS = 10_000L

    private const val OUT_RATE = 48_000
    private const val OUT_BITRATE = 32_000
    private const val TIMEOUT_US = 10_000L
    private const val MAX_BYTES = 1_000_000

    /** Opus kodlayıcı var mı (Android 10 / API 29+). false ise ses özelliği gizlenir. */
    val isSupported: Boolean by lazy {
        Build.VERSION.SDK_INT >= 29 && runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                info.isEncoder && info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_AUDIO_OPUS, true) }
            }
        }.getOrDefault(false)
    }

    /** Kaynakta ses izi var mı (video ya da ses dosyası). */
    fun hasAudio(context: Context, source: Uri): Boolean = withExtractor(context, source) { ex ->
        findAudioTrack(ex) >= 0
    } ?: false

    /** Kaynağın ses izinin süresi (ms); ses izi yoksa null. */
    fun audioDurationMs(context: Context, source: Uri): Long? = withExtractor(context, source) { ex ->
        val i = findAudioTrack(ex)
        if (i < 0) null else {
            val f = ex.getTrackFormat(i)
            if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) / 1000 else null
        }
    }

    /**
     * [source]'un [startMs]'den başlayan en fazla [durationMs] (≤ MAX_DURATION_MS) parçasını mono, ses yüksekliği
     * normalize, 48 kHz, ~32 kbps Opus/Ogg yapar. Ses izi yoksa (ya da cihaz desteklemiyorsa) null.
     * Çıktı 1 MB'ı aşarsa null (10 sn / 32 kbps ≈ 40 KB olduğundan pratikte olmaz).
     */
    suspend fun encode(context: Context, source: Uri, startMs: Long, durationMs: Long): ByteArray? {
        if (!isSupported) return null
        val dur = durationMs.coerceIn(0L, MAX_DURATION_MS)
        if (dur == 0L) return null
        return withContext(Dispatchers.Default) {
            val pcm = decode(context, source, max(0L, startMs), dur) ?: return@withContext null
            AudioDsp.normalize(pcm)
            val bytes = encodeOpus(pcm) ?: return@withContext null
            if (bytes.size > MAX_BYTES) null else bytes
        }
    }

    private fun <T> withExtractor(context: Context, source: Uri, block: (MediaExtractor) -> T): T? {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(context, source, null)
            block(ex)
        } catch (e: Exception) {
            null
        } finally {
            ex.release()
        }
    }

    private fun findAudioTrack(ex: MediaExtractor): Int =
        (0 until ex.trackCount).firstOrNull {
            ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: -1

    /** Aralığı çözer; mono, 48 kHz, [-1,1] float PCM döner. Ses yoksa/boşsa null. */
    private suspend fun decode(context: Context, source: Uri, startMs: Long, durationMs: Long): FloatArray? {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(context, source, null)
            val track = findAudioTrack(ex)
            if (track < 0) return null
            ex.selectTrack(track)
            val inFormat = ex.getTrackFormat(track)
            val mime = inFormat.getString(MediaFormat.KEY_MIME) ?: return null
            ex.seekTo(startMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inFormat, null, null, 0)
            codec.start()

            var rate = inFormat.getIntOrDefault(MediaFormat.KEY_SAMPLE_RATE, OUT_RATE)
            var channels = inFormat.getIntOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 1)
            var encoding = android.media.AudioFormat.ENCODING_PCM_16BIT

            val startUs = startMs * 1000
            val wantMono = ArrayList<FloatArray>()
            var keptFrames = 0L
            var inputDone = false
            var outputDone = false
            val info = MediaCodec.BufferInfo()

            while (!outputDone) {
                currentCoroutineContext().ensureActive()
                if (!inputDone) {
                    val ii = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (ii >= 0) {
                        val buf = codec.getInputBuffer(ii)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = codec.outputFormat
                        rate = f.getIntOrDefault(MediaFormat.KEY_SAMPLE_RATE, rate)
                        channels = f.getIntOrDefault(MediaFormat.KEY_CHANNEL_COUNT, channels)
                        encoding = f.getIntOrDefault(MediaFormat.KEY_PCM_ENCODING, android.media.AudioFormat.ENCODING_PCM_16BIT)
                    }
                    oi >= 0 -> {
                        if (info.size > 0 && channels > 0) {
                            val out = codec.getOutputBuffer(oi)!!
                            out.position(info.offset)
                            out.limit(info.offset + info.size)
                            out.order(ByteOrder.nativeOrder())
                            val mono = if (encoding == android.media.AudioFormat.ENCODING_PCM_FLOAT) {
                                val fb = out.asFloatBuffer()
                                val arr = FloatArray(fb.remaining()); fb.get(arr)
                                AudioDsp.downmixToMono(arr, channels)
                            } else {
                                val sb = out.asShortBuffer()
                                val arr = FloatArray(sb.remaining()) { sb.get() / 32768f }
                                AudioDsp.downmixToMono(arr, channels)
                            }
                            // Başlangıçtan önceki örnekleri at
                            val skip = (((startUs - info.presentationTimeUs) * rate) / 1_000_000L)
                                .coerceIn(0L, mono.size.toLong()).toInt()
                            if (skip < mono.size) {
                                val need = (durationMs * rate / 1000) - keptFrames
                                val take = min((mono.size - skip).toLong(), need).toInt()
                                if (take > 0) {
                                    wantMono += mono.copyOfRange(skip, skip + take)
                                    keptFrames += take
                                }
                            }
                        }
                        codec.releaseOutputBuffer(oi, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        if (keptFrames >= durationMs * rate / 1000) outputDone = true
                    }
                }
            }
            if (keptFrames <= 0) return null
            val all = FloatArray(keptFrames.toInt())
            var p = 0
            for (c in wantMono) { c.copyInto(all, p); p += c.size }
            return AudioDsp.resampleLinear(all, rate, OUT_RATE)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            ex.release()
        }
    }

    /** Mono 48 kHz float PCM -> Opus/Ogg bayt dizisi (paketler kodlayıcıdan, Ogg sayfaları [OggOpusWriter]'dan). */
    private suspend fun encodeOpus(pcm: FloatArray): ByteArray? {
        var codec: MediaCodec? = null
        val packets = ArrayList<ByteArray>()
        var preSkip = 312
        try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, OUT_RATE, 1).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, OUT_BITRATE)
                setInteger(MediaFormat.KEY_PCM_ENCODING, android.media.AudioFormat.ENCODING_PCM_16BIT)
            }
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            // 20 ms'lik (960 örnek) kareye tamamla
            val frame = 960
            val total = ((pcm.size + frame - 1) / frame) * frame
            var pos = 0
            var inputDone = false
            var outputDone = false
            val info = MediaCodec.BufferInfo()

            while (!outputDone) {
                currentCoroutineContext().ensureActive()
                if (!inputDone) {
                    val ii = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (ii >= 0) {
                        val buf = codec.getInputBuffer(ii)!!
                        buf.clear()
                        buf.order(ByteOrder.nativeOrder())
                        val n = min(buf.capacity() / 2 / frame * frame, total - pos)
                        if (n <= 0) {
                            codec.queueInputBuffer(ii, 0, 0, pos * 1_000_000L / OUT_RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val sb = buf.asShortBuffer()
                            for (i in 0 until n) {
                                val s = if (pos + i < pcm.size) pcm[pos + i] else 0f
                                sb.put((s * 32767f).roundToInt().coerceIn(-32768, 32767).toShort())
                            }
                            codec.queueInputBuffer(ii, 0, n * 2, pos * 1_000_000L / OUT_RATE, 0)
                            pos += n
                        }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        // csd-1: kodlayıcı gecikmesi (ns, 8 bayt little-endian) = pre-skip
                        val c1 = codec.outputFormat.getByteBuffer("csd-1")
                        if (c1 != null && c1.remaining() >= 8) {
                            val ns = c1.duplicate().order(ByteOrder.LITTLE_ENDIAN).getLong()
                            if (ns in 1..100_000_000L) preSkip = (ns * OUT_RATE / 1_000_000_000L).toInt()
                        }
                    }
                    oi >= 0 -> {
                        val out = codec.getOutputBuffer(oi)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                            out.position(info.offset)
                            out.limit(info.offset + info.size)
                            packets += ByteArray(info.size).also { out.get(it) }
                        }
                        codec.releaseOutputBuffer(oi, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
            if (packets.isEmpty()) return null
            return OggOpusWriter.write(packets, preSkip, pcm.size.toLong())
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
        }
    }

    private fun MediaFormat.getIntOrDefault(key: String, def: Int): Int =
        if (containsKey(key)) getInteger(key) else def
}

/** Saf (Android'den bağımsız) ses işleme parçaları; JVM'de test edilir. */
internal object AudioDsp {
    private const val TARGET_RMS = 0.1259f      // ≈ -18 dBFS
    private const val PEAK_LIMIT = 0.8913f      // ≈ -1 dBFS
    private const val MAX_GAIN = 10f            // +20 dB; gürültüyü sınırsız yükseltme
    private const val SILENCE_RMS = 1e-4f       // ≈ -80 dBFS

    /** Aralıklı (interleaved) çok kanalı kanalların ortalamasıyla mono'ya indirir. */
    fun downmixToMono(interleaved: FloatArray, channels: Int): FloatArray {
        if (channels <= 1) return interleaved
        val frames = interleaved.size / channels
        return FloatArray(frames) { f ->
            var s = 0f
            val base = f * channels
            for (c in 0 until channels) s += interleaved[base + c]
            s / channels
        }
    }

    /** Doğrusal yeniden örnekleme (basit; sticker sesi için yeterli). */
    fun resampleLinear(input: FloatArray, fromRate: Int, toRate: Int): FloatArray {
        if (fromRate == toRate || input.isEmpty()) return input
        val outLen = (input.size.toLong() * toRate / fromRate).toInt()
        val step = fromRate.toDouble() / toRate
        return FloatArray(outLen) { i ->
            val x = i * step
            val i0 = x.toInt()
            val frac = (x - i0).toFloat()
            val a = input[min(i0, input.lastIndex)]
            val b = input[min(i0 + 1, input.lastIndex)]
            a + (b - a) * frac
        }
    }

    /** RMS'i ~-18 dBFS'e getirecek tek kazanç; tepe -1 dBFS'i ve kazanç +20 dB'yi aşmaz. Sessizse 1. */
    fun normalizeGain(samples: FloatArray): Float {
        if (samples.isEmpty()) return 1f
        var sum = 0.0
        var peak = 0f
        for (s in samples) { sum += s.toDouble() * s; peak = max(peak, abs(s)) }
        val rms = sqrt(sum / samples.size).toFloat()
        if (rms < SILENCE_RMS || peak <= 0f) return 1f
        return min(min(TARGET_RMS / rms, PEAK_LIMIT / peak), MAX_GAIN)
    }

    fun normalize(samples: FloatArray) {
        val g = normalizeGain(samples)
        if (g != 1f) for (i in samples.indices) samples[i] *= g
    }
}

/**
 * Küçük Ogg yazıcı (RFC 3533 + RFC 7845), tek mantıksal akış, mono Opus.
 * Sayfa 0: OpusHead (BOS) · sayfa 1: OpusTags · ses sayfaları (çok paketli) · son sayfa EOS.
 * Sayfa granülü = o sayfada biten son paketin bitiş örnek konumu (pre-skip dahil).
 */
internal object OggOpusWriter {
    private const val FRAME = 960                 // 20 ms @ 48 kHz
    private const val MAX_PACKETS_PER_PAGE = 50
    private const val MAX_BYTES_PER_PAGE = 4096

    private val crcTable = IntArray(256) { n ->
        var c = n shl 24
        repeat(8) { c = if (c < 0) (c shl 1) xor 0x04C11DB7 else c shl 1 }
        c
    }

    /** Ogg CRC-32: poliom 0x04C11DB7, ilk değer 0, yansıtmasız. */
    fun crc32(data: ByteArray): Int {
        var c = 0
        for (b in data) c = (c shl 8) xor crcTable[((c ushr 24) xor (b.toInt() and 0xFF)) and 0xFF]
        return c
    }

    /** [realSamples]: kodlanan gerçek örnek sayısı; son granül = preSkip + realSamples (paket sınırını aşmaz). */
    fun write(packets: List<ByteArray>, preSkip: Int, realSamples: Long, serial: Int = java.util.Random().nextInt()): ByteArray {
        val out = ByteArrayOutputStream()
        var seq = 0
        fun page(type: Int, granule: Long, pkts: List<ByteArray>) {
            val lacing = ArrayList<Int>()
            for (p in pkts) {
                var n = p.size
                while (n >= 255) { lacing += 255; n -= 255 }
                lacing += n                       // 255'in katıysa 0 segmenti de yazılır
            }
            val body = pkts.sumOf { it.size }
            val bb = java.nio.ByteBuffer.allocate(27 + lacing.size + body).order(ByteOrder.LITTLE_ENDIAN)
            bb.put("OggS".toByteArray(Charsets.ISO_8859_1)).put(0).put(type.toByte())
            bb.putLong(granule).putInt(serial).putInt(seq++).putInt(0).put(lacing.size.toByte())
            for (l in lacing) bb.put(l.toByte())
            for (p in pkts) bb.put(p)
            val arr = bb.array()
            java.nio.ByteBuffer.wrap(arr).order(ByteOrder.LITTLE_ENDIAN).putInt(22, crc32(arr))
            out.write(arr)
        }

        val head = java.nio.ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
            .put("OpusHead".toByteArray(Charsets.ISO_8859_1)).put(1).put(1).putShort(preSkip.toShort())
            .putInt(48_000).putShort(0).put(0).array()
        val vendor = "DVScreator".toByteArray(Charsets.ISO_8859_1)
        val tags = java.nio.ByteBuffer.allocate(8 + 4 + vendor.size + 4).order(ByteOrder.LITTLE_ENDIAN)
            .put("OpusTags".toByteArray(Charsets.ISO_8859_1)).putInt(vendor.size).put(vendor).putInt(0).array()
        page(0x02, 0, listOf(head))
        page(0x00, 0, listOf(tags))

        val finalGranule = minOf(preSkip + realSamples, packets.size.toLong() * FRAME)
        var i = 0
        while (i < packets.size) {
            val group = ArrayList<ByteArray>()
            var bytes = 0
            while (i < packets.size && group.size < MAX_PACKETS_PER_PAGE && bytes < MAX_BYTES_PER_PAGE) {
                group += packets[i]; bytes += packets[i].size; i++
            }
            val last = i >= packets.size
            val g = if (last) finalGranule else minOf(i.toLong() * FRAME, finalGranule)
            page(if (last) 0x04 else 0x00, g, group)
        }
        return out.toByteArray()
    }
}
