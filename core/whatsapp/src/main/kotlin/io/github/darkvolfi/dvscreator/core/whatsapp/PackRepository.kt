package io.github.darkvolfi.dvscreator.core.whatsapp

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import io.github.darkvolfi.dvscreator.core.imaging.CreatedSticker
import io.github.darkvolfi.dvscreator.core.imaging.StickerFactory
import io.github.darkvolfi.dvscreator.core.imaging.StickerSound
import io.github.darkvolfi.dvscreator.core.model.EditRecipe
import io.github.darkvolfi.dvscreator.core.segmentation.PhotoBackgroundRemover
import io.github.darkvolfi.dvscreator.core.segmentation.VideoBackgroundRemover
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Kullanıcının sticker paketleri. Tüm değişiklikler diske yazılır ve [packs] akışında yayınlanır.
 *
 * - Tüm paketler hareketli pakettir (agents/06 — S8, maksimum kalite modu).
 * - Seçilen kaynak dosya `sources/` altına kopyalanır (tahribatsız düzenleme için).
 * - Her içerik değişikliğinde `imageDataVersion` artırılır (yoksa WhatsApp önbellekten eskiyi gösterir).
 */
class PackRepository(context: Context) {
    private val appContext = context.applicationContext
    /** Kullanıcıya gösterilen mesajlar için; her seferinde okunur ki uygulama dili değişince güncel olsun. */
    private val res get() = appContext.resources
    private val store = PackStore(appContext)
    private val sourcesDir = File(appContext.filesDir, "sources").apply { mkdirs() }
    private val mutex = Mutex()
    private val _packs = MutableStateFlow(store.packs())
    val packs: StateFlow<List<PackManifest>> = _packs.asStateFlow()

    fun store(): PackStore = store

    suspend fun createPack(name: String): PackManifest = edit { newPack(name) }

    private fun newPack(name: String): PackManifest {
        val pack = PackManifest(
            identifier = "wsc_" + UUID.randomUUID().toString().replace("-", "").take(12),
            name = name.trim().take(WhatsAppLimits.MAX_TEXT_LENGTH),
            publisher = DEFAULT_PUBLISHER,
            trayImageFile = TRAY_FILE,
            animated = true,
            stickers = emptyList(),
            createdAt = System.currentTimeMillis(),
        )
        store.saveManifest(pack)
        return pack
    }

    /**
     * [files] stickerlarını [toPack] paketine kopyalar; [move] ise kaynaktan kaldırır.
     * Boşalan hızlı paket silinir (hızlı sekmede boş kutu kalmasın).
     */
    suspend fun transfer(fromPack: String, files: List<String>, toPack: String, move: Boolean) = edit {
        transferLocked(fromPack, files, toPack, move)
    }

    /** Seçilen stickerların kopyasıyla yeni paket açar (WhatsApp'a ayrı paket olarak eklemek için). */
    suspend fun packFrom(fromPack: String, files: List<String>, name: String): PackManifest = edit {
        val pack = newPack(name)
        transferLocked(fromPack, files, pack.identifier, move = false)
        checkNotNull(store.pack(pack.identifier))
    }

