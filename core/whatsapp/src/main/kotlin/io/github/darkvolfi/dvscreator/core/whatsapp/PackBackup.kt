package io.github.darkvolfi.dvscreator.core.whatsapp

import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Dosya DVScreator yedeği değil (işaret dosyası yok ya da biçim sürümü bilinmiyor). */
class NotABackupException : IOException("not a DVScreator backup")

/**
 * Tüm paketlerin tek zip dosyasına yedeği ve geri yüklenmesi. Android'e bağlı değil: klasörlerle çalışır.
 *
 * Zip biçimi: `backup.json` (işaret + biçim sürümü), `wa_packs/<id>/<dosya>`, `sources/<dosya>`.
 * Geri yükleme mevcut paketlere dokunmaz, yalnız yenilerini ekler.
 */
object PackBackup {
    const val PACKS_DIR = "wa_packs"
    const val SOURCES_DIR = "sources"
    const val MARKER = "backup.json"
    const val FORMAT = 1
    const val MAX_FILE_BYTES = 200L * 1024 * 1024
    const val MAX_TOTAL_BYTES = 2L * 1024 * 1024 * 1024
    const val MAX_ENTRIES = 50_000

    private const val MANIFEST = "pack.json"
    private val NAME_REGEX = Regex("[A-Za-z0-9_.-]{1,128}")
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    /** Zip girişlerinde ve manifestte kabul edilen tek bir ad parçası ("." ve ".." yol geçişi olduğu için reddedilir). */
    fun isSafeName(name: String): Boolean = NAME_REGEX.matches(name) && name != "." && name != ".."

    /** Geri yüklenecek zip girişinin adı geçerliyse parçalarını (`wa_packs`: [kimlik, dosya], `sources`: [dosya]) döner. */
    fun parseEntry(name: String): List<String>? {
        val parts = name.split('/')
        val ok = when (parts.firstOrNull()) {
            PACKS_DIR -> parts.size == 3
            SOURCES_DIR -> parts.size == 2
            else -> false
        }
        return if (ok && parts.drop(1).all(::isSafeName)) parts else null
    }

    /** @return yedeklenen paket sayısı */
    fun export(packsRoot: File, sourcesDir: File, out: OutputStream): Int {
        val zip = ZipOutputStream(out.buffered())
        zip.putNextEntry(ZipEntry(MARKER))
        zip.write("""{"app":"DVScreator","format":$FORMAT}""".toByteArray())
        zip.closeEntry()
        var count = 0
        val sourcesDone = HashSet<String>()
        for (dir in packsRoot.listFiles().orEmpty().filter { it.isDirectory && isSafeName(it.name) }.sortedBy { it.name }) {
            val manifest = readManifest(File(dir, MANIFEST)) ?: continue
            val files = (listOf(manifest.trayImageFile) + manifest.stickers.flatMap { listOfNotNull(it.imageFile, it.soundFile) }).distinct()
            addFile(zip, "$PACKS_DIR/${dir.name}/$MANIFEST", File(dir, MANIFEST))
            for (f in files) if (isSafeName(f)) addFile(zip, "$PACKS_DIR/${dir.name}/$f", File(dir, f))
            for (s in manifest.stickers.mapNotNull { it.sourceFile }) {
                if (isSafeName(s) && sourcesDone.add(s)) addFile(zip, "$SOURCES_DIR/$s", File(sourcesDir, s))
            }
            count++
        }
        zip.finish()
        zip.flush()
        return count
    }

    private fun addFile(zip: ZipOutputStream, entry: String, file: File) {
        if (!file.isFile) return
        zip.putNextEntry(ZipEntry(entry))
        file.inputStream().use { it.copyTo(zip) }
        zip.closeEntry()
    }

