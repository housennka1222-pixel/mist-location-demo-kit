package jp.demo.mistlocation

import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 備品を探す（Asset Visibility）：BLE タグを付けた備品の一覧と検索、フロアマップ上の場所、移動履歴。
 *
 * 実データは中継サーバー（GET /api/floor）から 30 秒ごとに取る。移動履歴は、この画面を開いている間に
 * 見えた部屋の変化をアプリが覚えていく（フロアの外に出たら通知も出す）。Teams への持ち出し通知と
 * 毎朝の棚卸しはサーバーのタイマーが行う。
 */
class AssetActivity : AppCompatActivity() {

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val hhmm = SimpleDateFormat("HH:mm", Locale.JAPAN)
    private lateinit var ui: UiKit

    private lateinit var search: EditText
    private lateinit var list: LinearLayout
    private lateinit var map: FloorMapView
    private lateinit var historyTitle: TextView
    private lateinit var historyList: LinearLayout
    private lateinit var txtError: TextView

    private var assets: List<AssetItem> = emptyList()
    private var selectedId: String? = null

    private val refresh = object : Runnable {
        override fun run() {
            load()
            main.postDelayed(this, REFRESH_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = UiKit(this)
        setContentView(buildUi())
        SystemBars.fit(findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup)
        MapHolder.applyTo(map)
        if (!map.hasMap()) showError("先にメイン画面で Mist に接続し、フロアマップが表示されてから開いてください。")
    }

    override fun onResume() {
        super.onResume()
        main.post(refresh)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(refresh)
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdownNow()
    }

    // ---------------------------------------------------------------- データ

    private fun load() {
        val siteId = MapHolder.siteId
        val mapId = MapHolder.mapId
        if (siteId.isBlank() || mapId.isBlank()) return
        TeamsCalendar.apiToken(null) { token, error ->
            if (token == null) {
                showError(error ?: "サインインし直してください")
                return@apiToken
            }
            io.execute {
                try {
                    val json = ApiClient.get("/api/floor?siteId=${enc(siteId)}&mapId=${enc(mapId)}", token)
                    val items = parseAssets(json)
                    val zones = parseZones(json)
                    main.post {
                        if (zones.isNotEmpty()) {
                            MapHolder.zones = zones
                            map.zones = zones
                        }
                        track(items)
                        assets = items.filter { it.onMap }
                        if (selectedId == null || assets.none { it.id == selectedId }) selectedId = filtered().firstOrNull()?.id
                        render()
                    }
                } catch (e: Exception) {
                    main.post { showError(e.message ?: "備品の位置を取得できませんでした") }
                }
            }
        }
    }

    /** 部屋の変化を履歴に残し、フロアの外に出た備品を通知する */
    private fun track(items: List<AssetItem>) {
        val now = System.currentTimeMillis()
        items.forEach { a ->
            val prev = lastZone[a.id]
            val place = if (a.onMap) a.zone.ifBlank { "${MapHolder.mapName.ifBlank { "フロア" }}（部屋の外）" } else null
            if (place != null && place != prev) {
                history.getOrPut(a.id) { ArrayList() }.add(0, now to "$place に移動")
            }
            if (prev != null && place == null && wasOnMap[a.id] == true) {
                history.getOrPut(a.id) { ArrayList() }.add(0, now to "フロアの外に移動")
                Notifier.notify(this, "持ち出しを検知", "${a.name} が ${MapHolder.mapName.ifBlank { "フロア" }} の外に移動しました（最後の場所：$prev）")
            }
            if (place != null) lastZone[a.id] = place
            wasOnMap[a.id] = a.onMap
        }
    }

    private fun parseAssets(json: JSONObject): List<AssetItem> {
        val arr = json.optJSONArray("assets") ?: JSONArray()
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map { o ->
            val onMap = o.optBoolean("onMap")
            AssetItem(
                id = o.optString("id"),
                name = o.optString("name"),
                x = if (onMap) o.optDouble("x").toFloat() else null,
                y = if (onMap) o.optDouble("y").toFloat() else null,
                zone = o.optString("zone"),
                lastSeen = o.optLong("lastSeen") * 1000,
                onMap = onMap,
            )
        }.sortedBy { it.name }
    }

    private fun parseZones(json: JSONObject): List<FloorZone> {
        val arr = json.optJSONArray("zones") ?: JSONArray()
        return (0 until arr.length()).map { arr.getJSONObject(it) }.mapNotNull { o ->
            val poly = o.optJSONArray("polygon") ?: return@mapNotNull null
            FloorZone(o.optString("name"), (0 until poly.length()).map { i ->
                val p = poly.getJSONArray(i)
                android.graphics.PointF(p.getDouble(0).toFloat(), p.getDouble(1).toFloat())
            })
        }
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    private fun norm(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase(Locale.ROOT)

    private fun filtered(): List<AssetItem> {
        val q = norm(search.text.toString().trim())
        return if (q.isEmpty()) assets else assets.filter { norm(it.name).contains(q) || norm(it.zone).contains(q) }
    }

    // ---------------------------------------------------------------- 表示

    private fun render() {
        txtError.visibility = View.GONE
        val now = System.currentTimeMillis()
        val shown = filtered()
        if (shown.none { it.id == selectedId }) selectedId = shown.firstOrNull()?.id
        val selected = shown.firstOrNull { it.id == selectedId }

        list.removeAllViews()
        if (shown.isEmpty()) list.addView(ui.note(if (assets.isEmpty()) "このフロアに備品が見つかりません" else "見つかりません"))
        shown.forEach { a -> list.addView(assetRow(a, a.id == selectedId, now)) }

        map.markers = shown.filter { it.x != null && it.y != null }
            .map { MapMarker(it.id, it.x!!, it.y!!, it.kind, it.id == selectedId) }
        map.highlightZone = selected?.zone?.takeIf { it.isNotBlank() }

        historyList.removeAllViews()
        if (selected == null) {
            historyTitle.text = "移動履歴"
            historyList.addView(ui.note("備品を選ぶと、移動履歴が出ます"))
        } else {
            historyTitle.text = "${selected.name} の移動履歴"
            val h = history[selected.id].orEmpty()
            if (h.isEmpty()) historyList.addView(ui.note("この画面を開いてからの移動はまだありません"))
            h.take(6).forEach { (t, what) ->
                historyList.addView(ui.text("${hhmm.format(Date(t))}　$what", 13f, UiKit.SUB).apply { setPadding(0, ui.dp(3), 0, ui.dp(3)) })
            }
        }
    }

    private fun assetRow(a: AssetItem, selected: Boolean, now: Long): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8))
        background = if (selected) ui.rounded(UiKit.GREEN_BG, 10) else null
        addView(ImageView(context).apply {
            setImageResource(when (a.kind) {
                AssetKind.DISPLAY -> R.drawable.ic_asset_display
                AssetKind.CAMERA -> R.drawable.ic_asset_camera
                AssetKind.SPEAKER -> R.drawable.ic_asset_speaker
                AssetKind.LAPTOP -> R.drawable.ic_asset_laptop
                AssetKind.OTHER -> R.drawable.ic_asset_tag
            })
        }, LinearLayout.LayoutParams(ui.dp(22), ui.dp(22)).apply { marginEnd = ui.dp(10) })
        val mid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        mid.addView(ui.text(a.name, 14f, UiKit.MAIN, bold = true))
        mid.addView(ui.text(a.zone.ifBlank { "部屋の外" }, 12f, if (selected) UiKit.BRAND else UiKit.SUB, bold = selected))
        addView(mid, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(ui.text(ago(now - a.lastSeen), 12f, UiKit.SUB))
        setOnClickListener {
            selectedId = a.id
            render()
        }
    }

    private fun ago(ms: Long): String {
        val min = ms / 60_000
        return when {
            min < 1 -> "たった今"
            min < 60 -> "${min}分前"
            else -> "${min / 60}時間前"
        }
    }

    private fun showError(msg: String) {
        txtError.text = msg
        txtError.visibility = View.VISIBLE
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(UiKit.BG)
        }
        root.addView(ui.header(this, "備品を探す"))
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24))
        }
        txtError = TextView(this).apply {
            setTextColor(Color.parseColor("#B3261E"))
            setBackgroundColor(Color.parseColor("#FDECEA"))
            setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
            visibility = View.GONE
        }
        body.addView(txtError, ui.matchWrap(bottom = 12))

        search = EditText(this).apply {
            hint = "🔍  備品の名前・場所で検索（例：ディスプレイ）"
            setSingleLine()
            textSize = 15f
            background = ui.rounded(Color.WHITE, 22, Color.parseColor("#D0D7DE"))
            setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) = render()
            })
        }
        body.addView(search, ui.matchWrap(bottom = 12))

        val listCard = ui.panel().apply { setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6)) }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        listCard.addView(list)
        body.addView(listCard, ui.matchWrap(bottom = 12))

        val mapCard = ui.panel().apply { setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8)) }
        map = FloorMapView(this).apply {
            showPerson = false
            compact = true
            onMarkerClick = { m -> selectedId = m.id; render() }
        }
        mapCard.addView(map, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(230)))
        body.addView(mapCard, ui.matchWrap(bottom = 12))

        val histCard = ui.panel()
        historyTitle = ui.text("移動履歴", 14f, UiKit.MAIN, bold = true)
        histCard.addView(historyTitle)
        historyList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        histCard.addView(historyList, ui.matchWrap(top = 6))
        body.addView(histCard, ui.matchWrap(bottom = 12))

        root.addView(ScrollView(this).apply { addView(body) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    companion object {
        private const val REFRESH_MS = 30_000L
        // アプリを開いている間の移動履歴（実データ）
        private val history = HashMap<String, MutableList<Pair<Long, String>>>()
        private val lastZone = HashMap<String, String>()
        private val wasOnMap = HashMap<String, Boolean>()
    }
}
