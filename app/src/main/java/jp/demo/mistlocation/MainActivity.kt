package jp.demo.mistlocation

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PointF
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.mist.android.ErrorType
import com.mist.android.MistMap
import com.mist.android.MistPoint
import jp.demo.mistlocation.databinding.ActivityMainBinding
import jp.demo.mistlocation.databinding.DialogSettingsBinding
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * メイン画面：フロアマップ上の現在地、部屋（Mist のゾーン）への入退室の検知と履歴、
 * 会議室に入ったときの会議の案内（Teams のチャットにも送る）、Teams のステータスの自動更新。
 */
class MainActivity : AppCompatActivity(), MistLocationController.Listener, TeamsCalendar.Listener {

    private lateinit var binding: ActivityMainBinding
    private lateinit var settingsStore: DemoSettings
    private lateinit var settings: DemoSettings.Values
    private lateinit var controller: MistLocationController

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var currentMap: MistMap? = null
    private var loadingMapId: String? = null
    private val activeZones = LinkedHashSet<String>()
    private val zoneLog = ArrayDeque<String>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.JAPAN)
    private val hhmm = SimpleDateFormat("HH:mm", Locale.JAPAN)
    private val lastBeaconShown = HashMap<String, Long>()
    private val lastMeetingShown = HashMap<String, Long>()
    private var teams: TeamsCalendar? = null
    private var lastMeetingCount = -1
    private var employeeCount = 0
    private val teamsRefresh = object : Runnable {
        override fun run() {
            teams?.refresh()
            mainHandler.postDelayed(this, TEAMS_REFRESH_MS)
        }
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val missing = requiredPermissions().filter { result[it] != true && !isGranted(it) }
            if (missing.isEmpty()) {
                checkRadiosAndStart()
            } else {
                showMessage("Bluetooth と位置情報の権限がないと測位できません。\n設定アプリから権限を許可してください。")
            }
        }

    private val enableBluetoothLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            checkRadiosAndStart()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        SystemBars.fit(binding.root)

        // 位置を見ながら歩き回る使い方なので、画面を消さない
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        settingsStore = DemoSettings(this)
        settings = settingsStore.load()
        controller = MistLocationController(this, this)
        Notifier.createChannel(this)
        applySettingsToUi()

        binding.btnSettings.setOnClickListener { showSettingsDialog(firstTime = false) }
        binding.btnUsage.setOnClickListener { openUsage() }
        binding.btnAssets.setOnClickListener { openAssets() }
        binding.txtZone.setOnLongClickListener {
            // 長押しで軌跡と履歴をリセット（撮り直し用）
            binding.floorMap.clearTrail()
            zoneLog.clear()
            renderZoneLog()
            binding.panelMeeting.visibility = View.GONE
            Toast.makeText(this, "軌跡と履歴をリセットしました", Toast.LENGTH_SHORT).show()
            true
        }

        if (TeamsCalendar.isConfigured) {
            teams = TeamsCalendar(this, this).also { it.init() }
            showMessage("Microsoft アカウントを確認しています…")
        } else {
            showMessage(MSG_NOT_CONFIGURED)
        }
    }

    override fun onStart() {
        super.onStart()
        // 接続情報はサインイン後にサーバーから受け取る。受け取り済みならそのまま開始
        if (settings.isComplete) requestPermissionsAndStart()
        if (teams != null) mainHandler.postDelayed(teamsRefresh, TEAMS_REFRESH_MS)
    }

    // ---------------- サインインと接続情報 ----------------

    private var signInDialog: AlertDialog? = null

    private fun showSignInPrompt() {
        showMessage("Microsoft アカウントでサインインしてください")
        if (signInDialog != null) return
        signInDialog = AlertDialog.Builder(this)
            .setTitle("サインイン")
            .setMessage("会社の Microsoft アカウントでサインインすると使えるようになります。")
            .setCancelable(false)
            .setPositiveButton("サインイン") { _, _ ->
                signInDialog = null
                teams?.signIn()
            }
            .show()
    }

    /** サーバーから Mist の接続情報を受け取り、測位を始める */
    private fun loadServerConfig() {
        showMessage("サーバーから接続情報を受け取っています…")
        TeamsCalendar.apiToken(this) { token, error ->
            if (token == null) {
                showMessage(error ?: "サーバーに接続できませんでした")
                return@apiToken
            }
            ioExecutor.execute {
                try {
                    val cfg = ApiClient.get("/api/config", token)
                    mainHandler.post {
                        employeeCount = cfg.optInt("employeeCount", 0)
                        val name = cfg.optString("displayName").ifBlank { settings.displayName }
                        settingsStore.save(settings.copy(displayName = name))
                        settings = settingsStore.load().copy(
                            token = cfg.optString("sdkToken"),
                            orgId = cfg.optString("orgId"),
                        )
                        applySettingsToUi()
                        if (settings.isComplete) requestPermissionsAndStart()
                        else showMessage("サーバーに Mist の接続情報が設定されていません。管理者に連絡してください。")
                    }
                } catch (e: Exception) {
                    mainHandler.post { showMessage("接続情報を受け取れませんでした。\n${e.message ?: e.javaClass.simpleName}") }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        mainHandler.removeCallbacks(teamsRefresh)
        controller.stop()
        setStatus(connected = false, text = "停止中")
    }

    override fun onDestroy() {
        super.onDestroy()
        ioExecutor.shutdownNow()
        teams?.shutdown()
    }

    // ---------------- 設定 ----------------

    private fun applySettingsToUi() {
        binding.floorMap.personName = settings.displayName
        binding.floorMap.showTrail = settings.showTrail
        binding.txtTitle.text = getString(R.string.app_name)
        binding.txtDebug.visibility = if (settings.showDebug) View.VISIBLE else View.GONE
    }

    private fun showSettingsDialog(firstTime: Boolean) {
        val d = DialogSettingsBinding.inflate(layoutInflater)
        d.editName.setText(settings.displayName)
        d.spinnerAccuracy.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            listOf("高精度（電池消費 大）", "標準", "省電力（精度 低）"),
        )
        d.spinnerAccuracy.setSelection(settings.accuracy)
        d.checkTrail.isChecked = settings.showTrail
        d.checkNotify.isChecked = settings.notifyOnZone
        d.checkDebug.isChecked = settings.showDebug
        d.checkTeamsStatus.isChecked = settings.teamsStatus

        AlertDialog.Builder(this)
            .setTitle(if (firstTime) "初期設定" else "設定")
            .setView(d.root)
            .setCancelable(!firstTime)
            .setPositiveButton("保存して開始") { _, _ ->
                val newValues = DemoSettings.Values(
                    displayName = d.editName.text.toString(),
                    token = settings.token,
                    orgId = settings.orgId,
                    accuracy = d.spinnerAccuracy.selectedItemPosition,
                    showTrail = d.checkTrail.isChecked,
                    notifyOnZone = d.checkNotify.isChecked,
                    showDebug = d.checkDebug.isChecked,
                    teamsStatus = d.checkTeamsStatus.isChecked,
                )
                settingsStore.save(newValues)
                // 接続情報（サーバーから受け取ったもの）は保存せず、メモリ上の値を引き継ぐ
                settings = settingsStore.load().copy(token = settings.token, orgId = settings.orgId)
                applySettingsToUi()
                if (settings.isComplete) requestPermissionsAndStart()
            }
            .apply { if (!firstTime) setNegativeButton("キャンセル", null) }
            .apply {
                val t = teams
                if (t != null) {
                    setNeutralButton(if (t.isSignedIn) "サインアウト" else "サインイン") { _, _ ->
                        if (t.isSignedIn) t.signOut() else t.signIn()
                    }
                }
            }
            .show()
    }

    // ---------------- 権限と無線の確認 ----------------

    private fun requiredPermissions(): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.ACCESS_FINE_LOCATION,
            )
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    private fun isGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun requestPermissionsAndStart() {
        val toRequest = requiredPermissions().toMutableList()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            toRequest += Manifest.permission.POST_NOTIFICATIONS // 任意。拒否されても測位は動く
        }
        val missing = toRequest.filterNot { isGranted(it) }
        if (missing.isEmpty()) checkRadiosAndStart() else permissionLauncher.launch(missing.toTypedArray())
    }

    private fun checkRadiosAndStart() {
        val btAdapter = getSystemService(BluetoothManager::class.java)?.adapter
        if (btAdapter == null) {
            showMessage("この端末は Bluetooth に対応していません。")
            return
        }
        if (!btAdapter.isEnabled) {
            try {
                enableBluetoothLauncher.launch(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE))
            } catch (e: SecurityException) {
                showMessage("Bluetooth をオンにしてください。")
            }
            return
        }
        // 多くの Android 端末では、端末の「位置情報」がオフだと BLE スキャン結果が届かない
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val locationOn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            lm.isLocationEnabled
        } else {
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }
        if (!locationOn) {
            AlertDialog.Builder(this)
                .setTitle("位置情報がオフです")
                .setMessage("Bluetooth での測位には端末の位置情報をオンにする必要があります。")
                .setPositiveButton("設定を開く") { _, _ ->
                    startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                }
                .setNegativeButton("閉じる", null)
                .show()
            return
        }
        startSdk()
    }

    private fun startSdk() {
        setStatus(connected = false, text = "接続中…")
        if (!binding.floorMap.hasMap()) showMessage("フロアマップを読み込んでいます…")
        controller.start(settings)
    }

    // ---------------- SDK からのイベント ----------------

    override fun onConnectionChanged(connected: Boolean) {
        setStatus(connected, if (connected) "Mist に接続済み" else "接続が切れました（再接続中）")
    }

    override fun onMapChanged(map: MistMap) {
        val id = map.id ?: return
        if (id == currentMap?.id || id == loadingMapId) return
        val url = map.url
        if (url.isNullOrBlank()) {
            showMessage("フロアマップの画像 URL が取得できませんでした。")
            return
        }
        loadingMapId = id
        showMessage("フロアマップを読み込んでいます…")
        ioExecutor.execute {
            val bmp = downloadBitmap(url)
            mainHandler.post {
                loadingMapId = null
                if (bmp == null) {
                    showMessage("フロアマップ画像のダウンロードに失敗しました。")
                    return@post
                }
                currentMap = map
                binding.floorMap.setMap(bmp, map.ppm ?: 0.0, map.width ?: 0.0)
                binding.txtMapMessage.visibility = View.GONE
                binding.txtStatus.text = "Mist に接続済み ・ ${map.name ?: "フロア"}"
                MapHolder.bitmap = bmp
                MapHolder.ppm = map.ppm ?: 0.0
                MapHolder.widthPx = map.width ?: 0.0
                MapHolder.siteId = map.siteId ?: ""
                MapHolder.mapId = id
                MapHolder.mapName = map.name ?: ""
                MapHolder.zones = emptyList()
                loadZoneShapes()
            }
        }
    }

    /** 部屋の形をサーバーから受け取り、入っている部屋をフロアマップ上で光らせる */
    private fun loadZoneShapes() {
        val siteId = MapHolder.siteId
        val mapId = MapHolder.mapId
        if (siteId.isBlank() || mapId.isBlank()) return
        TeamsCalendar.apiToken(null) { token, _ ->
            if (token == null) return@apiToken
            ioExecutor.execute {
                try {
                    val json = ApiClient.get("/api/floor?siteId=${enc(siteId)}&mapId=${enc(mapId)}", token)
                    val arr = json.optJSONArray("zones") ?: JSONArray()
                    val zones = (0 until arr.length()).map { arr.getJSONObject(it) }.mapNotNull { o ->
                        val poly = o.optJSONArray("polygon") ?: return@mapNotNull null
                        FloorZone(o.optString("name"), (0 until poly.length()).map { i ->
                            val p = poly.getJSONArray(i)
                            PointF(p.getDouble(0).toFloat(), p.getDouble(1).toFloat())
                        })
                    }
                    mainHandler.post {
                        if (MapHolder.mapId != mapId) return@post
                        MapHolder.zones = zones
                        binding.floorMap.zones = zones
                    }
                } catch (e: Exception) {
                    // 部屋の形が取れなくても、位置の表示はそのまま使える
                }
            }
        }
    }

    override fun onLocation(point: MistPoint) {
        // 別フロアのマップに切り替わった場合
        point.map?.let { m -> if (m.id != null && m.id != currentMap?.id) onMapChanged(m) }
        if (currentMap == null) return
        binding.floorMap.updateLocation(point.x, point.y)
        if (binding.txtStatus.text.startsWith("接続")) {
            setStatus(true, "Mist に接続済み ・ ${currentMap?.name ?: "フロア"}")
        }
        if (settings.showDebug) {
            binding.txtDebug.text = String.format(
                Locale.US, "x=%.2fm  y=%.2fm\nmap=%s  ppm=%.1f",
                point.x, point.y, currentMap?.name ?: "-", currentMap?.ppm ?: 0.0,
            )
        }
    }

    override fun onZoneEntered(zoneName: String) {
        activeZones.remove(zoneName)
        activeZones.add(zoneName)
        renderZone()
        addZoneLog("入室", zoneName)
        // 入室はいつも同じ文言で知らせる（「「会議室A」に入りました」）
        if (settings.notifyOnZone) Notifier.notify(this, getString(R.string.app_name), "「$zoneName」に入りました")
        updateTeamsStatus(zoneName)

        val meeting = TeamsCalendar.meetingInRoom(zoneName)
        if (meeting != null) {
            // 入室の通知が出たあとで、会議の案内を届ける
            mainHandler.postDelayed({ deliverMeeting(meeting, zoneName) }, MEETING_DELAY_MS)
        }
    }

    override fun onZoneExited(zoneName: String) {
        activeZones.remove(zoneName)
        renderZone()
        addZoneLog("退室", zoneName)
    }

    // ---------------- Teams 連携 ----------------

    /**
     * 予定されている会議の部屋に入ったら、会議の案内（参加 URL・資料）を Teams のチャットに届け、画面にもカードで出す。
     * Teams への送信は中継サーバー（POST /api/notify → Teams のワークフロー）が行う。
     */
    private fun deliverMeeting(meeting: TeamsCalendar.Meeting, room: String) {
        if (room !in activeZones) return // すぐ出てしまった場合は送らない
        val now = System.currentTimeMillis()
        val last = lastMeetingShown[meeting.id]
        if (last != null && now - last < BEACON_COOLDOWN_MS) return
        lastMeetingShown[meeting.id] = now

        val material = meeting.materialUrls.firstOrNull()
        val invited = meeting.peopleExcept(room).size
        showMeetingCard(meeting, room, invited, material)

        TeamsCalendar.apiToken(null) { token, _ ->
            if (token == null) {
                notifyMeetingLocally(meeting, room, material)
                return@apiToken
            }
            ioExecutor.execute {
                val sent = try {
                    ApiClient.post("/api/notify", token, JSONObject()
                        .put("kind", "meeting")
                        .put("room", room)
                        .put("subject", meeting.subject)
                        .put("start", meeting.start)
                        .put("end", meeting.end)
                        .put("invited", invited)
                        .put("joinUrl", meeting.joinUrl ?: "")
                        .put("materialUrl", material ?: ""))
                        .optBoolean("sent")
                } catch (e: Exception) {
                    false
                }
                mainHandler.post {
                    if (sent) showBanner("Teams のチャットに会議の案内を送りました")
                    else notifyMeetingLocally(meeting, room, material) // Teams に送れないときはスマホの通知で届ける
                }
            }
        }
    }

    private fun notifyMeetingLocally(meeting: TeamsCalendar.Meeting, room: String, material: String?) {
        val uri = Links.webUri(material ?: meeting.joinUrl)
        Notifier.notify(this, "会議「${meeting.subject}」",
            "${hhmm.format(Date(meeting.start))}〜${hhmm.format(Date(meeting.end))}　$room\n" +
                (if (material != null) "会議の資料をお届けします。" else "タップして Teams 会議に参加"), uri)
    }

    private fun showMeetingCard(meeting: TeamsCalendar.Meeting, room: String, invited: Int, material: String?) {
        binding.txtMeetingTitle.text = "「$room」に入室しました"
        binding.txtMeetingBody.text = buildString {
            append("この部屋で会議が予定されています\n")
            append("${meeting.subject}　${hhmm.format(Date(meeting.start))}–${hhmm.format(Date(meeting.end))} ・ $room")
            if (invited > 0) append(" ・ 招待 ${invited}人")
        }
        val join = meeting.joinUrl
        binding.btnJoin.visibility = if (join != null) View.VISIBLE else View.GONE
        binding.btnJoin.setOnClickListener { Links.webUri(join)?.let(::openUrl) }
        binding.btnMaterial.visibility = if (material != null) View.VISIBLE else View.GONE
        binding.btnMaterial.setOnClickListener { Links.webUri(material)?.let(::openUrl) }
        binding.panelMeeting.visibility = View.VISIBLE
        binding.panelMeeting.alpha = 0f
        binding.panelMeeting.animate().alpha(1f).setDuration(400).start()
    }

    /** 部屋に入ったら、Teams のステータスメッセージを「○○ にいます」にする */
    private fun updateTeamsStatus(zoneName: String) {
        if (!settings.teamsStatus) return
        val text = "$zoneName にいます"
        val t = teams ?: return
        if (!t.isSignedIn) return
        t.setStatusMessage(text) { ok, error ->
            if (ok) showBanner("Teams のステータスを「$text」に更新しました")
            else if (error != null && settings.showDebug) Toast.makeText(this, error, Toast.LENGTH_SHORT).show()
        }
    }

    // ---------------- Teams（Microsoft 365）からのイベント ----------------

    override fun onTeamsReady(signedIn: Boolean) {
        if (signedIn) loadServerConfig() else showSignInPrompt()
    }

    override fun onTeamsSignedIn(userName: String) {
        Toast.makeText(this, "サインインしました：$userName", Toast.LENGTH_SHORT).show()
        // 表示名はサーバーが返す Microsoft の名前にそろう（出席の突き合わせに使う）
        loadServerConfig()
    }

    override fun onTeamsSignedOut() {
        Toast.makeText(this, "サインアウトしました", Toast.LENGTH_SHORT).show()
        controller.stop()
        settings = settings.copy(token = "", orgId = "")
        setStatus(connected = false, text = "未接続")
        showSignInPrompt()
    }

    override fun onTeamsMeetingsUpdated(meetings: List<TeamsCalendar.Meeting>) {
        val withRoom = meetings.count { it.rooms.isNotEmpty() }
        if (meetings.size != lastMeetingCount) {
            lastMeetingCount = meetings.size
            Toast.makeText(this, "今日の会議 ${meetings.size} 件（会議室あり $withRoom 件）", Toast.LENGTH_SHORT).show()
        }
        // すでに会議室の中にいる場合にも届ける
        activeZones.forEach { z -> TeamsCalendar.meetingInRoom(z)?.let { deliverMeeting(it, z) } }
    }

    override fun onTeamsError(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    override fun onVirtualBeacon(id: String, name: String, message: String, url: String) {
        // 同じビーコンの通知は一定時間出さない（近くにいる間に連続で出るのを防ぐ）
        val now = System.currentTimeMillis()
        val last = lastBeaconShown[id]
        if (last != null && now - last < BEACON_COOLDOWN_MS) return
        lastBeaconShown[id] = now

        val title = name.ifBlank { "お知らせ" }
        val body = message.ifBlank { "詳しくはこちら" }
        val uri = Links.webUri(url)
        addZoneLog("案内", title)
        Notifier.notify(this, title, body, uri)

        // アプリを開いているときは画面にもカードで出す
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(body)
            .apply {
                if (uri != null) {
                    setPositiveButton("開く") { _, _ -> openUrl(uri) }
                    setNegativeButton("閉じる", null)
                } else {
                    setPositiveButton("OK", null)
                }
            }
            .show()
    }

    private fun openUsage() {
        val map = currentMap
        startActivity(Intent(this, UsageActivity::class.java).apply {
            putExtra(UsageActivity.EXTRA_SITE_ID, map?.siteId ?: "")
            putExtra(UsageActivity.EXTRA_MAP_ID, map?.id ?: "")
            putExtra(UsageActivity.EXTRA_EMPLOYEE_COUNT, employeeCount)
        })
    }

    private fun openAssets() {
        startActivity(Intent(this, AssetActivity::class.java))
    }

    /** http / https だけを開く（呼び出し側で Links.webUri を通した Uri を渡す） */
    private fun openUrl(uri: Uri) {
        if (!Links.isWebUrl(uri.toString())) return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (e: Exception) {
            Toast.makeText(this, "URL を開けませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onClientInfo(name: String?) {
        if (!name.isNullOrBlank() && settings.showDebug) {
            Toast.makeText(this, "Mist に「$name」として登録しました", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onSdkError(error: ErrorType) {
        val message = when (error) {
            ErrorType.invalidToken -> "SDK トークンが正しくありません。\nサーバーの設定（MIST_SDK_TOKEN）を確認してください。"
            ErrorType.incorrectOrgId -> "Org ID が正しくありません。\nサーバーの設定（MIST_ORG_ID）を確認してください。"
            ErrorType.noBleFound, ErrorType.noMistBeacon ->
                "Mist AP の Bluetooth 信号が見つかりません。\nサイト設定で vBLE（Engagement）が有効か、AP の近くにいるか確認してください。"
            ErrorType.mapDataNotAvailable ->
                "フロアマップが見つかりません。\nMist ポータルでマップを作成し、AP を配置してください。"
            ErrorType.notConnected, ErrorType.unknownHost -> "インターネットに接続できません。"
            ErrorType.failedToEnroll -> "Mist への登録に失敗しました。トークンと Org ID を確認してください。"
            else -> "エラーが発生しました（$error）"
        }
        // 位置が出ている間の一時的なエラーは画面を塞がない
        if (binding.floorMap.hasMap() && error !in setOf(ErrorType.invalidToken, ErrorType.incorrectOrgId)) {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        } else {
            showMessage(message)
        }
    }

    // ---------------- 表示まわり ----------------

    private fun setStatus(connected: Boolean, text: String) {
        binding.txtStatus.text = text
        binding.viewStatusDot.backgroundTintList =
            ColorStateList.valueOf(if (connected) Color.parseColor("#7CFC9A") else Color.parseColor("#9AA0A6"))
    }

    private fun showMessage(text: String) {
        binding.txtMapMessage.text = text
        binding.txtMapMessage.visibility = View.VISIBLE
    }

    private val hideBanner = Runnable {
        binding.txtBanner.animate().alpha(0f).setDuration(300).withEndAction {
            binding.txtBanner.visibility = View.GONE
        }.start()
    }

    /** マップの上に短いお知らせを数秒出す */
    private fun showBanner(text: String) {
        mainHandler.removeCallbacks(hideBanner)
        binding.txtBanner.animate().cancel()
        binding.txtBanner.text = text
        binding.txtBanner.alpha = 1f
        binding.txtBanner.visibility = View.VISIBLE
        mainHandler.postDelayed(hideBanner, BANNER_MS)
    }

    private fun renderZone() {
        val zone = activeZones.lastOrNull()
        binding.txtZone.text = zone?.let { "現在地：$it" } ?: "エリア外"
        binding.floorMap.highlightZone = zone
    }

    private fun addZoneLog(kind: String, text: String) {
        zoneLog.addFirst("${timeFormat.format(Date())}　$kind　$text")
        while (zoneLog.size > 5) zoneLog.removeLast()
        renderZoneLog()
    }

    private fun renderZoneLog() {
        binding.txtLog.text = if (zoneLog.isEmpty()) "まだありません" else zoneLog.joinToString("\n")
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    /** フロアマップ画像を取得する。大きすぎる画像は縮小して読み込む */
    private fun downloadBitmap(url: String): Bitmap? = try {
        val bytes = (URI(url).toURL().openConnection() as HttpURLConnection).run {
            connectTimeout = 15000
            readTimeout = 30000
            try { inputStream.use { it.readBytes() } } finally { disconnect() }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / sample > 4096 || bounds.outHeight / sample > 4096) sample *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val BEACON_COOLDOWN_MS = 10 * 60 * 1000L
        const val TEAMS_REFRESH_MS = 5 * 60 * 1000L
        const val MEETING_DELAY_MS = 1500L
        const val BANNER_MS = 3500L
        const val MSG_NOT_CONFIGURED =
            "このアプリはサインインの設定がないままビルドされています。\n配布された正式版を入れ直してください。"
    }
}
