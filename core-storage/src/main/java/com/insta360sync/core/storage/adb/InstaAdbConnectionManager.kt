package com.insta360sync.core.storage.adb

import android.content.Context
import android.os.Build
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
import android.sun.security.x509.PrivateKeyUsageExtension
import android.sun.security.x509.SubjectKeyIdentifierExtension
import android.sun.security.x509.X500Name
import android.sun.security.x509.X509CertImpl
import android.sun.security.x509.X509CertInfo
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import java.io.ByteArrayInputStream
import java.io.File
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.Random

/**
 * Embedded Wireless ADB connection manager with persistent RSA-2048 identity stored in private app files.
 * Allows pairing once with Android's built-in Wireless Debugging without installing Shizuku.
 */
class InstaAdbConnectionManager(context: Context) : AbsAdbConnectionManager() {

    private val keyDir = File(context.filesDir, "adb_identity").apply { mkdirs() }
    private val privateKeyFile = File(keyDir, "adb_key.pk8")
    private val certFile = File(keyDir, "adb_cert.der")

    private val adbPrivateKey: PrivateKey
    private val adbCertificate: Certificate

    init {
        setApi(Build.VERSION.SDK_INT)
        setHostAddress("127.0.0.1")

        val loaded = loadExistingKeyPair()
        if (loaded != null) {
            adbPrivateKey = loaded.first
            adbCertificate = loaded.second
        } else {
            val generated = generateAndPersistKeyPair()
            adbPrivateKey = generated.first
            adbCertificate = generated.second
        }
    }

    override fun getPrivateKey(): PrivateKey = adbPrivateKey

    override fun getCertificate(): Certificate = adbCertificate

    override fun getDeviceName(): String = "Insta360DriveSync"

    private fun loadExistingKeyPair(): Pair<PrivateKey, Certificate>? {
        if (!privateKeyFile.exists() || !certFile.exists()) return null
        return runCatching {
            val keyBytes = privateKeyFile.readBytes()
            val privKey = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyBytes))
            val certBytes = certFile.readBytes()
            val cert = CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(certBytes))
            privKey to cert
        }.getOrNull()
    }

    private fun generateAndPersistKeyPair(): Pair<PrivateKey, Certificate> {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048, SecureRandom())
        val kp = kpg.generateKeyPair()
        val privKey = kp.private
        val pubKey = kp.public

        val algorithmName = "SHA512withRSA"
        val notBefore = Date(System.currentTimeMillis() - 60_000L)
        val notAfter = Date(System.currentTimeMillis() + 20L * 365L * 24L * 3600L * 1000L)

        val extensions = CertificateExtensions().apply {
            set(
                "SubjectKeyIdentifier",
                SubjectKeyIdentifierExtension(KeyIdentifier(pubKey).identifier)
            )
            set(
                "PrivateKeyUsage",
                PrivateKeyUsageExtension(notBefore, notAfter)
            )
        }
        val subject = X500Name("CN=Insta360DriveSync")
        val info = X509CertInfo().apply {
            set("version", CertificateVersion(2))
            set("serialNumber", CertificateSerialNumber(Random().nextInt() and Int.MAX_VALUE))
            set("algorithmID", CertificateAlgorithmId(AlgorithmId.get(algorithmName)))
            set("subject", CertificateSubjectName(subject))
            set("key", CertificateX509Key(pubKey))
            set("validity", CertificateValidity(notBefore, notAfter))
            set("issuer", CertificateIssuerName(subject))
            set("extensions", extensions)
        }
        val certImpl = X509CertImpl(info)
        certImpl.sign(privKey, algorithmName)

        privateKeyFile.writeBytes(privKey.encoded)
        certFile.writeBytes(certImpl.encoded)
        return privKey to certImpl
    }
}
