package jp.demo.mistlocation

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 利用状況画面（管理者向け）：部署ごとの出社率、会議室の使用率、空予約（まもなく空く会議室）、会議室ごとの出席状況。
 *
 * 実データは中継サーバー（GET /api/usage）と Microsoft Graph（自分の予定・会議室の予約）から作る。
 *  - 出社    : 直近 10 分にアプリで見えた人。部署は表示名の先頭の語（サーバー設定 DEPARTMENTS）
 *  - 会議室  : Exchange の会議室と同じ名前のゾーン
 *  - 空予約  : 予約の時間になっても誰も入っていない会議室。開始から 15 分で解放する想定
 */
class UsageActivity : AppCompatActivity() {

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.JAPAN)
    private lateinit var ui: UiKit

    private lateinit var siteId: String
    private lateinit var mapId: String
    private var employeeCount = 0

    private lateinit var body: LinearLayout
    private lateinit var txtError: TextView
    private lateinit var txtUpdated: TextView

    private val refresh = object : Runnable {
        override fun run() {
            load()
            main.postDelayed(this, REFRESH_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = UiKit(this)
        siteId = intent.getStringExtra(EXTRA_SITE_ID) ?: ""
        mapId = intent.getStringExtra(EXTRA_MAP_ID) ?: ""
        employeeCount = intent.getIntExtra(EXTRA_EMPLOYEE_COUNT, 0)
        setContentView(buildUi())
        SystemBars.fit(findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup)

        if (siteId.isBlank() || mapId.isBlank()) {
            showError("先にメイン画面で Mist に接続し、フロアマップが表示されてから開いてください。")
        }
    }

    override fun onResume() {
        super.onResume()
        if (siteId.isNotBlank() && mapId.isNotBlank()) main.post(refresh)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(refresh)
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdownNow()
    }

    // ---------------------------------------------------------------- データ取得

    private data class Person(val id: String, val name: String, val lastSeen: Long, val zoneIds: List<String>, val zoneSince: Map<String, Long>)
    private data class Zone(val id: String, val name: String, val people: Int)

    private fun load() {
        TeamsCalendar.apiToken(null) { token, error ->
            if (token == null) {
                showError(error ?: "サインインし直してください")
                return@apiToken
            }
            io.execute {
                try {
                    val json = ApiClient.get("/api/usage?siteId=${enc(siteId)}&mapId=${enc(mapId)}", token)
                    val snap = buildSnapshot(json)
                    main.post { render(snap) }
                } catch (e: ApiClient.ApiException) {
                    main.post { showError(e.message ?: "取得に失敗しました") }
                } catch (e: Exception) {
                    main.post { showError("通信に失敗しました（${e.javaClass.simpleName}）。ネットワークを確認してください。") }
                }
            }
        }
    }

    /** サーバーの在席データと Teams の予定から、画面に出す形にまとめる */
    private fun buildSnapshot(json: JSONObject): UsageSnapshot {
        val now = System.currentTimeMillis()
        val peopleJson = json.optJSONArray("people") ?: JSONArray()
        val people = (0 until peopleJson.length()).map { peopleJson.getJSONObject(it) }.map { p ->
            val z = p.optJSONArray("zoneIds") ?: JSONArray()
            val since = p.optJSONObject("zoneSince")
            Person(
                p.optString("id"),
                p.optString("name").ifBlank { "（名前なし）" },
                p.optLong("lastSeen"),
                (0 until z.length()).map { z.getString(it) },
                since?.keys()?.asSequence()?.associateWith { since.optLong(it) * 1000 } ?: emptyMap(),
            )
        }.sortedBy { it.name }
        val zonesJson = json.optJSONArray("zones") ?: JSONArray()
        val zones = (0 until zonesJson.length()).map { zonesJson.getJSONObject(it) }
            .map { Zone(it.optString("id"), it.optString("name", "?"), it.optInt("people")) }
            .sortedBy { it.name }
        val deptJson = json.optJSONArray("departments") ?: JSONArray()
        val departments = (0 until deptJson.length()).map { deptJson.getJSONObject(it) }
            .map { DeptStat(it.optString("name"), it.optInt("present"), it.optInt("total")) }

        // 会議室の判定：Exchange の会議室と同じ名前のゾーン。Teams 未連携ならゾーン名のキーワードで判定
        val roomZones = zones.filter { z ->
            TeamsCalendar.isMeetingRoom(z.name) ?: roomKeywords.any { z.name.contains(it, ignoreCase = true) }
        }
        val rooms = roomZones.map { z ->
            val inRoom = people.filter { z.id in it.zoneIds }
            val m = TeamsCalendar.latest.firstOrNull { it.isAroundNow(now) && it.isHeldIn(z.name) }
            val booking = m?.let { Booking(it.start, it.end, it.subject) } ?: TeamsCalendar.bookingNow(z.name, now)
            val invitees = m?.peopleExcept(z.name).orEmpty()
            val attendees = invitees.map { who ->
                val p = inRoom.firstOrNull { samePerson(it.name, who) }
                Attendee(who, m?.participantEmails?.get(who), p?.let { it.zoneSince[z.id] ?: it.lastSeen * 1000 })
            }
            RoomStatus(
                name = z.name,
                people = maxOf(z.people, inRoom.size),
                meeting = m?.let { MeetingInfo(it.subject, it.start, it.end, invitees.size, it.joinUrl) },
                booking = booking,
                present = attendees.filter { it.since != null },
                absent = attendees.filter { it.since == null },
                entries = inRoom.mapNotNull { p -> p.zoneSince[z.id]?.let { Triple(it, p.name, "入室") } }
                    .sortedByDescending { it.first },
            )
        }
        return UsageSnapshot(
            departments = departments,
            presentCount = people.size,
            employeeCount = employeeCount,
            rooms = rooms,
            zones = zones.map { ZoneCount(it.name, it.people) },
            people = people.map { it.name },
            updatedAt = now,
            teamsNote = if (!TeamsCalendar.isConfigured) "Teams 連携が設定されていません" else null,
        )
    }

    private fun samePerson(a: String, b: String): Boolean {
        fun norm(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC)
            .replace(Regex("\\s+"), "").lowercase(Locale.ROOT)
        return norm(a) == norm(b)
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    /** Teams 未連携のときに会議室とみなすゾーン名のキーワード（カンマ区切り。既定：会議室, Conference, Meeting, Room） */
    private val roomKeywords = BuildConfig.ROOM_KEYWORD.split(',', '、').map { it.trim() }.filter { it.isNotEmpty() }

    // ---------------------------------------------------------------- 表示

    private lateinit var content: LinearLayout

    private fun render(s: UsageSnapshot) {
        UsageRepository.latest = s
        txtError.visibility = View.GONE
        val now = System.currentTimeMillis()
        content.removeAllViews()

        // 部署ごとの出社率（部署の設定がなければ全体の出社率）
        val dept = ui.section(content, "部署ごとの出社率")
        if (s.departments.isNotEmpty()) {
            s.departments.forEach { d -> dept.addView(deptRow(d)) }
        } else {
            val total = s.employeeCount
            dept.addView(
                if (total > 0) deptRow(DeptStat("全体", s.presentCount, total))
                else ui.row("在席中", "${s.presentCount} 人", UiKit.BRAND)
            )
            dept.addView(ui.note("部署ごとに出すには、サーバー設定 DEPARTMENTS に「営業:5,技術:6」のように入れてください"))
        }

        // 会議室の使用率と、予約あり・未入室
        val rooms = s.rooms
        val inUse = rooms.count { it.isBusy }
        val noShow = rooms.filter { it.isNoShow(now) }
        val kpis = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        kpis.addView(
            kpiCard("会議室の使用率", if (rooms.isEmpty()) "—" else "${inUse * 100 / rooms.size}%",
                if (rooms.isEmpty()) "会議室のゾーンがありません" else "使用中 $inUse / ${rooms.size} 室", UiKit.BRAND),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = ui.dp(6) },
        )
        kpis.addView(
            kpiCard("予約あり・未入室", "${noShow.size} 室", "空予約の可能性", UiKit.ORANGE),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = ui.dp(6) },
        )
        content.addView(kpis, ui.matchWrap(bottom = 12))

        // まもなく空く会議室
        val soon = ui.section(content, "まもなく空く会議室", "⏱")
        if (noShow.isEmpty()) soon.addView(ui.note("予約されたまま使われていない会議室はありません"))
        noShow.sortedBy { it.releaseAt() }.forEach { r ->
            val left = ((r.releaseAt() ?: now) - now)
            val label = if (left > 0) "あと ${(left + 59_999) / 60_000}分で解放" else "解放できます"
            soon.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, ui.dp(6), 0, ui.dp(6))
                addView(ui.text(r.name, 14f, UiKit.MAIN, bold = true))
                addView(ui.text("  予約者が未入室", 12f, UiKit.SUB), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(ui.chip(label))
            })
        }

        // 会議室の一覧（タップで出席者）
        val list = ui.section(content, "会議室")
        if (rooms.isEmpty()) list.addView(ui.note("会議室のゾーンがありません"))
        rooms.forEach { r ->
            val (value, color) = when {
                r.isBusy && r.meeting != null -> "使用中　${r.present.size.coerceAtLeast(r.people)} / ${r.meeting.invited}人" to UiKit.BUSY
                r.isBusy -> "使用中　${r.people}人" to UiKit.BUSY
                r.isNoShow(now) -> "予約あり・未入室" to UiKit.ORANGE
                else -> "空き" to UiKit.BRAND
            }
            list.addView(ui.row(r.name, value, color, onClick = { openRoom(r.name) }))
        }
        s.teamsNote?.let { list.addView(ui.note(it)) }

        // エリアごとの人数・在席者
        val zones = ui.section(content, "エリアごとの人数")
        if (s.zones.isEmpty()) zones.addView(ui.note("ゾーンがまだありません"))
        s.zones.forEach { z -> zones.addView(ui.row(z.name, "${z.people} 人", UiKit.SUB)) }

        val people = ui.section(content, "在席中の人")
        if (s.people.isEmpty()) people.addView(ui.note("いまアプリで見えている人はいません"))
        s.people.forEach { p -> people.addView(ui.row(p, "在席", UiKit.BRAND)) }

        txtUpdated.text = "最終更新 ${timeFormat.format(Date(now))}（${REFRESH_MS / 1000}秒ごとに更新）"
    }

    private fun deptRow(d: DeptStat): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, ui.dp(6), 0, ui.dp(6))
        val pct = if (d.total > 0) (d.present * 100 / d.total).coerceAtMost(100) else 0
        addView(ui.text(d.name, 14f), LinearLayout.LayoutParams(ui.dp(56), LinearLayout.LayoutParams.WRAP_CONTENT))
        addView(ui.bar(pct), LinearLayout.LayoutParams(0, ui.dp(8), 1f))
        addView(ui.text("$pct%", 14f, UiKit.BRAND, bold = true).apply { gravity = Gravity.END },
            LinearLayout.LayoutParams(ui.dp(52), LinearLayout.LayoutParams.WRAP_CONTENT))
        addView(ui.text("${d.present} / ${d.total}人", 12f, UiKit.SUB).apply { gravity = Gravity.END },
            LinearLayout.LayoutParams(ui.dp(64), LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun kpiCard(title: String, big: String, sub: String, color: Int): View = ui.panel().apply {
        addView(ui.text(title, 13f, UiKit.SUB))
        addView(ui.text(big, 32f, color, bold = true))
        addView(ui.text(sub, 12f, UiKit.SUB))
    }

    private fun openRoom(name: String) {
        startActivity(Intent(this, RoomDetailActivity::class.java).apply {
            putExtra(RoomDetailActivity.EXTRA_ROOM, name)
        })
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
        root.addView(ui.header(this, "利用状況"))

        body = LinearLayout(this).apply {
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
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(content, ui.matchWrap())
        txtUpdated = ui.text("読み込み中…", 12f, UiKit.SUB)
        body.addView(txtUpdated, ui.matchWrap())

        root.addView(ScrollView(this).apply { addView(body) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    companion object {
        const val EXTRA_SITE_ID = "site_id"
        const val EXTRA_MAP_ID = "map_id"
        const val EXTRA_EMPLOYEE_COUNT = "employee_count"
        private const val REFRESH_MS = 30_000L
    }
}
