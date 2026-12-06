package com.niro.chat.ui.theme

import java.io.ByteArrayInputStream
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The two import paths that decide the palette and the typeface: a photo seed and a font file.
 * Both are pure functions over bytes and ints, so neither needs a device to be trusted.
 */
class ThemeImportValidationTest {

    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun `each successful font import has a new path and both versions keep their original bytes`() {
        val dir = temporary.newFolder()
        val firstBytes = padded(0x00, 0x01, 0x00, 0x00)
        val secondBytes = padded(0x4F, 0x54, 0x54, 0x4F)
        val first = CustomFont.install(dir, "Same name", { ByteArrayInputStream(firstBytes) }, { true })
            as CustomFont.Import.Loaded
        val second = CustomFont.install(dir, "Same name", { ByteArrayInputStream(secondBytes) }, { true })
            as CustomFont.Import.Loaded

        assertTrue(first.path != second.path)
        assertArrayEquals(firstBytes, java.io.File(first.path).readBytes())
        assertArrayEquals(secondBytes, java.io.File(second.path).readBytes())
        assertEquals(2, dir.listFiles()!!.size)
    }

    @Test
    fun `failed font validation or atomic publish leaves the previous install untouched`() {
        val dir = temporary.newFolder()
        val legacy = dir.resolve("custom-font.ttf").apply { writeBytes(padded(0x00, 0x01, 0x00, 0x00)) }
        val original = legacy.readBytes()
        val next = padded(0x4F, 0x54, 0x54, 0x4F)
        val corrupt = CustomFont.install(dir, null, { ByteArrayInputStream(next) }, { false })
        val unavailable = CustomFont.install(dir, null, { ByteArrayInputStream(next) }, { true }) { _, _ ->
            throw IOException("Atomic move failed")
        }
        val tooLarge = CustomFont.install(dir, null, { ByteArrayInputStream(ByteArray(CustomFont.MAX_BYTES + 1)) }, { true })

        assertEquals(CustomFont.Import.Rejected(CustomFont.Error.INVALID), corrupt)
        assertEquals(CustomFont.Import.Rejected(CustomFont.Error.INSTALL_FAILED), unavailable)
        assertEquals(CustomFont.Import.Rejected(CustomFont.Error.TOO_LARGE), tooLarge)
        assertArrayEquals(original, legacy.readBytes())
        assertEquals(listOf(legacy), dir.listFiles()!!.toList())
    }

    @Test
    fun `wallpaper colors are effective only when saved and supported`() {
        val unsupported = DynamicColorState.resolve(saved = true, sdk = 30)
        assertFalse(unsupported.supported)
        assertTrue(unsupported.saved)
        assertFalse(unsupported.effective)
        assertTrue(DynamicColorState.resolve(saved = true, sdk = 31).effective)
        assertFalse(DynamicColorState.resolve(saved = false, sdk = 31).effective)
    }

    // --- font header -------------------------------------------------------------------------

    private fun header(vararg bytes: Int): ByteArray = ByteArray(bytes.size) { bytes[it].toByte() }

    private fun padded(vararg prefix: Int): ByteArray = header(*prefix) + ByteArray(32)

    @Test
    fun `a TrueType version header is accepted`() {
        assertTrue(CustomFont.isSupported(padded(0x00, 0x01, 0x00, 0x00)))
    }

    @Test
    fun `an OpenType CFF header is accepted`() {
        assertTrue(CustomFont.isSupported(padded(0x4F, 0x54, 0x54, 0x4F))) // OTTO
    }

    @Test
    fun `an Apple true and a font collection are accepted`() {
        assertTrue(CustomFont.isSupported(padded(0x74, 0x72, 0x75, 0x65))) // true
        assertTrue(CustomFont.isSupported(padded(0x74, 0x74, 0x63, 0x66))) // ttcf
    }

    @Test
    fun `a random binary is refused before it is copied anywhere`() {
        assertFalse(CustomFont.isSupported(padded(0x89, 0x50, 0x4E, 0x47))) // PNG
        assertFalse(CustomFont.isSupported(padded(0x50, 0x4B, 0x03, 0x04))) // zip
        assertFalse(CustomFont.isSupported("not a font at all".toByteArray()))
    }

    @Test
    fun `too short and too large are both refused`() {
        assertFalse(CustomFont.isSupported(header(0x00, 0x01, 0x00, 0x00)))
        assertFalse(CustomFont.isSupported(padded(0x00, 0x01, 0x00, 0x00) + ByteArray(CustomFont.MAX_BYTES)))
    }

    @Test
    fun `a missing font path is the rollback to the shipped family`() {
        assertNull(CustomFont.family(null))
        assertNull(CustomFont.family(""))
        assertNull(CustomFont.family("C:/definitely/not/here.ttf"))
    }

    // --- photo seed --------------------------------------------------------------------------

    private fun argb(r: Int, g: Int, b: Int, a: Int = 0xFF): Int =
        (a shl 24) or (r shl 16) or (g shl 8) or b

    @Test
    fun `a blue object on a grey photo seeds blue`() {
        val pixels = IntArray(400) { argb(200, 200, 200) } + IntArray(200) { argb(20, 60, 200) }

        val seed = SeedExtractor.fromPixels(pixels)!!

        val blue = seed and 0xFF
        val red = (seed shr 16) and 0xFF
        assertTrue("expected a blue seed, got #${seed.toString(16)}", blue > red)
    }

    @Test
    fun `one saturated pixel does not outvote a thousand grey ones`() {
        val pixels = IntArray(1000) { argb(120, 118, 116) } + intArrayOf(argb(255, 0, 255))

        val seed = SeedExtractor.fromPixels(pixels)!!

        val red = (seed shr 16) and 0xFF
        val blue = seed and 0xFF
        assertTrue("a single magenta pixel must not win", red < 200 && blue < 200)
    }

    @Test
    fun `an empty or fully transparent image has no seed`() {
        assertNull(SeedExtractor.fromPixels(IntArray(0)))
        assertNull(SeedExtractor.fromPixels(IntArray(64) { argb(10, 20, 30, a = 0) }))
    }

    @Test
    fun `the returned seed is opaque`() {
        val seed = SeedExtractor.fromPixels(IntArray(16) { argb(1, 2, 3) })!!

        assertEquals(0xFF, (seed ushr 24) and 0xFF)
    }

    // --- shape and seed helpers --------------------------------------------------------------

    @Test
    fun `the three shape profiles are ordered crisp, balanced, soft`() {
        assertTrue(ShapeProfile.CRISP.scale < ShapeProfile.BALANCED.scale)
        assertTrue(ShapeProfile.SOFT.scale > ShapeProfile.BALANCED.scale)
        assertEquals(1f, ShapeProfile.BALANCED.scale)
    }

    @Test
    fun `mixing towards the far colour moves luminance the expected way`() {
        val white = androidx.compose.ui.graphics.Color.White
        val black = androidx.compose.ui.graphics.Color.Black
        val mixed = NiroPalettes.mix(white, black, 0.5f)

        assertTrue(mixed.red < white.red)
        assertEquals(0.5f, mixed.red, 0.01f)
    }
}
