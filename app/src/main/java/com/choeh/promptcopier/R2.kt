package com.choeh.promptcopier

import android.content.Context
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The person's own Cloudflare R2 bucket. Saved images are re-uploaded there with the same
 * folder layout, so the prompt keeps working in chats even if the original links disappear.
 * Uploads use R2's S3-compatible API (AWS Signature V4). Keys stay in the app's private storage.
 */
object R2 {
    data class Config(
        val endpointHost: String,   // <account>.r2.cloudflarestorage.com (or the .eu / .us variant)
        val accessKey: String,
        val secretKey: String,
        val bucket: String,
        val publicBase: String      // https://pub-xxxx.r2.dev  or a custom domain
    )

    private fun prefs(c: Context) = c.getSharedPreferences("r2", Context.MODE_PRIVATE)

    fun config(c: Context): Config? {
        val p = prefs(c)
        val cfg = Config(
            p.getString("host", "") ?: "", p.getString("ak", "") ?: "", p.getString("sk", "") ?: "",
            p.getString("bucket", "") ?: "", p.getString("public", "") ?: ""
        )
        return if (listOf(cfg.endpointHost, cfg.accessKey, cfg.secretKey, cfg.bucket, cfg.publicBase).all { it.isNotBlank() }) cfg else null
    }

    fun autoUpload(c: Context) = prefs(c).getBoolean("auto", true) && config(c) != null
    fun setAutoUpload(c: Context, on: Boolean) = prefs(c).edit().putBoolean("auto", on).apply()

    /** Raw values for the settings screen. */
    fun raw(c: Context, key: String): String = prefs(c).getString(key, "") ?: ""

    /**
     * Accepts either the account ID or the whole S3 endpoint the dashboard shows
     * (https://<account>.r2.cloudflarestorage.com, optionally with /bucket).
     */
    fun saveConfig(c: Context, account: String, ak: String, sk: String, bucket: String, publicBase: String) {
        var host = account.trim().removePrefix("https://").removePrefix("http://").substringBefore('/')
        var b = bucket.trim()
        val afterHost = account.trim().removePrefix("https://").removePrefix("http://").substringAfter('/', "")
        if (b.isEmpty() && afterHost.isNotBlank()) b = afterHost.trim('/')
        if (host.isNotEmpty() && !host.contains('.')) host = "$host.r2.cloudflarestorage.com"
        var pub = publicBase.trim().trimEnd('/')
        if (pub.isNotEmpty() && !pub.startsWith("http")) pub = "https://$pub"
        prefs(c).edit()
            .putString("host", host).putString("ak", ak.trim()).putString("sk", sk.trim())
            .putString("bucket", b).putString("public", pub).apply()
    }

    fun publicUrl(cfg: Config, key: String) = cfg.publicBase + "/" + key.split('/').joinToString("/") { encode(it) }

    /** Uploads one object. Retries when R2 is busy. */
    fun put(cfg: Config, key: String, bytes: ByteArray, contentType: String) {
        var wait = 1000L
        var last: Exception = IOException("upload failed")
        repeat(5) {
            try {
                putOnce(cfg, key, bytes, contentType)
                return
            } catch (e: Busy) {
                last = e
            } catch (e: IOException) {
                if (e.message?.startsWith("R2 4") == true) throw e   // wrong key/bucket etc.: retrying won't help
                last = e
            }
            Thread.sleep(wait)
            wait = (wait * 2).coerceAtMost(15000)
        }
        throw last
    }

    private class Busy(msg: String) : IOException(msg)

