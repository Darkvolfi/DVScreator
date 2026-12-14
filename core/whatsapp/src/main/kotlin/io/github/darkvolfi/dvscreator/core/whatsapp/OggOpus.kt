package io.github.darkvolfi.dvscreator.core.whatsapp

/**
 * Sticker sesinin WhatsApp'ın yaptığı biçimde kontrolü (örnek projedeki StickerPackValidator ile aynı mantık):
 * dosya "OggS" sayfasıyla başlar ve ilk paketi "OpusHead"; süre = son sayfanın granül konumu − pre-skip, 48 kHz.
 */
object OggOpus {
    fun isOggOpus(bytes: ByteArray): Boolean = bytes.size >= 47 && bytes.startsWith(0, "OggS") && bytes.startsWith(28, "OpusHead")

    /** Süre (ms); okunamazsa null. */
    fun durationMs(bytes: ByteArray): Long? {
        if (!isOggOpus(bytes)) return null
        val preSkip = (bytes[28 + 10].toInt() and 0xFF) or ((bytes[28 + 11].toInt() and 0xFF) shl 8)
        // Son "OggS" sayfası: sondan geriye ara
        var i = bytes.size - 27
        while (i >= 0 && !bytes.startsWith(i, "OggS")) i--
        if (i < 0) return null
        var granule = 0L
        for (b in 7 downTo 0) granule = (granule shl 8) or (bytes[i + 6 + b].toLong() and 0xFF)
        if (granule <= preSkip) return null
        return (granule - preSkip) * 1000 / 48_000
    }

    private fun ByteArray.startsWith(offset: Int, ascii: String): Boolean =
        size >= offset + ascii.length && ascii.indices.all { this[offset + it] == ascii[it].code.toByte() }
}
