package com.jarvis.home

import android.content.Context
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * This app's one and only "identity card" for talking to a TV over ADB.
 *
 * The very first time you pair with a TV, this generates a private key and a
 * matching self-signed certificate (like a signature nobody else can forge)
 * and saves them to this phone's private storage. The TV remembers that
 * certificate from then on, which is why you only have to enter the 6-digit
 * pairing code once per TV - after that, this same saved identity is what
 * lets the app reconnect without asking again.
 *
 * If this file ever gets deleted (app data cleared, app uninstalled), the
 * phone will need to be paired with the TV again, because as far as the TV
 * is concerned, a new identity is a different, unrecognised device.
 *
 * Three earlier approaches to this identity all ran into trouble on this
 * phone: a third-party crypto library (Bouncy Castle) had two of its own
 * pieces disagree with each other; a library that reached into Android's
 * internal certificate code hit a wall Android puts up around code it
 * doesn't want apps touching; and asking Android's own secure keystore to
 * hold the key turned out not to get along with the TLS library used for
 * pairing. This version uses a perfectly ordinary key, held only in this
 * app's own private storage, and writes the handful of certificate bytes
 * itself using nothing but standard, public Java crypto calls - nothing
 * borrowed, reflected into, or handed off to hardware that might refuse it.
 */
class AdbKeyManager private constructor(context: Context) : AbsAdbConnectionManager() {

    private val keyFile = File(context.filesDir, "adb_key.der")
    private val certFile = File(context.filesDir, "adb_cert.der")

    private val keyPairData: Pair<PrivateKey, Certificate> = loadOrCreate()

    init {
        setApi(android.os.Build.VERSION.SDK_INT)
    }

    override fun getPrivateKey(): PrivateKey = keyPairData.first
    override fun getCertificate(): Certificate = keyPairData.second
    override fun getDeviceName(): String = "Jarvis Home"

    private fun loadOrCreate(): Pair<PrivateKey, Certificate> {
        if (keyFile.exists() && certFile.exists()) {
            try {
                val keyBytes = keyFile.readBytes()
                val certBytes = certFile.readBytes()
                val privateKey = KeyFactory.getInstance("RSA")
                    .generatePrivate(PKCS8EncodedKeySpec(keyBytes))
                val certificate = CertificateFactory.getInstance("X.509")
                    .generateCertificate(certBytes.inputStream())
                return privateKey to certificate
            } catch (error: Exception) {
                // A corrupted or unreadable save - fall through and make a
                // fresh identity instead of crashing the app.
            }
        }
        return generateAndSave()
    }

    private fun generateAndSave(): Pair<PrivateKey, Certificate> {
        val keyPairGenerator = KeyPairGenerator.getInstance("RSA")
        keyPairGenerator.initialize(2048, SecureRandom())
        val keyPair = keyPairGenerator.generateKeyPair()

        val notBefore = Date()
        val notAfter = Date(System.currentTimeMillis() + 86_400_000L * 365L * 20L)
        val certificate = MinimalSelfSignedCertificate.build(
            keyPair = keyPair,
            commonName = "Jarvis Home",
            serialNumber = BigInteger.valueOf(System.currentTimeMillis()),
            notBefore = notBefore,
            notAfter = notAfter,
        )

        keyFile.writeBytes(keyPair.private.encoded)
        certFile.writeBytes(certificate.encoded)

        return keyPair.private to certificate
    }

    companion object {
        @Volatile
        private var instance: AdbKeyManager? = null

        fun getInstance(context: Context): AdbKeyManager =
            instance ?: synchronized(this) {
                instance ?: AdbKeyManager(context.applicationContext).also { instance = it }
            }
    }
}

/**
 * Builds the smallest valid self-signed X.509 certificate for an RSA key,
 * by hand, using nothing but basic byte arrays and the standard
 * [Signature] class. A certificate is really just a short, precisely
 * formatted list of facts (who it's for, how long it's valid, which public
 * key it vouches for) followed by a signature over those facts - this
 * writes exactly that, byte by byte, instead of asking a library to do it.
 */
private object MinimalSelfSignedCertificate {

    // The fixed byte sequence every RSA-with-SHA-256-signed certificate
    // uses to say "this is signed with SHA-256 and RSA" - the same bytes
    // appear in effectively every HTTPS certificate on the web.
    private val SHA256_WITH_RSA = byteArrayOf(
        0x06, 0x09, 0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(),
        0x0D, 0x01, 0x01, 0x0B,
    )

    // The fixed byte sequence meaning "the field that follows is a Common
    // Name" (the "CN=" part of a certificate's subject/issuer).
    private val COMMON_NAME = byteArrayOf(0x06, 0x03, 0x55, 0x04, 0x03)

    fun build(
        keyPair: KeyPair,
        commonName: String,
        serialNumber: BigInteger,
        notBefore: Date,
        notAfter: Date,
    ): X509Certificate {
        val subjectAndIssuer = name(commonName)
        val subjectPublicKeyInfo = keyPair.public.encoded

        val tbsCertificate = tlv(
            0x30,
            version3() +
                integer(serialNumber) +
                algorithmIdentifier() +
                subjectAndIssuer +
                validity(notBefore, notAfter) +
                subjectAndIssuer +
                subjectPublicKeyInfo,
        )

        val signatureBytes = Signature.getInstance("SHA256withRSA").run {
            initSign(keyPair.private)
            update(tbsCertificate)
            sign()
        }

        val certificateBytes = tlv(
            0x30,
            tbsCertificate + algorithmIdentifier() + bitString(signatureBytes),
        )

        return CertificateFactory.getInstance("X.509")
            .generateCertificate(certificateBytes.inputStream()) as X509Certificate
    }

    private fun tlv(tag: Int, content: ByteArray): ByteArray =
        byteArrayOf(tag.toByte()) + length(content.size) + content

    private fun length(size: Int): ByteArray {
        if (size < 0x80) return byteArrayOf(size.toByte())
        var remaining = size
        val bytes = mutableListOf<Byte>()
        while (remaining > 0) {
            bytes.add(0, (remaining and 0xFF).toByte())
            remaining = remaining ushr 8
        }
        return byteArrayOf((0x80 or bytes.size).toByte()) + bytes.toByteArray()
    }

    private fun integer(value: BigInteger): ByteArray = tlv(0x02, value.toByteArray())

    private fun algorithmIdentifier(): ByteArray = tlv(0x30, SHA256_WITH_RSA + byteArrayOf(0x05, 0x00))

    private fun utf8String(value: String): ByteArray = tlv(0x0C, value.toByteArray(Charsets.UTF_8))

    private fun name(commonName: String): ByteArray {
        val attribute = tlv(0x30, COMMON_NAME + utf8String(commonName))
        val relativeDistinguishedName = tlv(0x31, attribute)
        return tlv(0x30, relativeDistinguishedName)
    }

    private fun utcTime(date: Date): ByteArray {
        val formatter = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return tlv(0x17, formatter.format(date).toByteArray(Charsets.US_ASCII))
    }

    private fun validity(notBefore: Date, notAfter: Date): ByteArray =
        tlv(0x30, utcTime(notBefore) + utcTime(notAfter))

    private fun version3(): ByteArray = tlv(0xA0, integer(BigInteger.valueOf(2)))

    private fun bitString(bytes: ByteArray): ByteArray = tlv(0x03, byteArrayOf(0x00) + bytes)
}
