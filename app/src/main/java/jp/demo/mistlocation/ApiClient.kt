package jp.demo.mistlocation

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI

/**
 * 中継サーバー（Azure Functions）を呼ぶ。
 * Microsoft のサインインで得たトークンを付けて送り、サーバー側で「自社のアカウントか」を確かめてもらう。
 * Mist のトークン類・Teams の Webhook URL はサーバーの中だけにあり、アプリには入っていない。
 */
object ApiClient {

    class ApiException(message: String) : Exception(message)

    /** バックグラウンドスレッドから呼ぶこと */
    fun get(path: String, token: String): JSONObject = request("GET", path, token, null)

    /** バックグラウンドスレッドから呼ぶこと */
    fun post(path: String, token: String, body: JSONObject): JSONObject = request("POST", path, token, body)

    private fun request(method: String, path: String, token: String, body: JSONObject?): JSONObject {
        val base = BuildConfig.API_BASE_URL.trimEnd('/')
        val conn = URI("$base$path").toURL().openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.requestMethod = method
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Accept", "application/json")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = runCatching { JSONObject(text) }.getOrNull()
            if (code in 200..299 && json != null) return json
            val msg = json?.optString("error")?.takeIf { it.isNotBlank() }
            throw ApiException(
                when (code) {
                    401 -> msg ?: "サインインし直してください（401）"
                    403 -> msg ?: "このアカウントでは使えません（403）"
                    else -> "サーバーエラー（$code）${msg?.let { "：$it" } ?: ""}"
                }
            )
        } finally {
            conn.disconnect()
        }
    }
}
