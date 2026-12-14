package jp.demo.mistlocation

import android.content.Context
import com.mist.android.BatteryUsage

/**
 * アプリの設定。
 * Mist の SDK トークンと Org ID はアプリに入れず、サインイン後に中継サーバーから受け取ってメモリ上だけで使う。
 * 端末に保存するのは表示名と表示オプションだけ。
 */
class DemoSettings(context: Context) {

    data class Values(
        val displayName: String,
        val token: String,
        val orgId: String,
        val accuracy: Int,       // 0=高, 1=中, 2=低
        val showTrail: Boolean,
        val notifyOnZone: Boolean,
        val showDebug: Boolean,
        /** 部屋に入ったら Teams のステータスメッセージを「○○ にいます」にする */
        val teamsStatus: Boolean = true,
    ) {
        val isComplete: Boolean
            get() = token.isNotBlank() && orgId.isNotBlank()

        val batteryUsage: BatteryUsage
            get() = when (accuracy) {
                1 -> BatteryUsage.MEDIUM_BATTERY_USAGE_MEDIUM_ACCURACY
                2 -> BatteryUsage.LOW_BATTERY_USAGE_LOW_ACCURACY
                else -> BatteryUsage.HIGH_BATTERY_USAGE_HIGH_ACCURACY
            }
    }

    private val prefs = context.getSharedPreferences("demo_settings", Context.MODE_PRIVATE)

    fun load(): Values = Values(
        displayName = prefs.getString(KEY_NAME, "") ?: "",
        token = "",   // サーバーから受け取る
        orgId = "",
        accuracy = prefs.getInt(KEY_ACCURACY, 0),
        showTrail = prefs.getBoolean(KEY_TRAIL, true),
        notifyOnZone = prefs.getBoolean(KEY_NOTIFY, true),
        showDebug = prefs.getBoolean(KEY_DEBUG, false),
        teamsStatus = prefs.getBoolean(KEY_TEAMS_STATUS, true),
    )

    fun save(v: Values) {
        prefs.edit()
            .putString(KEY_NAME, v.displayName.trim())
            .remove(KEY_TOKEN) // 古い版が端末に保存していた SDK トークンと Org ID を消す（今は保存しない）
            .remove(KEY_ORG)
            .putInt(KEY_ACCURACY, v.accuracy)
            .putBoolean(KEY_TRAIL, v.showTrail)
            .putBoolean(KEY_NOTIFY, v.notifyOnZone)
            .putBoolean(KEY_DEBUG, v.showDebug)
            .putBoolean(KEY_TEAMS_STATUS, v.teamsStatus)
            .apply()
    }

    private companion object {
        const val KEY_NAME = "display_name"
        const val KEY_TOKEN = "sdk_token"
        const val KEY_ORG = "org_id"
        const val KEY_ACCURACY = "accuracy"
        const val KEY_TRAIL = "show_trail"
        const val KEY_NOTIFY = "notify_zone"
        const val KEY_DEBUG = "show_debug"
        const val KEY_TEAMS_STATUS = "teams_status"
    }
}
