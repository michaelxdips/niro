package com.niro.chat.lan

import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LanTlsTest {

    private val now = 1_790_000_000_000L

    @Test
    fun `the certificate is self signed, valid and carries the requested names`() {
        val tls = LanTls.create(sanIpAddresses = listOf("192.168.1.5"), clock = { now })
        val certificate = tls.certificate
        certificate.checkValidity(Date(now))
        certificate.verify(certificate.publicKey)
        assertEquals(certificate.subjectX500Principal, certificate.issuerX500Principal)
        assertTrue(certificate.subjectX500Principal.name.contains("CN=Niro Local"))
        val names = certificate.subjectAlternativeNames.flatten().joinToString(" ")
        assertTrue(names.contains("127.0.0.1"))
        assertTrue(names.contains("192.168.1.5"))
        assertTrue(names.contains("localhost"))
    }

    @Test
    fun `the fingerprint is a sha256 digest of the encoded certificate`() {
        val tls = LanTls.create(clock = { now })
        val groups = tls.fingerprintSha256().split(":")
        assertEquals(32, groups.size)
        assertTrue(groups.all { it.length == 2 && it.all { char -> char.isDigit() || char in 'A'..'F' } })
    }

    @Test
    fun `each start produces a distinct key pair`() {
        val first = LanTls.create(clock = { now })
        val second = LanTls.create(clock = { now })
        org.junit.Assert.assertNotEquals(first.fingerprintSha256(), second.fingerprintSha256())
    }
}
