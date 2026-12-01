package com.jarvis.home

import android.content.Context
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import org.bouncycastle.asn1.ASN1EncodableVector
import org.bouncycastle.asn1.ASN1GeneralizedTime
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.DERTaggedObject
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.PrivateKeyUsagePeriod
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.ContentSigner
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.math.BigInteger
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

        val subject = X500Name("CN=Jarvis Home")
        val notBefore = Date()
        val notAfter = Date(System.currentTimeMillis() + 86_400_000L)
        val serialNumber = BigInteger.valueOf((Random().nextInt() and Int.MAX_VALUE).toLong())

        val builder = JcaX509v3CertificateBuilder(subject, serialNumber, notBefore, notAfter, subject, publicKey)
        val extUtils = JcaX509ExtensionUtils()
        builder.addExtension(Extension.subjectKeyIdentifier, false, extUtils.createSubjectKeyIdentifier(publicKey))

        val period = ASN1EncodableVector()
        period.add(DERTaggedObject(false, 0, ASN1GeneralizedTime(notBefore)))
        period.add(DERTaggedObject(false, 1, ASN1GeneralizedTime(notAfter)))
        builder.addExtension(Extension.privateKeyUsagePeriod, false, PrivateKeyUsagePeriod.getInstance(DERSequence(period)))

        val signer: ContentSigner = JcaContentSignerBuilder("SHA512withRSA").build(privateKey)
        val certificate: Certificate = JcaX509CertificateConverter().getCertificate(builder.build(signer))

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
