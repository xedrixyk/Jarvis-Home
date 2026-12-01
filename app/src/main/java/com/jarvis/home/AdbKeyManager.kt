package com.jarvis.home

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.Certificate
import java.util.Date
import javax.security.auth.x500.X500Principal

/**
 * This app's one and only "identity card" for talking to a TV over ADB.
 *
 * The very first time you pair with a TV, this generates a private key and a
 * matching self-signed certificate (like a signature nobody else can forge)
 * and saves them in the phone's own secure keystore. The TV remembers that
 * certificate from then on, which is why you only have to enter the 6-digit
 * pairing code once per TV - after that, this same saved identity is what
 * lets the app reconnect without asking again.
 *
 * If this identity ever gets deleted (app data cleared, app uninstalled), the
 * phone will need to be paired with the TV again, because as far as the TV
 * is concerned, a new identity is a different, unrecognised device.
 *
 * Two earlier approaches to building this certificate both crashed on this
 * phone: a third-party crypto library (Bouncy Castle) had two of its own
 * pieces disagree with each other, and a second library that reached into
 * Android's internal certificate-building code hit a wall Android puts up
 * around code it doesn't want apps touching directly. This version sidesteps
 * both: it asks Android's own secure keystore to generate the key pair *and*
 * its self-signed certificate together, something it already knows how to do
 * on its own, with nothing borrowed or reflected into from outside.
 */
class AdbKeyManager private constructor(context: Context) : AbsAdbConnectionManager() {

    private val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }

    private val keyPairData: Pair<PrivateKey, Certificate> = loadOrCreate()

    init {
        setApi(android.os.Build.VERSION.SDK_INT)
    }

    override fun getPrivateKey(): PrivateKey = keyPairData.first
    override fun getCertificate(): Certificate = keyPairData.second
    override fun getDeviceName(): String = "Jarvis Home"

    private fun loadOrCreate(): Pair<PrivateKey, Certificate> {
        if (keyStore.containsAlias(ALIAS)) {
            try {
                val privateKey = keyStore.getKey(ALIAS, null) as PrivateKey
                val certificate = keyStore.getCertificate(ALIAS)
                return privateKey to certificate
            } catch (error: Exception) {
                // A corrupted or unreadable entry - delete it and make a
                // fresh identity instead of crashing the app.
                try {
                    keyStore.deleteEntry(ALIAS)
                } catch (ignored: Exception) {
                }
            }
        }
        return generate()
    }

    private fun generate(): Pair<PrivateKey, Certificate> {
        val notBefore = Date()
        // A long-lived identity (about 20 years) - this is what the TV
        // remembers you by, not something that should need renewing.
        val notAfter = Date(System.currentTimeMillis() + 86_400_000L * 365L * 20L)

        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA512)
            .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
            .setKeySize(2048)
            .setCertificateSubject(X500Principal("CN=Jarvis Home"))
            .setCertificateSerialNumber(BigInteger.ONE)
            .setCertificateNotBefore(notBefore)
            .setCertificateNotAfter(notAfter)
            .build()

        val keyPairGenerator = KeyPairGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_RSA,
            KEYSTORE_PROVIDER,
        )
        keyPairGenerator.initialize(spec)
        keyPairGenerator.generateKeyPair()

        val privateKey = keyStore.getKey(ALIAS, null) as PrivateKey
        val certificate = keyStore.getCertificate(ALIAS)
        return privateKey to certificate
    }

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val ALIAS = "jarvis_home_adb_key"

        @Volatile
        private var instance: AdbKeyManager? = null

        fun getInstance(context: Context): AdbKeyManager =
            instance ?: synchronized(this) {
                instance ?: AdbKeyManager(context.applicationContext).also { instance = it }
            }
    }
}
