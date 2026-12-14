package jp.demo.mistlocation

import android.net.Uri
import java.util.Locale

/**
 * 外部から来た URL（会議の本文、Mist の vBeacon、サーバーの応答）を開く前の確認。
 * intent: や file: などを開かないように、http / https だけを通す。
 */
object Links {
    private val WEB_SCHEMES = setOf("http", "https")

    /** http / https の URL なら Uri を返す。それ以外（空・別のスキーム・壊れた文字列）は null */
    fun webUri(url: String?): Uri? {
        if (url.isNullOrBlank()) return null
        val uri = runCatching { Uri.parse(url.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        return uri.takeIf { scheme in WEB_SCHEMES && !it.host.isNullOrBlank() }
    }

    fun isWebUrl(url: String?): Boolean = webUri(url) != null
}
