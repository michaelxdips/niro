package com.niro.chat.ui.components

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageActionReachabilityTest {
    @Test
    fun everyUserTurnHasItsOwnActionHost() {
        val root = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .map { File(it, "app/src/main/kotlin/com/niro/chat/ui/components/MessageParts.kt") }
            .firstOrNull { it.isFile }
            ?: error("Cannot locate MessageParts.kt")
        val source = root.readText()
        val start = source.indexOf("private fun UserTurnBlock(")
        val end = source.indexOf("private fun TurnChrome(", start)
        assertTrue("User turn and chrome definitions must exist", start >= 0 && end > start)
        val userBlock = source.substring(start, end)
        assertTrue("Every user turn needs an action host", "TurnChrome(" in userBlock)
        assertFalse(
            "Consecutive user turns must not lose their actions",
            Regex("if\\s*\\(turn\\.startsAuthorRun\\)\\s*\\{\\s*TurnChrome\\(")
                .containsMatchIn(userBlock),
        )
    }

    @Test
    fun emptyAnswerDoesNotDuplicateItsRetryInTheMenu() {
        val root = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .map { File(it, "app/src/main/kotlin/com/niro/chat/ui/components/MessageParts.kt") }
            .firstOrNull { it.isFile }
            ?: error("Cannot locate MessageParts.kt")
        val source = root.readText()
        val start = source.indexOf("private fun AssistantTurnBlock(")
        val end = source.indexOf("private fun ChatRole.displayNameOf(", start)
        assertTrue("Assistant turn definition must exist", start >= 0 && end > start)
        val assistantBlock = source.substring(start, end)
        assertTrue(
            "Empty-answer retry must not be duplicated in the action menu",
            Regex("onRegenerate\\s*=\\s*if\\s*\\(turn\\.isEmptyAnswer\\)\\s*null\\s*else\\s*onRegenerate")
                .containsMatchIn(assistantBlock),
        )
    }
}
