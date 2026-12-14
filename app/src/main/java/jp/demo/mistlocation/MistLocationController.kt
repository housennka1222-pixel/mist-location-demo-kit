package jp.demo.mistlocation

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.mist.android.ConnectionStatus
import com.mist.android.ErrorType
import com.mist.android.IndoorLocationCallback
import com.mist.android.IndoorLocationManager
import com.mist.android.MistEvent
import com.mist.android.MistMap
import com.mist.android.MistPoint
import com.mist.android.external.config.LogLevel
import com.mist.android.external.config.MistConfiguration

/**
 * Mist 屋内位置情報 SDK（com.mist:core-sdk 5.x）の薄いラッパー。
 * SDK のイベントをメインスレッドに載せ替えて画面側に渡す。
 */
class MistLocationController(
    context: Context,
    private val listener: Listener,
) : IndoorLocationCallback {

    interface Listener {
        fun onConnectionChanged(connected: Boolean)
        fun onMapChanged(map: MistMap)
        fun onLocation(point: MistPoint)
        fun onZoneEntered(zoneName: String)
        fun onZoneExited(zoneName: String)
        fun onClientInfo(name: String?)
        fun onVirtualBeacon(id: String, name: String, message: String, url: String)
        fun onSdkError(error: ErrorType)
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var running = false
    private var displayName: String = ""
    private var nameSaved = false

    fun start(settings: DemoSettings.Values) {
        if (running) stop()
        displayName = settings.displayName
        nameSaved = false

        val config = MistConfiguration(
            context = appContext,
            token = settings.token,
            orgId = settings.orgId,
            // SDK の詳細ログはデバッグビルドだけ（リリースビルドでは端末のログに残さない）
            enableLog = BuildConfig.DEBUG,
            logLevel = LogLevel.INFO,
            batteryUsage = settings.batteryUsage,
        )
        Log.d(TAG, "Mist SDK を開始します")
        IndoorLocationManager.start(config, this)
        running = true
    }

    fun stop() {
        if (!running) return
        Log.d(TAG, "Mist SDK を停止します")
        IndoorLocationManager.stop()
        running = false
    }

    /** 表示名を Mist 側のクライアント情報として登録する（ポータルの Live View に名前が出る） */
    private fun saveNameIfNeeded() {
        if (nameSaved || displayName.isBlank()) return
        try {
            IndoorLocationManager.saveClientInformation(displayName)
            IndoorLocationManager.getClientInformation()
            nameSaved = true
        } catch (e: Exception) {
            Log.w(TAG, "表示名の登録に失敗しました", e)
        }
    }

    override fun onReceiveEvent(event: MistEvent) {
        when (event) {
            is MistEvent.OnConnectionStatus -> {
                val connected = event.connectionStatus == ConnectionStatus.CONNECTED
                if (connected) saveNameIfNeeded()
                post { listener.onConnectionChanged(connected) }
            }
            is MistEvent.OnMapUpdate -> {
                val map = event.map
                post { listener.onMapChanged(map) }
            }
            is MistEvent.OnRelativeLocationUpdate -> {
                // 最初の位置が来た時点で接続済みとみなし、名前登録も行う
                saveNameIfNeeded()
                val point = event.point
                post { listener.onLocation(point) }
            }
            is MistEvent.OnEnterZone -> {
                val name = event.zone?.name ?: "名称未設定のエリア"
                post { listener.onZoneEntered(name) }
            }
            is MistEvent.OnExitZone -> {
                val name = event.zone?.name ?: "名称未設定のエリア"
                post { listener.onZoneExited(name) }
            }
            is MistEvent.OnRangeVirtualBeacon -> {
                // Mist ポータルの vBeacon に登録したメッセージと URL を受け取る
                val vb = event.virtualBeacon
                val id = vb?.vbID ?: vb?.name ?: return
                val name = vb?.name ?: ""
                val message = vb?.message ?: ""
                val url = vb?.url ?: ""
                if (message.isBlank() && url.isBlank()) return
                post { listener.onVirtualBeacon(id, name, message, url) }
            }
            is MistEvent.OnReceivedClientInfo -> {
                val name = event.client?.name
                post { listener.onClientInfo(name) }
            }
            is MistEvent.OnError -> {
                val error = event.error
                Log.w(TAG, "SDK エラー: $error")
                post { listener.onSdkError(error) }
            }
            else -> Unit
        }
    }

    private fun post(block: () -> Unit) {
        mainHandler.post(block)
    }

    private companion object {
        const val TAG = "MistLocationDemo"
    }
}
