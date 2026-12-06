package com.niro.chat.lan

import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocketFactory

/**
 * A minimal X.509 v3 self-signed certificate, built with DER rather than a new dependency.
 *
 * `androidx` ships no certificate builder and the Gradle cache has no BouncyCastle, so the very small
 * subset X.509 needs for a server certificate is encoded here: version, serial, signature algorithm,
 * issuer, validity, subject, public key and two extensions (subjectAltName, basicConstraints).
 *
 * It is a *self-signed* certificate on purpose: the LAN server is opt-in, ephemeral and personal, and
 * pinning it would require shipping a private key, which is worse than the browser warning.
 */
object SelfSignedCertificate {

    private val signatureAlgorithmOid = intArrayOf(1, 2, 840, 113549, 1, 1, 11) // sha256WithRSAEncryption
    private val commonNameOid = intArrayOf(2, 5, 4, 3)
    private val subjectAltNameOid = intArrayOf(2, 5, 29, 17)
    private val basicConstraintsOid = intArrayOf(2, 5, 29, 19)

    fun generate(
        commonName: String,
        notBeforeMs: Long,
        notAfterMs: Long,
        keyPair: KeyPair,
        sanHostNames: List<String> = emptyList(),
        sanIpAddresses: List<String> = emptyList(),
    ): X509Certificate {
        require(notAfterMs > notBeforeMs) { "certificate validity must end after it starts" }
        val name = name(commonName)
        val algorithm = sequence(oid(*signatureAlgorithmOid), tlv(0x05, ByteArray(0)))
        val tbs = sequence(
            tlv(0xA0, tlv(0x02, byteArrayOf(2))), // [0] EXPLICIT version 2 (v3)
            integer(serialNumber()),
            algorithm,
            name,
            sequence(utcTime(notBeforeMs), utcTime(notAfterMs)),
            name,
            keyPair.public.encoded,
            extensions(sanHostNames, sanIpAddresses),
        )
        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(keyPair.private)
        signer.update(tbs)
        val signature = signer.sign()
        val certificateDer = sequence(tbs, algorithm, tlv(0x03, byteArrayOf(0) + signature))
        return CertificateFactory.getInstance("X.509")
            .generateCertificate(certificateDer.inputStream()) as X509Certificate
    }

    fun newKeyPair(): KeyPair {
        val generator = KeyPairGenerator.getInstance("RSA")
        generator.initialize(2048)
        return generator.generateKeyPair()
    }

    // ------------------------------------------------------------------------------- extensions

    private fun extensions(hostNames: List<String>, ipAddresses: List<String>): ByteArray {
        val names = mutableListOf<ByteArray>()
        (listOf("localhost") + hostNames).distinct().forEach { host ->
            if (host.isNotBlank()) names += tlv(0x82, host.toByteArray(Charsets.US_ASCII))
        }
        (listOf("127.0.0.1") + ipAddresses).distinct().forEach { ip ->
            val bytes = runCatching { InetAddress.getByName(ip).address }.getOrNull() ?: return@forEach
            if (bytes.size == 4) names += tlv(0x87, bytes)
        }
        val subjectAltName = sequence(
            oid(*subjectAltNameOid),
            tlv(0x04, sequence(*names.toTypedArray())),
        )
        // basicConstraints: critical, cA = FALSE. Not security-relevant for a leaf, but a browser
        // and OpenSSL both look for it when deciding how to describe the certificate.
        val basicConstraints = sequence(
            oid(*basicConstraintsOid),
            tlv(0x01, byteArrayOf(0xFF.toByte())),
            tlv(0x04, sequence()),
        )
        return tlv(0xA3, sequence(subjectAltName, basicConstraints))
    }

    // ------------------------------------------------------------------------------------ ASN.1

    private fun name(commonName: String): ByteArray {
        val cn = tlv(0x0C, commonName.toByteArray(Charsets.UTF_8))
        val attribute = sequence(oid(*commonNameOid), cn)
        return sequence(tlv(0x31, attribute)) // SET OF AttributeTypeAndValue
    }

