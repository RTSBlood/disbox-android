package io.github.rtsblood.disbox.util

import io.github.rtsblood.disbox.web.AcceptTypes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileNamesTest {
    @Test
    fun `names become safe single path segments`() {
        assertEquals("movie.mkv", FileNames.sanitize("movie.mkv"))
        assertEquals("_etc_passwd", FileNames.sanitize("/etc/passwd"))
        assertEquals("_.._x", FileNames.sanitize("\\..\\x"))
        assertEquals("a_b_c", FileNames.sanitize("a:b*c"))
        assertEquals("env", FileNames.sanitize("..env"))
        assertEquals("download", FileNames.sanitize("  "))
        assertEquals("download", FileNames.sanitize(null))
        assertEquals("tab_name", FileNames.sanitize("tab\u0000name"))
    }

    @Test
    fun `long names keep their extension`() {
        val name = FileNames.sanitize("a".repeat(500) + ".tar.gz")
        assertEquals(200, name.length)
        assertTrue(name.endsWith(".gz"))
    }

    @Test
    fun `mime types are normalized and inferred`() {
        assertEquals("video/x-matroska", MimeTypes.normalize("Video/X-Matroska; charset=binary"))
        assertNull(MimeTypes.normalize("*/*"))
        assertNull(MimeTypes.normalize("not a type"))
        val lookup = mapOf("png" to "image/png")::get
        assertEquals("image/png", MimeTypes.forFileName("a.PNG", null, lookup))
        assertEquals("image/png", MimeTypes.forFileName("a.png", MimeTypes.OCTET_STREAM, lookup))
        assertEquals("text/csv", MimeTypes.forFileName("a.png", "text/csv", lookup))
        assertEquals(MimeTypes.OCTET_STREAM, MimeTypes.forFileName("a.unknown", null, lookup))
    }

    @Test
    fun `accept attributes map to picker types`() {
        val lookup = mapOf("pdf" to "application/pdf")::get
        assertArrayEquals(arrayOf("*/*"), AcceptTypes.toMimeTypes(arrayOf(""), lookup))
        assertArrayEquals(arrayOf("*/*"), AcceptTypes.toMimeTypes(null, lookup))
        assertArrayEquals(arrayOf("image/*", "application/pdf"), AcceptTypes.toMimeTypes(arrayOf("image/*, .pdf", ".zzz"), lookup))
    }
}
