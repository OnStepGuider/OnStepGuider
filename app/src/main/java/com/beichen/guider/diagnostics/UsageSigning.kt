package com.beichen.guider.diagnostics

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** 对实际发送的 UTF-8 字节签名，避免不同平台重新序列化 JSON 引起误判。 */
@OptIn(ExperimentalEncodingApi::class)
internal class SignedUsage(batch: UsageBatch, key: KeyPair) : FeedbackRequest {
    override val id = batch.id
    private val payload = batch.json().apply { remove("install") }.toString()
    private val publicKey = Base64.encode(key.public.encoded)
    private val signature = Base64.encode(Signature.getInstance("SHA256withECDSA").run {
        initSign(key.private)
        update("OnStepGuider /v1/usage schema=3\n".toByteArray())
        update(payload.toByteArray())
        sign()
    })

    override fun json(): JSONObject = JSONObject()
        .put("schema", 3)
        .put("payload", payload)
        .put("publicKey", publicKey)
        .put("signature", signature)
}

/** 只操作统计专用别名。不读取设备证书链、序列号或 APK 的签名密钥。 */
internal object UsageSigning {
    private const val PROVIDER = "AndroidKeyStore"
    private const val PREFIX = "onstep.feedback.usage."
    private fun store() = KeyStore.getInstance(PROVIDER).apply { load(null) }

    fun create(install: String) {
        require(randomId(install))
        val spec = KeyGenParameterSpec.Builder(PREFIX + install, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, PROVIDER).apply {
            initialize(spec)
        }.generateKeyPair()
    }

    fun sign(batch: UsageBatch): SignedUsage {
        val alias = PREFIX + batch.install
        val ks = store()
        val pair = KeyPair(ks.getCertificate(alias).publicKey, ks.getKey(alias, null) as PrivateKey)
        return SignedUsage(batch, pair)
    }

    fun clear() {
        val ks = store()
        ks.aliases().toList().filter { it.startsWith(PREFIX) }.forEach { ks.deleteEntry(it) }
    }

    fun remove(install: String) = store().deleteEntry(PREFIX + install)
}
