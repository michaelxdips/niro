package com.niro.tool.builtin

import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.ToolRegistry
import java.io.File
import java.util.zip.ZipFile
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave6OfficeAndDataToolsTest {

    @Test
    fun officeCreateProducesValidDocxAndFormulaXlsxInsideSandboxAndRejectsTraversal() = runBlocking {
        val tempRoot = createTempDirectory("niro-office-test").toFile()
        try {
            val sandbox = Sandbox.under(tempRoot)
            val registry = ToolRegistry()
            OfficeAndDataTools.register(registry, sandbox)

            val officeTool = registry.get("office_create")!!
            assertEquals(ToolEffect.MUTATING, officeTool.effect)

            val docxRes = officeTool.execute(
                """{"format":"docx","path":"docs/report.docx","title":"Audit Summary","paragraphs":["All systems verified","Ready for release"]}""",
            )
            assertTrue(docxRes is ToolResult.Success)
            val docxFile = File(sandbox.root, "docs/report.docx")
            assertTrue(docxFile.isFile)
            ZipFile(docxFile).use { zip ->
                val names = zip.entries().asSequence().map { it.name }.toSet()
                assertTrue("[Content_Types].xml" in names)
                assertTrue("_rels/.rels" in names)
                assertTrue("word/document.xml" in names)
                val docXml = zip.getInputStream(zip.getEntry("word/document.xml")).bufferedReader().readText()
                assertTrue(docXml.contains("Audit Summary"))
                assertTrue(docXml.contains("Ready for release"))
            }

            val xlsxRes = officeTool.execute(
                """{"format":"xlsx","path":"sheets/budget.xlsx","sheets":[{"name":"Summary","rows":[["Item","Cost"],["Cloud","=10+20"],["Total","=SUM(B2:B2)"]]},{"name":"Notes","rows":[["Author","Niro"]]}]}""",
            )
            assertTrue(xlsxRes is ToolResult.Success)
            val xlsxFile = File(sandbox.root, "sheets/budget.xlsx")
            assertTrue(xlsxFile.isFile)
            ZipFile(xlsxFile).use { zip ->
                val names = zip.entries().asSequence().map { it.name }.toSet()
                assertTrue("xl/workbook.xml" in names)
                assertTrue("xl/worksheets/sheet1.xml" in names)
                assertTrue("xl/worksheets/sheet2.xml" in names)
                val sheet1Xml = zip.getInputStream(zip.getEntry("xl/worksheets/sheet1.xml")).bufferedReader().readText()
                assertTrue(sheet1Xml.contains("<f>SUM(B2:B2)</f>"))
                assertTrue(sheet1Xml.contains("Cloud"))
            }

            val traversal = officeTool.execute(
                """{"format":"docx","path":"../escape.docx","title":"Bad","paragraphs":["Nope"]}""",
            )
            assertTrue(traversal is ToolResult.Failure)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun dataAnalyzeFiltersGroupsAggregatesAndLogsReproducibleTransformations() = runBlocking {
        val tempRoot = createTempDirectory("niro-data-analyze-test").toFile()
        try {
            val sandbox = Sandbox.under(tempRoot)
            File(sandbox.root, "sales.csv").writeText(
                "region,category,amount\n" +
                    "APAC,cloud,100\n" +
                    "APAC,cloud,50\n" +
                    "EU,cloud,80\n" +
                    "EU,voice,40\n",
                Charsets.UTF_8,
            )

            val registry = ToolRegistry()
            OfficeAndDataTools.register(registry, sandbox)
            val dataTool = registry.get("data_analyze")!!

            val res = dataTool.execute(
                """{"path":"sales.csv","filter_column":"category","filter_equals":"cloud","group_by":"region","value_column":"amount","export_path":"cloud_summary.csv"}""",
            )
            assertTrue(res is ToolResult.Success)
            val output = (res as ToolResult.Success).content
            assertTrue(output.contains("APAC"))
            assertTrue(output.contains("150"))
            assertTrue(output.contains("EU"))
            assertTrue(output.contains("80"))
            assertTrue(output.contains("transformations"))

            val exported = File(sandbox.root, "cloud_summary.csv").readText(Charsets.UTF_8)
            assertTrue(exported.contains("APAC,2,150.0,75.0"))
            assertTrue(exported.contains("EU,1,80.0,80.0"))
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
