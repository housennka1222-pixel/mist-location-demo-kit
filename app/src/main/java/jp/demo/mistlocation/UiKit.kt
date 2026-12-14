package jp.demo.mistlocation

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** コードで画面を組み立てるための小さな部品集（利用状況・会議室・備品の画面で共通） */
class UiKit(private val context: Context) {

    fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()
    fun dpf(v: Float): Float = v * context.resources.displayMetrics.density

    fun text(
        s: CharSequence,
        sizeSp: Float = 14f,
        color: Int = MAIN,
        bold: Boolean = false,
    ): TextView = TextView(context).apply {
        text = s
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    /** 緑のヘッダー。backText を渡すと右に戻るボタン、backArrow なら左に「‹」 */
    fun header(activity: Activity, title: String, backArrow: Boolean = false, backText: String? = "戻る"): LinearLayout {
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(BRAND)
            setPadding(dp(if (backArrow) 4 else 16), dp(12), dp(8), dp(12))
        }
        if (backArrow) {
            header.addView(Button(context, null, android.R.attr.borderlessButtonStyle).apply {
                text = "‹"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                minWidth = dp(40)
                setPadding(0, 0, 0, 0)
                setOnClickListener { activity.finish() }
            }, LinearLayout.LayoutParams(dp(44), LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        header.addView(text(title, 18f, Color.WHITE, bold = true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (!backArrow && backText != null) {
            header.addView(Button(context, null, android.R.attr.borderlessButtonStyle).apply {
                text = backText
                setTextColor(Color.WHITE)
                setOnClickListener { activity.finish() }
            })
        }
        return header
    }

    fun panel(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = rounded(Color.WHITE, 12)
    }

    fun rounded(color: Int, radiusDp: Int, strokeColor: Int? = null): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dpf(radiusDp.toFloat())
        if (strokeColor != null) setStroke(dp(1), strokeColor)
    }

    /** 見出しつきのカード。中身を入れる LinearLayout を返す */
    fun section(parent: LinearLayout, title: String, icon: String? = null): LinearLayout {
        val card = panel()
        card.addView(text(listOfNotNull(icon, title).joinToString(" "), 14f, MAIN, bold = true))
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        card.addView(list, matchWrap(top = 6))
        parent.addView(card, matchWrap(bottom = 12))
        return list
    }

    /** 左に名前、右に値。onClick があれば右端に「›」 */
    fun row(label: String, value: String, color: Int, sub: String? = null, onClick: (() -> Unit)? = null): View =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(7), 0, dp(7))
            val left = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            left.addView(text(label, 14f, MAIN, bold = sub != null))
            if (sub != null) left.addView(text(sub, 12f, SUB))
            addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(text(value, 14f, color, bold = true))
            if (onClick != null) {
                addView(text("  ›", 18f, SUB))
                isClickable = true
                isFocusable = true
                val ta = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                foreground = ta.getDrawable(0)
                ta.recycle()
                setOnClickListener { onClick() }
            }
        }

    fun note(s: String): View = text(s, 13f, SUB).apply { setPadding(0, dp(6), 0, dp(6)) }

    /** オレンジ色の小さな札（「あと 8分で解放」など） */
    fun chip(s: String, fg: Int = ORANGE, bg: Int = ORANGE_BG): TextView = text(s, 12f, fg, bold = true).apply {
        setPadding(dp(8), dp(3), dp(8), dp(3))
        background = rounded(bg, 10)
    }

    /** 横棒グラフ（割合 0–100） */
    fun bar(percent: Int, color: Int = BRAND): View {
        val track = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(Color.parseColor("#E8ECEF"), 4)
        }
        val p = percent.coerceIn(0, 100)
        track.addView(View(context).apply { background = rounded(color, 4) },
            LinearLayout.LayoutParams(0, dp(8), p.toFloat().coerceAtLeast(0.001f)))
        track.addView(View(context), LinearLayout.LayoutParams(0, dp(8), (100 - p).toFloat().coerceAtLeast(0.001f)))
        return track
    }

    fun matchWrap(top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(top); bottomMargin = dp(bottom)
        }

    companion object {
        val BRAND = Color.parseColor("#0B6E4F")
        val MAIN = Color.parseColor("#1F2328")
        val SUB = Color.parseColor("#5F6B76")
        val BUSY = Color.parseColor("#C5221F")
        val ORANGE = Color.parseColor("#B45309")
        val ORANGE_BG = Color.parseColor("#FDECD3")
        val GREEN_BG = Color.parseColor("#E6F4EA")
        val TEAMS = Color.parseColor("#5B5FC7")
        val BG = Color.parseColor("#F4F6F8")
    }
}
