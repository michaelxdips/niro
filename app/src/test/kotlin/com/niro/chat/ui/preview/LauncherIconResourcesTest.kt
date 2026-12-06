package com.niro.chat.ui.preview

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.w3c.dom.Element
import org.w3c.dom.Node

class LauncherIconResourcesTest {
    private val androidNs = "http://schemas.android.com/apk/res/android"
    private val main = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
        .map { File(it, "app/src/main") }
        .first { it.isDirectory }

    @Test
    fun launcherAndRoundIconUseAdaptiveLayersWithThemedMaskOnApi33() {
        val application = xml("AndroidManifest.xml").getElementsByTagName("application").item(0) as Element
        for ((attribute, resource) in listOf("icon" to "ic_launcher", "roundIcon" to "ic_launcher_round")) {
            assertEquals("@mipmap/$resource", application.getAttributeNS(androidNs, attribute))
            val base = xml("res/mipmap-anydpi-v26/$resource.xml")
            val themed = xml("res/mipmap-anydpi-v33/$resource.xml")
            assertEquals("adaptive-icon", base.tagName)
            assertEquals("adaptive-icon", themed.tagName)
            assertEquals("@color/niro_launcher_background", base.layer("background"))
            assertEquals(base.layer("background"), themed.layer("background"))
            assertEquals("@drawable/ic_niro_launcher_foreground", base.layer("foreground"))
            assertEquals(base.layer("foreground"), themed.layer("foreground"))
            assertEquals(base.layer("foreground"), themed.layer("monochrome"))
            assertNull(base.layer("monochrome"))
        }
    }

    private fun xml(path: String): Element = DocumentBuilderFactory.newInstance()
        .apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(File(main, path)).documentElement

    private fun Element.layer(name: String): String? {
        val child: Node? = getElementsByTagName(name).item(0)
        return (child as? Element)?.getAttributeNS(androidNs, "drawable")
    }
}