    private fun putOnce(cfg: Config, key: String, bytes: ByteArray, contentType: String) {
        val host = cfg.endpointHost
        val path = "/" + encode(cfg.bucket) + "/" + key.split('/').joinToString("/") { encode(it) }
        val now = Date()
        val amzDate = fmt("yyyyMMdd'T'HHmmss'Z'", now)
        val date = fmt("yyyyMMdd", now)
        val payloadHash = hex(sha256(bytes))

        val signedHeaders = "content-type;host;x-amz-content-sha256;x-amz-date"
        val canonicalRequest = "PUT\n$path\n\n" +
            "content-type:$contentType\nhost:$host\nx-amz-content-sha256:$payloadHash\nx-amz-date:$amzDate\n\n" +
            "$signedHeaders\n$payloadHash"
        val scope = "$date/auto/s3/aws4_request"
        val toSign = "AWS4-HMAC-SHA256\n$amzDate\n$scope\n${hex(sha256(canonicalRequest.toByteArray()))}"
        var k = hmac(("AWS4" + cfg.secretKey).toByteArray(), date)
        k = hmac(k, "auto")
        k = hmac(k, "s3")
        k = hmac(k, "aws4_request")
        val signature = hex(hmac(k, toSign))
        val auth = "AWS4-HMAC-SHA256 Credential=${cfg.accessKey}/$scope, SignedHeaders=$signedHeaders, Signature=$signature"

        val conn = URL("https://$host$path").openConnection() as HttpURLConnection
        conn.requestMethod = "PUT"
        conn.doOutput = true
        conn.connectTimeout = 15000
        conn.readTimeout = 60000
        conn.setFixedLengthStreamingMode(bytes.size)
        conn.setRequestProperty("Content-Type", contentType)
        conn.setRequestProperty("x-amz-content-sha256", payloadHash)
        conn.setRequestProperty("x-amz-date", amzDate)
        conn.setRequestProperty("Authorization", auth)
        conn.outputStream.use { it.write(bytes) }
        val code = conn.responseCode
        if (code in 200..299) { conn.disconnect(); return }
        val body = try { (conn.errorStream ?: conn.inputStream)?.bufferedReader()?.readText() ?: "" } catch (e: Exception) { "" }
        conn.disconnect()
        val reason = Regex("<Code>([^<]+)</Code>").find(body)?.groupValues?.get(1) ?: body.take(120)
        if (code == 429 || code >= 500) throw Busy("R2 $code $reason")
        throw IOException("R2 $code $reason")
    }

    /** Uploads a small file and reads it back through the public URL. Returns null when everything works. */
    fun test(c: Context): String? {
        val cfg = config(c) ?: return "설정 칸을 모두 채워 주세요"
        val key = "_test/ok.txt"
        try {
            put(cfg, key, "ok".toByteArray(), "text/plain")
        } catch (e: Exception) {
            val m = e.message ?: ""
            return when {
                m.contains("SignatureDoesNotMatch") || m.contains("InvalidAccessKeyId") || m.contains("403") ->
                    "올리기 실패: Access Key ID나 Secret Access Key가 틀렸어요 ($m)"
                m.contains("NoSuchBucket") -> "올리기 실패: 버킷 이름이 틀렸어요 ($m)"
                else -> "올리기 실패: 계정 ID(엔드포인트)를 확인해 주세요 ($m)"
            }
        }
        return try {
            val conn = URL(publicUrl(cfg, key)).openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            val code = conn.responseCode
            conn.disconnect()
            if (code == 200) null else "올리기는 됐는데 공개 주소로 열리지 않아요 (HTTP $code). 버킷 설정에서 Public Development URL을 켰는지, 공개 주소를 정확히 넣었는지 확인해 주세요"
        } catch (e: Exception) {
            "올리기는 됐는데 공개 주소로 열리지 않아요 (${e.message})"
        }
    }

    // ---- helpers ----

    private fun fmt(p: String, d: Date) = SimpleDateFormat(p, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(d)

    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)

    private fun hmac(key: ByteArray, data: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data.toByteArray())
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    /** S3-style URI encoding of one path segment. */
    fun encode(s: String): String {
        val sb = StringBuilder()
        for (byte in s.toByteArray(Charsets.UTF_8)) {
            val ch = byte.toInt().toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '_' || ch == '.' || ch == '~') sb.append(ch)
            else sb.append("%%%02X".format(byte.toInt() and 0xff))
        }
        return sb.toString()
    }
}
