package com.songguomusic.app.data.remote.kugou

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 酷狗概念版（Lite）协议常量。
 *
 * 数值逐项对齐时音（shiyin-music）`rust/src/kugou/config.rs`：
 * appId/clientVer/盐值/反风控 header 都是客户端固定值，改一个字节签名就废。
 */
internal object KugouLite {
    const val APP_ID = "3116"

    /** 网关/clientVer：绝大多数接口用 11440。 */
    const val CLIENT_VER = "11440"

    /** 播放地址接口单独使用 11430（时音 services/song.rs 同时给 version/clientver）。 */
    const val PLAYBACK_CLIENT_VER = "11430"

    const val USER_AGENT = "Android15-1070-11083-46-0-DiscoveryDRADProtocol-wifi"

    /** Default / V5 / 登录签名主 salt（config.LITE_SALT）。 */
    const val LITE_SALT = "LnT6xpN3khm36zse0QzvmgTZ3waWdRSA"

    /** V5 播放链接额外 key 参数 salt。 */
    const val V5_KEY_SALT = "185672dd44712f60bb1736df5a377e82"

    /** Web（扫码登录）签名 salt。 */
    const val WEB_SIGNATURE_SALT = "NVPh5oo715z5DIWAeQlhMDsWXXQV4hwt"

    const val GATEWAY = "https://gateway.kugou.com"
    const val LOGIN_HOST = "http://login.user.kugou.com"
    const val LOGIN_RETRY_HOST = "https://loginserviceretry.kugou.com"
    const val LOGIN_ROUTER = "login.user.kugou.com"
    const val WEB_HOST = "https://login-user.kugou.com"
    const val USERSERVICE_HOST = "https://userservice.kugou.com"

    const val KG_RC = "1"
    const val KG_THASH = "5d816a0"
    const val KG_REC = "1"
    const val KG_RF = "B9EDA08A64250DEFFBCADDEE00F8F25F"

    /**
     * 概念版登录 `pk` 用的 1024 位 RSA 公钥模数（指数 65537）。
     * 与时音 config.PUBLIC_LITE_RSA_KEY_PEM 完全一致，也与松果
     * KugouClientEdition.CONCEPT.deviceRsaModulus 一致。
     */
    const val CLIENT_RSA_MODULUS =
        "c40a2d0da76511f3bb1cc2bbd3afbd8bea83b4d6b05b6c13eb8920c53f1af767" +
            "9b32ba0d0edb843240ef1b836efed3ee240734c14c1399fd6594d16af22f5252" +
            "5d14d72e0155c6dcc8638d4f7bb94f3a0b1f4c29f991972f2a160a25eb0a9e72" +
            "4336be7f69bbd319ffab1c6dd8470b021dc434f3faba89f4a2a01b33bdbdd08b"

    // 短信登录 t1/t2/p3 的固定 AES 密钥（login.rs 顶部常量）。
    const val LITE_T1_KEY = "5e4ef500e9597fe004bd09a46d8add98"
    const val LITE_T1_IV = "04bd09a46d8add98"
    const val LITE_T2_KEY = "fd14b35e3f81af3817a20ae7adae7020"
    const val LITE_T2_IV = "17a20ae7adae7020"
    const val T2_FIXED_HASH = "0f607264fc6318a92b9e13c65db7cd3c"
    const val LITE_APP_KEY = "c24f74ca2820225badc01946dba4fdf7"
    const val LITE_APP_IV = "adc01946dba4fdf7"
    const val T3_CONSTANT = "MCwwLDAsMCwwLDAsMCwwLDA="

    /** 手机号绑定多个账号时 /v7/login_by_verifycode 返回的错误码。 */
    const val MULTI_ACCOUNT_ERROR_CODE = 34175
}

/** 一次随机 key 的 AES 加密结果：密文 hex + 明文回传给对端的临时 key。 */
internal class KugouLiteCiphertext(val cipherText: String, val tempKey: String)

internal object KugouLiteCrypto {
    private const val RANDOM_CHARS = "1234567890ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private val random = SecureRandom()