    /**
     * Yedeği geri yükler; mevcut paketlere ve kaynaklara dokunmaz.
     * @param tmpDir boş olması gerekmeyen geçici klasör; iş bitince (hata olsa da) silinir
     * @return eklenen paket sayısı
     * @throws NotABackupException dosya DVScreator yedeği değilse
     */
    fun import(input: InputStream, packsRoot: File, sourcesDir: File, tmpDir: File): Int {
        tmpDir.deleteRecursively()
        tmpDir.mkdirs()
        try {
            var isBackup = false
            var total = 0L
            var entries = 0
            ZipInputStream(input.buffered()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (++entries > MAX_ENTRIES) throw IOException("too many entries")
                    if (e.isDirectory) continue
                    if (e.name == MARKER) {
                        isBackup = readMarker(zip.readLimited(4096))
                        continue
                    }
                    val parts = parseEntry(e.name) ?: continue
                    val target = File(tmpDir, parts.joinToString("/"))
                    target.parentFile?.mkdirs()
                    total += target.outputStream().use { zip.copyLimited(it, minOf(MAX_FILE_BYTES, MAX_TOTAL_BYTES - total)) }
                }
            }
            if (!isBackup) throw NotABackupException()
            return restore(tmpDir, packsRoot, sourcesDir)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    private fun restore(tmpDir: File, packsRoot: File, sourcesDir: File): Int {
        packsRoot.mkdirs()
        sourcesDir.mkdirs()
        var added = 0
        for (dir in File(tmpDir, PACKS_DIR).listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }) {
            val manifest = readManifest(File(dir, MANIFEST)) ?: continue
            if (!isSafeName(manifest.trayImageFile) || manifest.stickers.any { !isSafeName(it.imageFile) || it.soundFile?.let(::isSafeName) == false }) continue
            // Dosyası eksik ses düşürülür (WhatsApp okunamayan ses yüzünden bütün paketi reddeder)
            val stickers = manifest.stickers.filter { File(dir, it.imageFile).isFile }
                .map { s -> if (s.soundFile != null && !File(dir, s.soundFile).isFile) s.copy(soundFile = null) else s }
            val hasTray = File(dir, manifest.trayImageFile).isFile
            if (stickers.isNotEmpty() && !hasTray) continue

            val id = freeIdentifier(dir.name, packsRoot)
            val target = File(packsRoot, id).apply { mkdirs() }
            for (f in (listOf(manifest.trayImageFile) + stickers.flatMap { listOfNotNull(it.imageFile, it.soundFile) }).distinct()) {
                val src = File(dir, f)
                if (src.isFile) src.copyTo(File(target, f), overwrite = true)
            }
            // Kaynaklar: aynı adlı dosya varsa aynı sayılır, yazılmaz
            val fixed = stickers.map { s ->
                val name = s.sourceFile?.takeIf { isSafeName(it) }
                val src = name?.let { File(tmpDir, "$SOURCES_DIR/$it") }
                when {
                    name == null -> s.copy(sourceFile = null)
                    File(sourcesDir, name).isFile -> s
                    src != null && src.isFile -> { src.copyTo(File(sourcesDir, name)); s }
                    else -> s.copy(sourceFile = null)
                }
            }
            // Manifest en son: yarım kalan paket hiç görünmesin
            val out = manifest.copy(identifier = id, stickers = fixed)
            val tmp = File(target, "$MANIFEST.tmp")
            tmp.writeText(json.encodeToString(PackManifest.serializer(), out))
            check(tmp.renameTo(File(target, MANIFEST)) || run { File(target, MANIFEST).delete(); tmp.renameTo(File(target, MANIFEST)) })
            added++
        }
        return added
    }

    /** Aynı kimlikte paket yoksa kimlik korunur; varsa aynı önekle (`wsc_quick_` / `wsc_`) yenisi üretilir. */
    private fun freeIdentifier(wanted: String, packsRoot: File): String {
        if (!File(packsRoot, wanted).exists()) return wanted
        val quick = PackRepository.QUICK_PREFIX
        val (prefix, len) = if (wanted.startsWith(quick)) quick to 8 else "wsc_" to 12
        while (true) {
            val id = prefix + UUID.randomUUID().toString().replace("-", "").take(len)
            if (!File(packsRoot, id).exists()) return id
        }
    }

    private fun readManifest(file: File): PackManifest? =
        file.takeIf { it.isFile }?.let { runCatching { json.decodeFromString<PackManifest>(it.readText()) }.getOrNull() }

    private fun readMarker(bytes: ByteArray): Boolean = runCatching {
        val o = json.parseToJsonElement(bytes.decodeToString()) as kotlinx.serialization.json.JsonObject
        (o["app"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "DVScreator" &&
            (o["format"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() == FORMAT
    }.getOrDefault(false)

    private fun InputStream.readLimited(max: Int): ByteArray {
        val buf = java.io.ByteArrayOutputStream()
        copyLimited(buf, max.toLong())
        return buf.toByteArray()
    }

    /** Akışla kopyalar; [limit] aşılırsa [IOException]. @return kopyalanan bayt */
    private fun InputStream.copyLimited(out: OutputStream, limit: Long): Long {
        val buf = ByteArray(64 * 1024)
        var n = 0L
        while (true) {
            val r = read(buf)
            if (r < 0) return n
            n += r
            if (n > limit) throw IOException("backup file too large")
            out.write(buf, 0, r)
        }
    }
}
