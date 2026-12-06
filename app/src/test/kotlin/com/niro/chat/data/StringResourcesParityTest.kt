package com.niro.chat.data

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * Verifies every `<string>` resource in `values/` has an exact counterpart in `values-in/`
 * with matching format placeholders, non-empty text, and zero em dashes.
 */
class StringResourcesParityTest {

    private val placeholderRegex = Regex("""%(?:\d+\$)?[sdfoxegc]""")

    @Test
    fun englishAndIndonesianStringsHaveIdenticalKeysAndPlaceholders() {
        val resRoot = findResDir()
        val enStrings = loadStrings(File(resRoot, "values"))
        val idStrings = loadStrings(File(resRoot, "values-in"))

        assertTrue("Expected non-empty English strings", enStrings.isNotEmpty())

        val missingInId = enStrings.keys - idStrings.keys
        val extraInId = idStrings.keys - enStrings.keys
        assertTrue("Missing in values-in: $missingInId", missingInId.isEmpty())
        assertTrue("Extra in values-in: $extraInId", extraInId.isEmpty())

        enStrings.forEach { (key, enValue) ->
            val idValue = idStrings.getValue(key)
            assertFalse("English string '$key' is blank", enValue.isBlank())
            assertFalse("Indonesian string '$key' is blank", idValue.isBlank())
            assertFalse("English string '$key' contains an em dash", '\u2014' in enValue)
            assertFalse("Indonesian string '$key' contains an em dash", '\u2014' in idValue)

            val enPlaceholders = placeholderRegex.findAll(enValue).map { it.value }.sorted().toList()
            val idPlaceholders = placeholderRegex.findAll(idValue).map { it.value }.sorted().toList()
            assertEquals(
                "Placeholder mismatch for '$key': EN='$enValue' vs ID='$idValue'",
                enPlaceholders,
                idPlaceholders,
            )
        }
    }

    private fun findResDir(): File {
        val start = File(System.getProperty("user.dir")).absoluteFile
        return checkNotNull(
            generateSequence(start) { it.parentFile }
                .map { File(it, "app/src/main/res") }
                .firstOrNull { it.isDirectory },
        ) { "Cannot find app/src/main/res from ${start.path}" }
    }

    private fun loadStrings(dir: File): Map<String, String> {
        val files = dir.listFiles { f -> f.isFile && f.name.startsWith("strings") && f.name.endsWith(".xml") }
            .orEmpty()
            .sortedBy { it.name }
        assertTrue("No strings XML files found in ${dir.path}", files.isNotEmpty())
        val result = LinkedHashMap<String, String>()
        val factory = DocumentBuilderFactory.newInstance()
        files.forEach { file ->
            val doc = factory.newDocumentBuilder().parse(file)
            val nodes = doc.getElementsByTagName("string")
            for (i in 0 until nodes.length) {
                val element = nodes.item(i) as Element
                val name = element.getAttribute("name")
                assertFalse("Duplicate string '$name' in ${dir.name}", result.containsKey(name))
                result[name] = element.textContent
            }
        }
        return result
    }
}