    /** 小写 hex MD5。与时音一致：空串返回空串（不是 md5("") 的标准值）。 */
    fun md5(value: String): String {
        if (value.isEmpty()) return ""
        val digest = MessageDigest.getInstance("MD5").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** 大写字母+数字的随机串。 */
    fun randomString(length: Int): String {
        val bytes = ByteArray(length).also(random::nextBytes)
        return String(CharArray(length) { RANDOM_CHARS[(bytes[it].toInt() and 0xff) % RANDOM_CHARS.length] })
    }

    /**
     * mid = md5(guid) 视为 128 位无符号整数的十进制字符串。
     *
     * 时音 `calc_new_mid`：`BigInteger.Parse("0"+md5hex, HexNumber).ToString()`。
     */
    fun calcNewMid(guid: String): String {
        val hex = md5(guid)
        if (hex.isEmpty()) return "0"
        return BigInteger(1, hexToBytes(hex)).toString()
    }

    /** 设备身份自洽：mid = md5(dfid) 十进制，uuid = md5(dfid + mid)。 */
    fun deviceIdentity(dfid: String): Pair<String, String> {
        val mid = calcNewMid(dfid)
        val uuid = md5(dfid + mid)
        return mid to uuid
    }

    private fun hexToBytes(hex: String): ByteArray {
        val out = ByteArray(hex.length / 2)
        for (index in out.indices) {
            out[index] = hex.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    /** AES-256-CBC / PKCS7，显式 key/iv（UTF-8 字节），输出小写 hex。 */
    fun aesEncryptHex(data: String, key: String, iv: String): String =
        aesCbc(data.toByteArray(Charsets.UTF_8), key.toByteArray(Charsets.UTF_8), iv.toByteArray(Charsets.UTF_8), Cipher.ENCRYPT_MODE)
            .joinToString("") { "%02x".format(it) }

    /**
     * 随机 key 的 AES-256-CBC：tempKey = 16 位随机串小写，
     * key = md5(tempKey) 的 32 字符 hex，iv = 该 hex 末 16 字符。
     */
    fun aesEncryptRandomKey(data: String): KugouLiteCiphertext {
        val tempKey = randomString(16).lowercase()
        val md5Key = md5(tempKey)
        val iv = md5Key.substring(md5Key.length - 16)
        val cipher = aesCbc(
            data.toByteArray(Charsets.UTF_8),
            md5Key.toByteArray(Charsets.UTF_8),
            iv.toByteArray(Charsets.UTF_8),
            Cipher.ENCRYPT_MODE,
        )
        return KugouLiteCiphertext(cipher.joinToString("") { "%02x".format(it) }, tempKey)
    }

    /** 解密 `secu_params`：hex 密文 + tempKey 明文，失败返回 null（不抛异常）。 */
    fun aesDecryptHexOrNull(hexData: String, tempKey: String): String? = runCatching {
        if (hexData.isEmpty() || tempKey.isEmpty()) return@runCatching null
        val cipherBytes = hexToBytes(hexData)
        if (cipherBytes.isEmpty() || cipherBytes.size % 16 != 0) return@runCatching null
        val md5Key = md5(tempKey)
        val iv = md5Key.substring(md5Key.length - 16)
        val plain = aesCbc(
            cipherBytes,
            md5Key.toByteArray(Charsets.UTF_8),
            iv.toByteArray(Charsets.UTF_8),
            Cipher.DECRYPT_MODE,
        )
        String(plain, Charsets.UTF_8)
    }.getOrNull()

    /**
     * 裸 RSA 模幂（无 padding），对应时音 `rsa_encrypt_no_padding`。
     *
     * 明文右补 0 到 keySize 字节作为大端无符号整数，c = m^e mod n，
     * 结果左补 0 到 keySize 字节后输出大写 hex。
     */
    fun rsaEncryptNoPadding(data: String, modulusHex: String): String {
        val modulus = BigInteger(modulusHex, 16)
        val keySize = (modulus.bitLength() + 7) / 8
        val dataBytes = data.toByteArray(Charsets.UTF_8)
        val padded = ByteArray(keySize)
        dataBytes.copyInto(padded, 0, 0, minOf(dataBytes.size, keySize))
        val message = BigInteger(1, padded)
        val encrypted = message.modPow(BigInteger.valueOf(65537L), modulus).toByteArray()
        val out = ByteArray(keySize)
        val copyLength = minOf(encrypted.size, keySize)
        encrypted.copyInto(out, keySize - copyLength, encrypted.size - copyLength, encrypted.size)
        return out.joinToString("") { "%02X".format(it) }
    }

    private fun aesCbc(value: ByteArray, key: ByteArray, iv: ByteArray, mode: Int): ByteArray =
        Cipher.getInstance("AES/CBC/PKCS5Padding").run {
            init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            doFinal(value)
        }
}

internal object KugouLiteSigner {
    private fun sortedConcat(params: Map<String, String>): String = buildString {
        params.entries.sortedBy { it.key }.forEach { (key, value) ->
            append(key).append('=').append(value)
        }
    }

    /** md5(salt + 排序 k=v 无分隔符拼接 + body + salt)，小写 hex。 */
    fun postSignature(params: Map<String, String>, body: String, salt: String): String {
        val raw = buildString {
            append(salt)
            append(sortedConcat(params))
            if (body.isNotEmpty()) append(body)
            append(salt)
        }
        return KugouLiteCrypto.md5(raw)
    }

    /** Web 扫码签名：md5(webSalt + 排序 k=v + webSalt)，body 不参与。 */
    fun webSignature(params: Map<String, String>): String =
        KugouLiteCrypto.md5(KugouLite.WEB_SIGNATURE_SALT + sortedConcat(params) + KugouLite.WEB_SIGNATURE_SALT)

    /** V5 播放链接 key：md5(hash + V5KeySalt + appid + mid + userid)。 */
    fun v5Key(hash: String, userid: String, mid: String): String =
        KugouLiteCrypto.md5(hash + KugouLite.V5_KEY_SALT + KugouLite.APP_ID + mid + userid)

    /** 登录 key：md5(appid + LiteSalt + clientver + clienttime)。 */
    fun loginKey(clienttime: Long): String =
        KugouLiteCrypto.md5(KugouLite.APP_ID + KugouLite.LITE_SALT + KugouLite.CLIENT_VER + clienttime)
}
