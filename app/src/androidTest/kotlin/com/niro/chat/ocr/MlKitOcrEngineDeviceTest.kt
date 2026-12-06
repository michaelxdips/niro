package com.niro.chat.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.niro.core.contracts.ToolResult
import com.niro.tool.builtin.ImageOcrTool
import com.niro.tool.builtin.MlKitOcrEngine
import com.niro.tool.builtin.OcrOutcome
import com.niro.tool.builtin.Sandbox
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The real recogniser on the real device.
 *
 * The engine ships its model inside the APK, so this run proves three things a JVM test cannot: the
 * bundled model initialises without a Play Services download, a PNG decoded from the sandbox is
 * recognised, and `image_ocr` returns that text through its own tool path. The image is drawn here
 * rather than committed as an asset, so the expected text is unambiguous.
 */
@RunWith(AndroidJUnit4::class)
class MlKitOcrEngineDeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var base: File

    @Before
    fun freshDirectory() {
        base = File(context.cacheDir, "ocr-device-${System.currentTimeMillis()}").apply { mkdirs() }
    }

    @After
    fun removeDirectory() {
        base.deleteRecursively()
    }

    private fun drawDigits(directory: File, name: String): File {
        val bitmap = Bitmap.createBitmap(600, 240, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 160f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            canvas.drawText("42", 60f, 180f, paint)
            val file = File(directory, name)
            FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            return file
        } finally {
            bitmap.recycle()
        }
    }

    private fun assertContainsDigits(outcome: OcrOutcome) {
        assertTrue("the engine reported $outcome", outcome is OcrOutcome.Recognized)
        assertTrue(
            "recognised text was \"${(outcome as OcrOutcome.Recognized).text}\"",
            outcome.text.contains("42"),
        )
    }

    @Test
    fun theBundledRecogniserReadsTextFromAPng() {
        val file = drawDigits(base, "digits.png")

        assertContainsDigits(MlKitOcrEngine().recognize(file, "image/png"))
    }

    @Test
    fun imageOcrReturnsTheRecognisedText() = runBlocking {
        val sandbox = Sandbox.under(base)
        drawDigits(sandbox.root, "digits.png")
        val tool = ImageOcrTool(sandbox, MlKitOcrEngine())

        val result = tool.execute("""{"path":"digits.png"}""")

        assertTrue("the tool reported $result", result is ToolResult.Success)
        assertTrue(
            "tool output was \"${(result as ToolResult.Success).content}\"",
            result.content.contains("42"),
        )
    }
}