    private fun serialNumber(): ByteArray {
        val bytes = ByteArray(8).also { SecureRandom().nextBytes(it) }
        bytes[0] = (bytes[0].toInt() and 0x7F).toByte()
        if (bytes.all { it == 0.toByte() }) bytes[7] = 1
        return bytes
    }

    private fun integer(value: ByteArray): ByteArray {
        val normalized = when {
            value.isEmpty() -> byteArrayOf(0)
            value[0].toInt() and 0x80 != 0 -> byteArrayOf(0) + value
            else -> value
        }
        return tlv(0x02, normalized)
    }

    private fun utcTime(epochMs: Long): ByteArray {
        val format = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return tlv(0x17, format.format(Date(epochMs)).toByteArray(Charsets.US_ASCII))
    }

    private fun oid(vararg arcs: Int): ByteArray {
        require(arcs.size >= 2) { "an OID needs at least two arcs" }
        val body = ByteArrayOutputStream()
        body.write(arcs[0] * 40 + arcs[1])
        for (index in 2 until arcs.size) {
            var value = arcs[index]
            val chunk = mutableListOf(value and 0x7F)
            value = value shr 7
            while (value > 0) {
                chunk.add((value and 0x7F) or 0x80)
                value = value shr 7
            }
            chunk.asReversed().forEach { body.write(it) }
        }
        return tlv(0x06, body.toByteArray())
    }

    private fun sequence(vararg items: ByteArray): ByteArray = tlv(0x30, items.fold(ByteArray(0)) { acc, item -> acc + item })

    private fun tlv(tag: Int, body: ByteArray): ByteArray = byteArrayOf(tag.toByte()) + length(body.size) + body

    private fun length(size: Int): ByteArray = when {
        size < 0x80 -> byteArrayOf(size.toByte())
        size < 0x100 -> byteArrayOf(0x81.toByte(), size.toByte())
        size < 0x10000 -> byteArrayOf(0x82.toByte(), (size shr 8).toByte(), size.toByte())
        else -> byteArrayOf(0x83.toByte(), (size shr 16).toByte(), (size shr 8).toByte(), size.toByte())
    }
}

/**
 * A server context for [LanHttpsServer].
 *
 * The private key exists only in this object and never touches disk, so "the TLS key is a secret"
 * holds without a second storage mechanism: stop the server and the key is gone. A new certificate
 * is generated per start, which is why the settings screen shows the SHA-256 fingerprint.
 */
class LanTls private constructor(
    private val context: SSLContext,
    val certificate: X509Certificate,
) {

    fun serverSocketFactory(): SSLServerSocketFactory = context.serverSocketFactory

    fun fingerprintSha256(): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
        return digest.joinToString(":") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
    }

    companion object {
        fun create(
            commonName: String = "Niro Local",
            sanHostNames: List<String> = emptyList(),
            sanIpAddresses: List<String> = emptyList(),
            validDays: Long = 30,
            clock: () -> Long = System::currentTimeMillis,
        ): LanTls {
            val keyPair = SelfSignedCertificate.newKeyPair()
            val now = clock()
            val certificate = SelfSignedCertificate.generate(
                commonName = commonName,
                notBeforeMs = now - 60_000,
                notAfterMs = now + validDays * 24L * 60L * 60L * 1_000L,
                keyPair = keyPair,
                sanHostNames = sanHostNames,
                sanIpAddresses = sanIpAddresses,
            )
            val password = ByteArray(32).also { SecureRandom().nextBytes(it) }
                .joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xFF) }
                .toCharArray()
            val keyStore = KeyStore.getInstance("PKCS12")
            keyStore.load(null, null)
            keyStore.setKeyEntry("lan", keyPair.private, password, arrayOf(certificate))
            val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            managers.init(keyStore, password)
            val context = SSLContext.getInstance("TLS")
            context.init(managers.keyManagers, null, SecureRandom())
            password.fill('\u0000')
            return LanTls(context, certificate)
        }
    }
}