    private fun transferLocked(fromPack: String, files: List<String>, toPack: String, move: Boolean) {
        val from = checkNotNull(store.pack(fromPack)) { res.getString(R.string.pack_not_found) }
        val to = checkNotNull(store.pack(toPack)) { res.getString(R.string.pack_not_found) }
        val entries = from.stickers.filter { it.imageFile in files }
        check(to.stickers.size + entries.size <= WhatsAppLimits.PACK_MAX_STICKERS) { res.getString(R.string.pack_full, WhatsAppLimits.PACK_MAX_STICKERS) }
        val added = entries.map { e ->
            val id = UUID.randomUUID().toString().replace("-", "").take(12)
            store.writeFile(toPack, "s_$id.webp", checkNotNull(store.readFile(fromPack, e.imageFile)) { res.getString(R.string.pack_not_found) })
            // Taşımada orijinal kaynak yeni pakete geçer; kopyada iki paket aynı dosyayı silmesin diye ayrı kopya
            val source = if (move) e.sourceFile else e.sourceFile?.let { name ->
                val src = File(sourcesDir, name)
                if (!src.isFile) null else "$id.${src.extension}".also { src.copyTo(File(sourcesDir, it)) }
            }
            val sound = e.soundFile?.let { store.readFile(fromPack, it) }?.let { bytes -> "s_$id.opus".also { store.writeFile(toPack, it, bytes) } }
            e.copy(imageFile = "s_$id.webp", sourceFile = source, soundFile = sound)
        }
        if (added.isEmpty()) return
        if (to.stickers.isEmpty()) store.readFile(toPack, added.first().imageFile)?.let { store.writeFile(toPack, TRAY_FILE, StickerFactory.trayIcon(it)) }
        store.saveManifest(to.copy(stickers = to.stickers + added, imageDataVersion = to.imageDataVersion + 1))
        if (move) dropLocked(from, entries.toSet(), deleteSources = false)
    }

