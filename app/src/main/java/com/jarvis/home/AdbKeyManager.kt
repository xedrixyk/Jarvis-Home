package com.jarvis.home

import android.content.Context
import android.sun.security.x509.AlgorithmId
import android.sun.security.x509.CertificateAlgorithmId
import android.sun.security.x509.CertificateExtensions
import android.sun.security.x509.CertificateIssuerName
import android.sun.security.x509.CertificateSerialNumber
import android.sun.security.x509.CertificateSubjectName
import android.sun.security.x509.CertificateValidity
import android.sun.security.x509.CertificateVersion
import android.sun.security.x509.CertificateX509Key
import android.sun.security.x509.KeyIdentifier
import android.sun.security.x509.SubjectKeyIdentifierExtension
import android.sun.security.x509.X500Name
import android.sun.security.x509.X509CertImpl
import android.sun.security.x509.X509CertInfo
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import java.io.File
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.Random

/**
 * This app's one and only "identity card" for talking to a TV over ADB.
 *
 * The very first time you pair with a TV, this generates a private key and a
 * matching certificate (like a signature nobody else can forge) and saves
 * them to this phone's private storage. The TV remembers that certificate
 * from then on, which is why you only have to enter the 6-digit pairing code
 * once per TV - after that, this same saved identity is what lets the app
 * reconnect without asking again.
 *
 * If this file ever gets deleted (app data cleared, app uninstalled), the
 * phone will need to be paired with the TV again, because as far as the TV
 * is concerned, a new identity is a different, unrecognised device.
 *
 * The certificate is built with Android's own built-in certificate classes
 * (via a small helper library that exposes them), not a third-party crypto
 * library - that third-party library (Bouncy Castle) is what crashed the
 * app the first time around, because of a conflict between its pieces.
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
        keyPairGenerator.initialize(2048, SecureRandom.getInstance("SHA1PRNG"))
        val generated = keyPairGenerator.generateKeyPair()
        val publicKey: PublicKey = generated.public
        val privateKey: PrivateKey = generated.private

        val algorithmName = "SHA512withRSA"
        val notBefore = Date()
        val notAfter = Date(System.currentTimeMillis() + 86_400_000L)
        val x500Name = X500Name("CN=Jarvis Home")

        val extensions = CertificateExtensions()
        extensions.set(
            "SubjectKeyIdentifier",
            SubjectKeyIdentifierExtension(KeyIdentifier(publicKey).identifier),
        )

        val certInfo = X509CertInfo()
        certInfo.set(X509CertInfo.VERSION, CertificateVersion(CertificateVersion.V3))
        certInfo.set(
            X509CertInfo.SERIAL_NUMBER,
            CertificateSerialNumber(Random().nextInt() and Int.MAX_VALUE),
        )
        certInfo.set(X509CertInfo.ALGORITHM_ID, CertificateAlgorithmId(AlgorithmId.get(algorithmName)))
        certInfo.set(X509CertInfo.SUBJECT, CertificateSubjectName(x500Name))
        certInfo.set(X509CertInfo.KEY, CertificateX509Key(publicKey))
        certInfo.set(X509CertInfo.VALIDITY, CertificateValidity(notBefore, notAfter))
        certInfo.set(X509CertInfo.ISSUER, CertificateIssuerName(x500Name))
        certInfo.set(X509CertInfo.EXTENSIONS, extensions)

        val certImpl = X509CertImpl(certInfo)
        certImpl.sign(privateKey, algorithmName)
        val certificate: Certificate = certImpl

        keyFile.writeBytes(privateKey.encoded)
        certFile.writeBytes(certificate.encoded)

        return privateKey to certificate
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
