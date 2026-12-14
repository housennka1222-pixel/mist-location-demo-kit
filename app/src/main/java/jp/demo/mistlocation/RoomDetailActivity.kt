package jp.demo.mistlocation

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 会議室の詳細：会議（Teams の予定）、出席率、招待者ごとの在室／未着、未着の人への Teams 連絡、入退室の記録。
 * データは利用状況画面が作ったもの（UsageRepository）を使う。
 */
class RoomDetailActivity : AppCompatActivity() {

    private lateinit var ui: UiKit
    private val hhmm = SimpleDateFormat("HH:mm", Locale.JAPAN)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = UiKit(this)
        val name = intent.getStringExtra(EXTRA_ROOM) ?: ""
        val room = UsageRepository.latest?.rooms?.firstOrNull { it.name == name }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(UiKit.BG)
        }
        root.addView(ui.header(this, name, backArrow = true))
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24))
        }
        if (room == null) body.addView(ui.note("この会議室の情報がありません。利用状況画面から開き直してください。"))
        else fill(body, room)
        root.addView(ScrollView(this).apply { addView(body) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        SystemBars.fit(root)
    }

    private fun fill(body: LinearLayout, r: RoomStatus) {
        val now = System.currentTimeMillis()
        val m = r.meeting

        // 会議
        val card = ui.panel()
        if (m != null) {
            card.addView(ui.text("📅 ${m.subject}", 16f, UiKit.MAIN, bold = true))
            card.addView(ui.text("${hhmm.format(Date(m.start))}–${hhmm.format(Date(m.end))} ・ Teams で招待 ${m.invited} 人", 12f, UiKit.SUB))
        } else if (r.booking != null) {
            card.addView(ui.text("📅 ${r.booking.subject ?: "予約あり"}", 16f, UiKit.MAIN, bold = true))
            card.addView(ui.text("${hhmm.format(Date(r.booking.start))}–${hhmm.format(Date(r.booking.end))}", 12f, UiKit.SUB))
            if (r.isNoShow(now)) {
                val left = (r.releaseAt() ?: now) - now
                card.addView(ui.chip(if (left > 0) "予約者が未入室 ・ あと ${(left + 59_999) / 60_000}分で解放" else "予約者が未入室 ・ 解放できます"),
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(6) })
            }
            card.addView(ui.note("出席者は、自分が招待されている会議のときだけ表示できます"))
        } else {
            card.addView(ui.text(if (r.isBusy) "予約なしで使用中（${r.people}人）" else "いまは予約がありません", 15f, UiKit.MAIN, bold = true))
        }
        body.addView(card, ui.matchWrap(bottom = 12))

        if (m != null) {
            // 出席率
            val total = r.present.size + r.absent.size
            val pct = if (total > 0) r.present.size * 100 / total else 0
            val rate = ui.panel()
            rate.addView(ui.text("出席率", 13f, UiKit.SUB))
            rate.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.BOTTOM
                addView(ui.text("$pct%", 32f, UiKit.BRAND, bold = true), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(ui.text("${r.present.size} / $total 人が在室", 13f, UiKit.MAIN, bold = true))
            })
            rate.addView(ui.bar(pct), ui.matchWrap(top = 6))
            body.addView(rate, ui.matchWrap(bottom = 12))

            // 出席者
            val list = ui.section(body, "出席者（Teams の招待者）")
            (r.present.sortedBy { it.since } + r.absent).forEach { a ->
                list.addView(attendeeRow(a))
            }

            if (r.absent.isNotEmpty()) {
                body.addView(Button(this, null, android.R.attr.borderlessButtonStyle).apply {
                    text = "未着の人に Teams で連絡"
                    setTextColor(UiKit.TEAMS)
                    background = ui.rounded(Color.WHITE, 22, UiKit.TEAMS)
                    setOnClickListener { contactAbsent(r, m) }
                }, ui.matchWrap(bottom = 12))
            }
        }

        // 入退室の記録
        val log = ui.section(body, "入退室の記録")
        if (r.entries.isEmpty()) log.addView(ui.note("記録はまだありません"))
        r.entries.forEach { (t, who, what) -> log.addView(ui.text("${hhmm.format(Date(t))}　$who　$what", 13f, UiKit.SUB).apply { setPadding(0, ui.dp(3), 0, ui.dp(3)) }) }
    }

    private fun attendeeRow(a: Attendee): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, ui.dp(6), 0, ui.dp(6))
        val initial = a.name.trim().split(Regex("[\\s\\u3000]+")).last().take(1)
        addView(ui.text(initial, 12f, UiKit.BRAND, bold = true).apply {
            gravity = Gravity.CENTER
            background = ui.rounded(UiKit.GREEN_BG, 14)
        }, LinearLayout.LayoutParams(ui.dp(28), ui.dp(28)).apply { marginEnd = ui.dp(10) })
        addView(ui.text(a.name, 14f), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (a.since != null) {
            addView(ui.text("在室", 13f, UiKit.BRAND, bold = true))
            addView(ui.text("　${hhmm.format(Date(a.since))}〜", 13f, UiKit.BRAND))
        } else {
            addView(ui.text("未着", 13f, UiKit.SUB, bold = true))
        }
    }

    /** 未着の人と Teams のチャットを開く（ディープリンク。メッセージは下書きとして入る） */
    private fun contactAbsent(r: RoomStatus, m: MeetingInfo) {
        val emails = r.absent.mapNotNull { it.email }
        if (emails.isEmpty()) {
            Toast.makeText(this, "未着の人のメールアドレスが分かりません", Toast.LENGTH_SHORT).show()
            return
        }
        val msg = "「${m.subject}」（${r.name}）が始まっています。参加できますか？"
        val url = "https://teams.microsoft.com/l/chat/0/0?users=${emails.joinToString(",") { enc(it) }}&message=${enc(msg)}"
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Toast.makeText(this, "Teams を開けませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    companion object {
        const val EXTRA_ROOM = "room"
    }
}