    /**
     * Kaynağı uygulamaya kopyalar, stickerı üretir (videolarda 5-30 sn sürebilir) ve pakete ekler.
     * Üretim kilit DIŞINDA yapılır: uzun süren iş sırasında diğer düzenlemeler engellenmez.
     */
    suspend fun addSticker(
        packId: String,
        source: Uri,
        mimeType: String,
        recipe: EditRecipe = EditRecipe(),
        onProgress: (StickerFactory.Progress) -> Unit = {},
    ): CreatedSticker {
        val id = UUID.randomUUID().toString().replace("-", "").take(12)
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType) ?: "bin"
        val sourceFile = File(sourcesDir, "$id.$ext")
        // Paket dolu ya da silinmişse uzun üretime hiç başlama
        withContext(Dispatchers.IO) { checkRoom(packId) }
        try {
            withContext(Dispatchers.IO) {
                appContext.contentResolver.openInputStream(source)?.use { input -> sourceFile.outputStream().use { input.copyTo(it) } }
                    ?: error(res.getString(R.string.file_open_failed))
            }
            // Ses önce: kısa sürer, hata verirse uzun video işlemesi boşa gitmez
            val sound = encodeSound(Uri.fromFile(sourceFile), recipe)
            val created = produce(sourceFile, mimeType, recipe, onProgress)
            edit {
                val pack = checkRoom(packId)
                val fileName = "s_$id.webp"
                store.writeFile(packId, fileName, created.webp)
                val soundName = sound?.let { "s_$id.opus".also { name -> store.writeFile(packId, name, it) } }
                val updated = pack.copy(
                    stickers = pack.stickers + StickerEntry(fileName, listOf(DEFAULT_EMOJI), sourceFile = sourceFile.name, recipe = recipe, soundFile = soundName),
                    imageDataVersion = pack.imageDataVersion + 1,
                )
                if (pack.stickers.isEmpty()) store.writeFile(packId, TRAY_FILE, StickerFactory.trayIcon(created.webp))
                store.saveManifest(updated)
            }
            return created
        } catch (e: Throwable) {
            // Pakete girmeyen kaynağın kopyası kalmasın (üretim, "paket dolu" ya da yazma hatası)
            sourceFile.delete()
            throw e
        }
    }

    /**
     * Tarifteki sesi Opus/Ogg olarak üretir: videonun kendi sesi ([video], kesme aralığından) ya da seçilen ses dosyası.
     * Ses istenmediyse ya da cihaz desteklemiyorsa null. Ses istendi ama kaynakta ses yoksa hata (kullanıcı bilsin).
     */
    suspend fun encodeSound(video: Uri, recipe: EditRecipe): ByteArray? {
        val s = recipe.sound ?: return null
        if (!StickerSound.isSupported) return null
        val max = WhatsAppLimits.SOUND_MAX_DURATION_MS.toLong()
        val bytes = if (s.sourceUri == null) {
            val trim = recipe.trim
            StickerSound.encode(appContext, video, (trim?.startMs ?: 0).toLong(), minOf((trim?.durationMs ?: Int.MAX_VALUE).toLong(), max))
        } else {
            StickerSound.encode(appContext, Uri.parse(s.sourceUri), s.startMs.toLong(), minOf(s.durationMs.toLong(), max))
        }
        return checkNotNull(bytes) { res.getString(R.string.sound_none) }
    }

    /** Stickerın sesini kaldırır. */
    suspend fun removeSound(packId: String, imageFile: String) = edit {
        val pack = store.pack(packId) ?: return@edit
        val entry = pack.stickers.firstOrNull { it.imageFile == imageFile } ?: return@edit
        entry.soundFile?.let { store.deleteFile(packId, it) }
        val stickers = pack.stickers.map { if (it === entry) it.copy(soundFile = null, recipe = it.recipe.copy(sound = null)) else it }
        store.saveManifest(pack.copy(stickers = stickers, imageDataVersion = pack.imageDataVersion + 1))
    }

    /** Stickerın saklanan orijinal kaynağı ve MIME türü (yeniden düzenleme için); kaynak yoksa null. */
    fun sourceOf(entry: StickerEntry): Pair<File, String>? {
        val file = entry.sourceFile?.let { File(sourcesDir, it) }?.takeIf { it.isFile } ?: return null
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: return null
        return file to mime
    }

    /**
     * Stickerı saklanan kaynağından yeni tarifle yeniden üretir; yeri, adı ve emojileri korunur.
     * Ses değişmediyse eski ses dosyası kalır (seçilen ses dosyasına erişim izni zamanla düşebilir).
     */
    suspend fun replaceSticker(
        packId: String,
        imageFile: String,
        recipe: EditRecipe,
        onProgress: (StickerFactory.Progress) -> Unit = {},
    ): CreatedSticker {
        val missing = res.getString(R.string.file_open_failed)
        val entry = withContext(Dispatchers.IO) { store.pack(packId)?.stickers?.firstOrNull { it.imageFile == imageFile } } ?: error(missing)
        val (source, mime) = sourceOf(entry) ?: error(missing)
        val keepSound = entry.soundFile != null && recipe.sound == entry.recipe.sound &&
            (recipe.sound?.sourceUri != null || recipe.trim == entry.recipe.trim)
        val sound = if (keepSound) null else encodeSound(Uri.fromFile(source), recipe)
        val created = produce(source, mime, recipe, onProgress)
        edit {
            val pack = store.pack(packId) ?: error(missing)
            val current = pack.stickers.firstOrNull { it.imageFile == imageFile } ?: error(missing)
            store.writeFile(packId, imageFile, created.webp)
            val soundName = when {
                keepSound -> current.soundFile
                sound != null -> "${imageFile.substringBeforeLast('.')}.opus".also { store.writeFile(packId, it, sound) }
                else -> null
            }
            current.soundFile?.takeIf { it != soundName }?.let { store.deleteFile(packId, it) }
            if (pack.stickers.first() === current) store.writeFile(packId, TRAY_FILE, StickerFactory.trayIcon(created.webp))
            val stickers = pack.stickers.map { if (it === current) it.copy(recipe = recipe, soundFile = soundName) else it }
            store.saveManifest(pack.copy(stickers = stickers, imageDataVersion = pack.imageDataVersion + 1))
        }
        return created
    }

    /** @return paket; yoksa ya da doluysa [IllegalStateException] (mesajı kullanıcıya gösterilir). */
    private fun checkRoom(packId: String): PackManifest {
        val pack = checkNotNull(store.pack(packId)) { res.getString(R.string.pack_not_found) }
        check(pack.stickers.size < WhatsAppLimits.PACK_MAX_STICKERS) { res.getString(R.string.pack_full, WhatsAppLimits.PACK_MAX_STICKERS) }
        return pack
    }

    /**
     * Pakete eklemeden tek sticker üretir (doğrudan sohbete göndermek için). Kaynak geçici olarak
     * önbelleğe kopyalanır, iş bitince silinir.
     */
    suspend fun createLoose(
        source: Uri,
        mimeType: String,
        recipe: EditRecipe = EditRecipe(),
        onProgress: (StickerFactory.Progress) -> Unit = {},
    ): CreatedSticker {
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType) ?: "bin"
        val sourceFile = File(appContext.cacheDir, "loose_source.$ext")
        withContext(Dispatchers.IO) {
            appContext.contentResolver.openInputStream(source)?.use { input -> sourceFile.outputStream().use { input.copyTo(it) } }
                ?: error(res.getString(R.string.file_open_failed))
        }
        return try {
            produce(sourceFile, mimeType, recipe, onProgress)
        } finally {
            sourceFile.delete()
        }
    }

    /** Tek stickerlık yeni paket açar ("[baseName] 1", "[baseName] 2"…); WhatsApp'a hemen eklenebilir. */
    suspend fun createQuickPack(
        webp: ByteArray, recipe: EditRecipe, baseName: String,
        emojis: List<String> = listOf(DEFAULT_EMOJI), animated: Boolean = true, sound: ByteArray? = null,
    ): PackManifest = edit {
        val n = store.packs().count { it.identifier.startsWith(QUICK_PREFIX) } + 1
        val id = UUID.randomUUID().toString().replace("-", "").take(12)
        val fileName = "s_$id.webp"
        val soundName = sound?.let { "s_$id.opus" }
        val pack = PackManifest(
            identifier = QUICK_PREFIX + UUID.randomUUID().toString().replace("-", "").take(8),
            name = "$baseName $n".take(WhatsAppLimits.MAX_TEXT_LENGTH),
            publisher = DEFAULT_PUBLISHER,
            trayImageFile = TRAY_FILE,
            animated = animated,
            stickers = listOf(StickerEntry(fileName, emojis, recipe = recipe, soundFile = soundName)),
            createdAt = System.currentTimeMillis(),
        )
        store.writeFile(pack.identifier, fileName, webp)
        if (sound != null && soundName != null) store.writeFile(pack.identifier, soundName, sound)
        store.writeFile(pack.identifier, TRAY_FILE, StickerFactory.trayIcon(webp))
        store.saveManifest(pack)
        pack
    }

    private suspend fun produce(sourceFile: File, mimeType: String, recipe: EditRecipe, onProgress: (StickerFactory.Progress) -> Unit): CreatedSticker =
        withContext(Dispatchers.Default) {
            // Model (~170 MB) yalnızca gerektiğinde açılır ve iş bitince bırakılır.
            // Videoda kare kare: cihaz destekliyorsa NNAPI de kullanılır (bkz. VideoBackgroundRemover)
            if (recipe.usesModel && StickerFactory.isAnimatedSource(mimeType)) VideoBackgroundRemover.open(appContext).use { remover ->
                StickerFactory.create(appContext, Uri.fromFile(sourceFile), mimeType, recipe, remover.matte(), onProgress)
            } else if (recipe.usesModel) PhotoBackgroundRemover.open(appContext).use { remover ->
                StickerFactory.create(appContext, Uri.fromFile(sourceFile), mimeType, recipe, remover.matte(), onProgress)
            } else StickerFactory.create(appContext, Uri.fromFile(sourceFile), mimeType, recipe, onProgress = onProgress)
        }

    /**
     * WhatsApp'ta alınmış stickerları pakete ekler (yeniden kodlamadan, bkz. [StickerImport]).
     * @return eklenen sayı ve reddedilenlerin nedenleri
     */
    suspend fun importReceived(
        packId: String,
        items: List<Pair<String, ByteArray>>,
        /** (işlenen, toplam, yeniden sıkıştırılan) — yeniden sıkıştırma sticker başına birkaç saniye sürer. */
        onProgress: (Int, Int, Int) -> Unit = { _, _, _ -> },
    ): ImportOutcome {
        val room = WhatsAppLimits.PACK_MAX_STICKERS - (checkNotNull(store.pack(packId)) { res.getString(R.string.pack_not_found) }.stickers.size)
        val rejected = mutableListOf<String>()
        val ready = mutableListOf<StickerImport.Result.Ok>()
        var reencoded = 0
        // Hazırlık (gerekirse yeniden sıkıştırma) kilit DIŞINDA: uzun sürebilir
        for ((i, item) in items.withIndex()) {
            val (name, bytes) = item
            onProgress(i, items.size, reencoded)
            if (ready.size >= room) { rejected += res.getString(R.string.import_reason_pack_full, name, WhatsAppLimits.PACK_MAX_STICKERS); continue }
            when (val r = StickerImport.prepare(bytes)) {
                is StickerImport.Result.Rejected -> rejected += res.getString(R.string.import_reason_item, name, r.reason.text(res))
                is StickerImport.Result.Ok -> ready += r
                is StickerImport.Result.NeedsReencode -> runCatching<StickerImport.Result.Ok> { withContext(Dispatchers.Default) { StickerImport.reencode(bytes) } }
                    .onSuccess { ready += it; reencoded++ }
                    .onFailure { e -> rejected += res.getString(R.string.import_reason_reencode_failed, name, r.reason.text(res), e.message.orEmpty()) }
            }
        }
        onProgress(items.size, items.size, reencoded)
        return edit {
            val pack = checkNotNull(store.pack(packId)) { res.getString(R.string.pack_not_found) }
            val fits = ready.take(WhatsAppLimits.PACK_MAX_STICKERS - pack.stickers.size)
            val added = fits.map { r ->
                val fileName = "s_" + UUID.randomUUID().toString().replace("-", "").take(12) + ".webp"
                store.writeFile(packId, fileName, r.webp)
                StickerEntry(fileName, r.emojis.ifEmpty { listOf(DEFAULT_EMOJI) })
            }
            if (added.isNotEmpty()) {
                if (pack.stickers.isEmpty()) store.writeFile(packId, TRAY_FILE, StickerFactory.trayIcon(fits.first().webp))
                store.saveManifest(pack.copy(stickers = pack.stickers + added, imageDataVersion = pack.imageDataVersion + 1))
            }
            ImportOutcome(added.size, reencoded.coerceAtMost(added.size), rejected)
        }
    }

    suspend fun removeSticker(packId: String, imageFile: String) = removeStickers(packId, listOf(imageFile))

    suspend fun removeStickers(packId: String, files: List<String>) = edit {
        val pack = store.pack(packId) ?: return@edit
        dropLocked(pack, pack.stickers.filter { it.imageFile in files }.toSet(), deleteSources = true)
    }

    private fun dropLocked(pack: PackManifest, entries: Set<StickerEntry>, deleteSources: Boolean) {
        if (entries.isEmpty()) return
        val packId = pack.identifier
        val remaining = pack.stickers - entries
        for (e in entries) {
            store.deleteFile(packId, e.imageFile)
            e.soundFile?.let { store.deleteFile(packId, it) }
            if (deleteSources) e.sourceFile?.let { File(sourcesDir, it).delete() }
        }
        if (remaining.isEmpty() && packId.startsWith(QUICK_PREFIX)) { store.deletePack(packId); return }
        // Simge ilk stickerdan üretilir; ilk sticker gittiyse yenisinden üret
        if (pack.stickers.first() in entries) {
            remaining.firstOrNull()?.let { store.readFile(packId, it.imageFile) }
                ?.let { store.writeFile(packId, TRAY_FILE, StickerFactory.trayIcon(it)) }
                ?: store.deleteFile(packId, TRAY_FILE)
        }
        store.saveManifest(pack.copy(stickers = remaining, imageDataVersion = pack.imageDataVersion + 1))
    }

    /** Stickerların sırasını değiştirir. Simge ilk stickerdan üretildiği için baştaki değişirse simge de yenilenir. */
    suspend fun reorder(packId: String, order: List<String>) = edit {
        val pack = store.pack(packId) ?: return@edit
        val byFile = pack.stickers.associateBy { it.imageFile }
        // Sürüklerken arada eklenen ya da silinen olabilir: listede olmayanlar sona
        val stickers = order.mapNotNull { byFile[it] } + pack.stickers.filter { it.imageFile !in order }
        if (stickers == pack.stickers) return@edit
        if (stickers.first() != pack.stickers.first()) {
            store.readFile(packId, stickers.first().imageFile)?.let { store.writeFile(packId, TRAY_FILE, StickerFactory.trayIcon(it)) }
        }
        store.saveManifest(pack.copy(stickers = stickers, imageDataVersion = pack.imageDataVersion + 1))
    }

    suspend fun setEmojis(packId: String, imageFile: String, emojis: List<String>) = edit {
        val pack = store.pack(packId) ?: return@edit
        val stickers = pack.stickers.map { if (it.imageFile == imageFile) it.copy(emojis = emojis.take(WhatsAppLimits.MAX_EMOJIS_PER_STICKER)) else it }
        store.saveManifest(pack.copy(stickers = stickers, imageDataVersion = pack.imageDataVersion + 1))
    }

    suspend fun rename(packId: String, name: String) = edit {
        val pack = store.pack(packId) ?: return@edit
        store.saveManifest(pack.copy(name = name.trim().take(WhatsAppLimits.MAX_TEXT_LENGTH)))
    }

    suspend fun deletePack(packId: String) = edit {
        store.pack(packId)?.stickers?.forEach { s -> s.sourceFile?.let { File(sourcesDir, it).delete() } }
        store.deletePack(packId)
    }

    fun validate(packId: String): List<String> =
        store.pack(packId)?.let { PackValidator.validate(it, store, res) } ?: listOf(res.getString(R.string.pack_not_found))

    fun stickerBytes(packId: String, imageFile: String): ByteArray? = store.readFile(packId, imageFile)

    private suspend fun <T> edit(block: () -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock { block().also { _packs.value = store.packs(); notifyWhatsApp() } }
    }

    /**
     * ContentProvider'ı dinleyenlere (WhatsApp) içeriğin değiştiğini bildirir. Tek başına yetmeyebilir:
     * WhatsApp yeni image_data_version'ı ne zaman okuyacağına kendisi karar veriyor (2026-10-10 gözlemi).
     */
    private fun notifyWhatsApp() {
        val authority = StickerContentProvider.authorityFor(appContext.packageName)
        appContext.contentResolver.notifyChange(Uri.parse("content://$authority/metadata"), null)
    }

    /** Tüm paketleri tek zip olarak [out]'a yazar (bkz. [PackBackup]). @return paket sayısı */
    suspend fun exportBackup(out: java.io.OutputStream): Int = edit {
        PackBackup.export(File(appContext.filesDir, PackBackup.PACKS_DIR), sourcesDir, out)
    }

    /** Yedeği mevcut paketlerin yanına ekler; hiçbir şey silinmez ya da ezilmez. @return eklenen paket sayısı */
    suspend fun importBackup(input: java.io.InputStream): Int = edit {
        PackBackup.import(input, File(appContext.filesDir, PackBackup.PACKS_DIR), sourcesDir, File(appContext.cacheDir, "backup_import"))
    }

    companion object {
        const val TRAY_FILE = "tray.png"
        const val DEFAULT_PUBLISHER = "DVScreator"
        const val DEFAULT_EMOJI = "😀"
        /** Hızlı (tek sticker) paketlerinin kimlik öneki. */
        const val QUICK_PREFIX = "wsc_quick_"
    }
}

/** İçe aktarma sonucu: eklenen sayı, bunlardan 500 KB'a sığdırmak için yeniden sıkıştırılanlar, atlananlar. */
class ImportOutcome(val added: Int, val reencoded: Int, val rejected: List<String>)
