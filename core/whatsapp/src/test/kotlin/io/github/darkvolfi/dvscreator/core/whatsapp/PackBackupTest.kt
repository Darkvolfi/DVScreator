package io.github.darkvolfi.dvscreator.core.whatsapp

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PackBackupTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun manifest(id: String) = PackManifest(
        identifier = id, name = "Pack $id", publisher = "DVScreator", trayImageFile = "tray.png", animated = true,
        stickers = listOf(StickerEntry("s_a.webp", listOf("😀"), sourceFile = "src1.mp4")), createdAt = 1,
    )

    private fun writePack(root: File, sources: File, id: String) {
        val dir = File(root, id).apply { mkdirs() }
        File(dir, "pack.json").writeText(Json.encodeToString(PackManifest.serializer(), manifest(id)))
        File(dir, "tray.png").writeBytes(byteArrayOf(1, 2))
        File(dir, "s_a.webp").writeBytes(byteArrayOf(3, 4, 5))
        File(dir, "stray.txt").writeText("manifestte yok")
        sources.mkdirs()
        File(sources, "src1.mp4").writeBytes(byteArrayOf(9, 9))
    }

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z -> for ((n, c) in entries) { z.putNextEntry(ZipEntry(n)); z.write(c.toByteArray()); z.closeEntry() } }
        return bos.toByteArray()
    }

    @Test
    fun `girdi adlari yalniz izinli bicimde kabul edilir`() {
        assertEquals(listOf("wa_packs", "wsc_1", "pack.json"), PackBackup.parseEntry("wa_packs/wsc_1/pack.json"))
        assertEquals(listOf("sources", "a.mp4"), PackBackup.parseEntry("sources/a.mp4"))
        for (bad in listOf(
            "../evil", "wa_packs/../x", "wa_packs/x/../../y", "wa_packs/x/..", "wa_packs/./x", "sources/..", "sources/.",
            "/wa_packs/x/y", "wa_packs/x", "wa_packs/x/y/z", "sources/a/b", "other/x/y", "wa_packs/x/a b", "wa_packs/x\\y/z",
            "wa_packs//x", "sources/" + "a".repeat(129), "C:/x",
        )) assertNull(bad, PackBackup.parseEntry(bad))
    }

    @Test
    fun `disa aktar ve geri yukle - mevcut paket ezilmez, yeni kimlik verilir`() {
        val root = File(tmp.root, "wa_packs"); val sources = File(tmp.root, "sources")
        writePack(root, sources, "wsc_aaa"); writePack(root, sources, "wsc_quick_bbb")
        val out = ByteArrayOutputStream()
        assertEquals(2, PackBackup.export(root, sources, out))

        // Aynı cihaza geri yükle: kimlikler çakışır, yenileri üretilir; sources aynı ad zaten var
        val n = PackBackup.import(ByteArrayInputStream(out.toByteArray()), root, sources, File(tmp.root, "t"))
        assertEquals(2, n)
        val ids = root.listFiles()!!.map { it.name }.sorted()
        assertEquals(4, ids.size)
        assertTrue("wsc_aaa" in ids && "wsc_quick_bbb" in ids)
        val newIds = ids - setOf("wsc_aaa", "wsc_quick_bbb")
        assertEquals(1, newIds.count { it.startsWith("wsc_quick_") })
        assertEquals(1, newIds.count { it.startsWith("wsc_") && !it.startsWith("wsc_quick_") })
        for (id in newIds) {
            val m = Json.decodeFromString<PackManifest>(File(root, "$id/pack.json").readText())
            assertEquals(id, m.identifier)
            assertEquals(listOf<Byte>(3, 4, 5), File(root, "$id/s_a.webp").readBytes().toList())
            assertTrue(File(root, "$id/tray.png").isFile)
            assertFalse(File(root, "$id/stray.txt").exists())
        }
        assertEquals(1, sources.listFiles()!!.size)
        assertFalse(File(tmp.root, "t").exists())
    }

    @Test
    fun `bos cihaza geri yukleme kimligi ve kaynagi korur`() {
        val a = File(tmp.root, "a/wa_packs"); val sa = File(tmp.root, "a/sources")
        writePack(a, sa, "wsc_aaa")
        val out = ByteArrayOutputStream(); PackBackup.export(a, sa, out)
        val b = File(tmp.root, "b/wa_packs"); val sb = File(tmp.root, "b/sources")
        assertEquals(1, PackBackup.import(ByteArrayInputStream(out.toByteArray()), b, sb, File(tmp.root, "t2")))
        assertTrue(File(b, "wsc_aaa/pack.json").isFile)
        assertTrue(File(sb, "src1.mp4").isFile)
    }

    @Test
    fun `isaret dosyasi yoksa yedek sayilmaz`() {
        val root = File(tmp.root, "wa_packs")
        try {
            PackBackup.import(ByteArrayInputStream(zip("hello.txt" to "x")), root, File(tmp.root, "s"), File(tmp.root, "t"))
            fail()
        } catch (_: NotABackupException) {}
        assertTrue(root.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `kotu girdiler atlanir, yol gecisi disariya yazmaz`() {
        val root = File(tmp.root, "wa_packs"); val sources = File(tmp.root, "sources")
        val m = Json.encodeToString(PackManifest.serializer(), manifest("wsc_x"))
        val data = zip(
            "backup.json" to """{"app":"DVScreator","format":1}""",
            "../../evil.txt" to "x",
            "wa_packs/../../evil2.txt" to "x",
            "wa_packs/wsc_x/pack.json" to m,
            "wa_packs/wsc_x/tray.png" to "t",
            "wa_packs/wsc_x/s_a.webp" to "w",
            "wa_packs/wsc_bozuk/pack.json" to "{bozuk",
        )
        assertEquals(1, PackBackup.import(ByteArrayInputStream(data), root, sources, File(tmp.root, "t")))
        assertEquals(listOf("wsc_x"), root.listFiles()!!.map { it.name })
        assertFalse(File(tmp.root, "evil.txt").exists())
        assertFalse(File(tmp.root.parentFile, "evil.txt").exists())
        // kaynak dosyası zipte yoktu: manifestte bağlantı temizlenir
        assertNull(Json.decodeFromString<PackManifest>(File(root, "wsc_x/pack.json").readText()).stickers.single().sourceFile)
    }
}
