package com.niro.chat

import com.niro.chat.data.ProviderCatalog
import com.niro.core.contracts.StructuredOutputSchema
import com.niro.core.tools.StructuredOutputValidator
import com.niro.core.tools.StructuredValidationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave6CatalogAndStructuredValidatorTest {

    @Test
    fun builtInCatalogIncludesImplementedMiniMaxPreset() {
        val minimax = ProviderCatalog.builtIns.firstOrNull { it.id == "minimax" }
        assertNotNull(minimax)
        assertEquals("https://api.minimax.io/v1", minimax!!.defaultBaseUrl)
        assertTrue(minimax.implemented)
    }

    @Test
    fun structuredOutputValidatorRejectsMalformedAndSupportsBoundedSingleRetry() {
        val schemaJson = """{"type":"object","properties":{"title":{"type":"string"},"count":{"type":"integer"}},"required":["title","count"]}"""
        val schema = StructuredOutputSchema("task_item", schemaJson, strict = true)

        val valid = StructuredOutputValidator.validate("""{"title":"Audit","count":3}""", schemaJson)
        assertTrue(valid is StructuredValidationResult.Valid)

        val wrongType = StructuredOutputValidator.validate("""{"title":"Audit","count":"three"}""", schemaJson)
        assertTrue(wrongType is StructuredValidationResult.Invalid)
        val errors = (wrongType as StructuredValidationResult.Invalid).errors
        assertTrue(errors.any { it.contains("count") })

        val retry0 = StructuredOutputValidator.buildBoundedRetryPrompt(schema, errors, attempt = 0, maxRetries = 1)
        assertNotNull(retry0)
        assertTrue(retry0!!.contains("count"))

        val exhausted = StructuredOutputValidator.buildBoundedRetryPrompt(schema, errors, attempt = 1, maxRetries = 1)
        assertNull(exhausted)
    }
}
