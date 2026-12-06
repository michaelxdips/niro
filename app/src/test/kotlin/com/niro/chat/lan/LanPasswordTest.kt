package com.niro.chat.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanPasswordTest {

    private val salt = ByteArray(16) { (it + 1).toByte() }

    @Test
    fun `hash verifies and the record never contains the password`() {
        val password = "correct horse battery".toCharArray()
        val record = LanPassword.hash(password)!!
        assertTrue(record.startsWith("pbkdf2-sha256\$"))
        assertFalse(record.contains("correct horse battery"))
        assertTrue(LanPassword.verify("correct horse battery".toCharArray(), record))
        assertTrue(LanPassword.isUsableRecord(record))
    }

    @Test
    fun `wrong password is refused`() {
        val record = LanPassword.hash("correct horse battery".toCharArray())!!
        assertFalse(LanPassword.verify("correct horse batterY".toCharArray(), record))
        assertFalse(LanPassword.verify("".toCharArray(), record))
    }

    @Test
    fun `a fresh hash uses a new salt`() {
        val password = "correct horse battery".toCharArray()
        assertNotEquals(LanPassword.hash(password), LanPassword.hash(password))
    }

    @Test
    fun `weak passwords are refused before hashing`() {
        assertNull(LanPassword.hash("short".toCharArray()))
        assertEquals(PasswordProblem.TOO_SHORT, LanPassword.validate("short".toCharArray()))
        assertEquals(PasswordProblem.EMPTY, LanPassword.validate(CharArray(0)))
        assertEquals(PasswordProblem.TOO_COMMON, LanPassword.validate("password1234".toCharArray()))
        assertEquals(PasswordProblem.TOO_LONG, LanPassword.validate(CharArray(2_000) { 'a' }))
    }

    @Test
    fun `malformed records are a refusal not a crash`() {
        assertFalse(LanPassword.verify("correct horse battery".toCharArray(), null))
        assertFalse(LanPassword.verify("correct horse battery".toCharArray(), "plaintext"))
        assertFalse(LanPassword.verify("correct horse battery".toCharArray(), "pbkdf2-sha256\$abc\$zz\$zz"))
        assertFalse(LanPassword.verify("correct horse battery".toCharArray(), "md5\$1\$zz\$zz"))
        assertFalse(LanPassword.isUsableRecord("pbkdf2-sha256\$0\$aa\$bb"))
    }

    @Test
    fun `fixed salt derivation is reproducible`() {
        val first = LanPassword.hashWithSalt("correct horse battery".toCharArray(), salt, iterations = 1_000)
        val second = LanPassword.hashWithSalt("correct horse battery".toCharArray(), salt, iterations = 1_000)
        assertEquals(first, second)
        assertTrue(LanPassword.verify("correct horse battery".toCharArray(), first))
    }
}
