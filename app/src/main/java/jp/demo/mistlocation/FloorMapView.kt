package jp.demo.mistlocation

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import kotlin.math.hypot
import kotlin.math.min

/**
 * フロアマップを描く View。
 *
 * Mist のフロアマップ画像（setMap）の上に、ゾーンの枠（入っている部屋は緑に光る）、自分の位置（青い点）と名前・軌跡、
 * 備品の印を重ねる。Mist SDK の位置はマップ原点（左上）からのメートル値で届くので、
 * 画像上のピクセル = メートル × ppm（pixels per meter）で変換する。
 */
class FloorMapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var bitmap: Bitmap? = null
    private var ppm: Double = 0.0              // 元画像の 1m あたりのピクセル数
    private var sourceWidthPx: Double = 0.0    // Mist に登録された元画像の幅（px）

    var personName: String = ""
        set(value) { field = value; invalidate() }

    var showTrail: Boolean = true
        set(value) { field = value; invalidate() }

    /** 自分の位置を描くか（備品の画面ではオフ） */
    var showPerson: Boolean = true
        set(value) { field = value; invalidate() }

    /** ゾーンの形（中継サーバーから受け取る） */
    var zones: List<FloorZone> = emptyList()
        set(value) { field = value; invalidate() }

    /** 緑に光らせる部屋（いま入っているゾーン、選んだ備品のある部屋） */
    var highlightZone: String? = null
        set(value) { field = value; invalidate() }

    /** 部屋名などの文字を小さくする（小さな地図用） */
    var compact: Boolean = false
        set(value) { field = value; updateTextSizes(); invalidate() }

    var markers: List<MapMarker> = emptyList()
        set(value) { field = value; invalidate() }

    /** 備品の印をタップしたとき */
    var onMarkerClick: ((MapMarker) -> Unit)? = null

    // 現在表示している位置（メートル）。アニメーションで補間する
    private var curX = Float.NaN
    private var curY = Float.NaN
    private var moveAnimator: ValueAnimator? = null
    private val trail = ArrayDeque<PointF>()

    private var pulse = 0f
    private val pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1600
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            pulse = it.animatedValue as Float
            invalidate()
        }
    }

    private val density = resources.displayMetrics.density
    private val green = Color.parseColor("#0B6E4F")
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dotColor = Color.parseColor("#1A73E8")
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = dotColor }
    private val dotBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = dotColor }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = dotColor }
    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E61F2328") }
    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        isFakeBoldText = true
    }
    private val roomOverlayStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#800B6E4F"); style = Paint.Style.STROKE; strokeWidth = 1.2f * density
    }
    private val hiOverlayFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#550B6E4F") }
    private val hiStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = green; style = Paint.Style.STROKE; strokeWidth = 2.5f * density
    }
    private val roomLabel = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#5F6B76") }
    private val markerBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; setShadowLayer(3f * density, 0f, 1f * density, Color.parseColor("#33000000"))
    }
    private val markerHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#330B6E4F") }
    private val markerBadge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = green }
    private val icons = HashMap<AssetKind, android.graphics.drawable.Drawable?>()

    init {
        updateTextSizes()
        setLayerType(LAYER_TYPE_SOFTWARE, null) // 影（setShadowLayer）を描くため
    }

    private fun updateTextSizes() {
        labelTextPaint.textSize = (if (compact) 10f else 13f) * density
        roomLabel.textSize = (if (compact) 8f else 11f) * density
    }

    fun setMap(bmp: Bitmap, pixelsPerMeter: Double, mapWidthPx: Double) {
        bitmap = bmp
        ppm = pixelsPerMeter
        sourceWidthPx = if (mapWidthPx > 0) mapWidthPx else bmp.width.toDouble()
        resetPosition()
    }

    private fun resetPosition() {
        moveAnimator?.cancel()
        curX = Float.NaN
        curY = Float.NaN
        trail.clear()
        invalidate()
    }

    fun hasMap(): Boolean = bitmap != null

    fun updateLocation(xMeters: Double, yMeters: Double, animateMs: Long = 700) {
        val tx = xMeters.toFloat()
        val ty = yMeters.toFloat()
        if (showTrail && !curX.isNaN()) {
            trail.addLast(PointF(curX, curY))
            while (trail.size > MAX_TRAIL) trail.removeFirst()
        }
        if (curX.isNaN()) {
            curX = tx
            curY = ty
            invalidate()
        } else {
            val fromX = curX
            val fromY = curY
            moveAnimator?.cancel()
            moveAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = animateMs
                interpolator = if (animateMs < 700) LinearInterpolator() else DecelerateInterpolator()
                addUpdateListener {
                    val f = it.animatedValue as Float
                    curX = fromX + (tx - fromX) * f
                    curY = fromY + (ty - fromY) * f
                    invalidate()
                }
                start()
            }
        }
        if (!pulseAnimator.isStarted) pulseAnimator.start()
    }

    fun clearPosition() = resetPosition()

    fun clearTrail() {
        trail.clear()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        pulseAnimator.cancel()
        moveAnimator?.cancel()
    }

    // ---------------------------------------------------------------- 座標変換

    /** メートル → 画面のピクセル。描けないときは null */
    private inner class Transform(val left: Float, val top: Float, val pxPerM: Float, val drawW: Float, val drawH: Float) {
        fun x(m: Float) = left + m * pxPerM
        fun y(m: Float) = top + m * pxPerM
        fun pt(p: PointF) = PointF(x(p.x), y(p.y))
    }

    private fun transform(): Transform? {
        val bmp = bitmap ?: return null
        val scale = min(width / bmp.width.toFloat(), height / bmp.height.toFloat())
        val dw = bmp.width * scale
        val dh = bmp.height * scale
        // 端末のメモリ都合で縮小読み込みした場合の補正
        val sampleRatio = bmp.width / sourceWidthPx
        val pxPerM = if (ppm > 0) (ppm * sampleRatio * scale).toFloat() else 0f
        return Transform((width - dw) / 2f, (height - dh) / 2f, pxPerM, dw, dh)
    }

    // ---------------------------------------------------------------- 描画

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val t = transform() ?: return
        val bmp = bitmap ?: return
        canvas.drawBitmap(bmp, null, RectF(t.left, t.top, t.left + t.drawW, t.top + t.drawH), bitmapPaint)
        if (t.pxPerM <= 0f) return

        drawZones(canvas, t)
        markers.forEach { drawMarker(canvas, t, it) }
        if (showPerson && !curX.isNaN()) drawPerson(canvas, t)
    }

    private fun zonePath(t: Transform, z: FloorZone): Path = Path().apply {
        z.polygon.forEachIndexed { i, p -> if (i == 0) moveTo(t.x(p.x), t.y(p.y)) else lineTo(t.x(p.x), t.y(p.y)) }
        close()
    }

    private fun drawZones(canvas: Canvas, t: Transform) {
        zones.forEach { z ->
            val hi = highlightZone != null && TeamsCalendar.sameName(z.name, highlightZone!!)
            val path = zonePath(t, z)
            if (hi) canvas.drawPath(path, hiOverlayFill)
            canvas.drawPath(path, if (hi) hiStroke else roomOverlayStroke)
            if (hi) {
                roomLabel.color = if (hi) green else Color.parseColor("#5F6B76")
                roomLabel.isFakeBoldText = hi
                val pad = (if (compact) 3f else 6f) * density
                canvas.drawText(z.name, t.x(z.left) + pad, t.y(z.top) + pad - roomLabel.fontMetrics.ascent, roomLabel)
            }
        }
    }

    private fun markerRect(t: Transform, m: MapMarker): RectF {
        val half = (if (compact) 11f else 16f) * density
        val cx = t.x(m.x)
        val cy = t.y(m.y)
        return RectF(cx - half, cy - half, cx + half, cy + half)
    }

    private fun drawMarker(canvas: Canvas, t: Transform, m: MapMarker) {
        val r = markerRect(t, m)
        val corner = 7f * density
        if (m.selected) {
            canvas.drawCircle(r.centerX(), r.centerY(), r.width() * (0.95f + pulse * 0.25f), markerHalo)
        }
        canvas.drawRoundRect(r, corner, corner, markerBg)
        val icon = icons.getOrPut(m.kind) { ContextCompat.getDrawable(context, iconRes(m.kind))?.mutate() }
        if (icon != null) {
            val inset = r.width() * 0.2f
            icon.setBounds((r.left + inset).toInt(), (r.top + inset).toInt(), (r.right - inset).toInt(), (r.bottom - inset).toInt())
            icon.draw(canvas)
        }
        canvas.drawCircle(r.right - 1f * density, r.top + 1f * density, (if (compact) 3.5f else 5f) * density, markerBadge)
    }

    private fun iconRes(k: AssetKind) = when (k) {
        AssetKind.DISPLAY -> R.drawable.ic_asset_display
        AssetKind.CAMERA -> R.drawable.ic_asset_camera
        AssetKind.SPEAKER -> R.drawable.ic_asset_speaker
        AssetKind.LAPTOP -> R.drawable.ic_asset_laptop
        AssetKind.OTHER -> R.drawable.ic_asset_tag
    }

    private fun drawPerson(canvas: Canvas, t: Transform) {
        if (showTrail) {
            trail.forEachIndexed { i, p ->
                trailPaint.alpha = (40 + 160 * i / MAX_TRAIL.toFloat()).toInt()
                canvas.drawCircle(t.x(p.x), t.y(p.y), 3.5f * density, trailPaint)
            }
        }

        val c = PointF(t.x(curX), t.y(curY))
        val dotR = 9f * density

        // 波紋
        haloPaint.alpha = ((1f - pulse) * 90).toInt()
        canvas.drawCircle(c.x, c.y, dotR + pulse * 28f * density, haloPaint)
        // 本体
        canvas.drawCircle(c.x, c.y, dotR, dotPaint)
        canvas.drawCircle(c.x, c.y, dotR, dotBorderPaint)

        // 名前ラベル
        if (personName.isNotBlank()) {
            val padH = 8f * density
            val padV = 5f * density
            val textW = labelTextPaint.measureText(personName)
            val fm = labelTextPaint.fontMetrics
            val textH = fm.descent - fm.ascent
            val boxW = textW + padH * 2
            val boxH = textH + padV * 2
            var bx = c.x - boxW / 2f
            bx = bx.coerceIn(0f, (width - boxW).coerceAtLeast(0f))
            var by = c.y - dotR - 10f * density - boxH
            if (by < 0f) by = c.y + dotR + 10f * density
            val r = 8f * density
            canvas.drawRoundRect(RectF(bx, by, bx + boxW, by + boxH), r, r, labelBgPaint)
            canvas.drawText(personName, bx + padH, by + padV - fm.ascent, labelTextPaint)
        }
    }

    // ---------------------------------------------------------------- タップ

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val cb = onMarkerClick ?: return super.onTouchEvent(event)
        if (markers.isEmpty()) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_UP -> {
                val t = transform() ?: return true
                val hit = markers.minByOrNull { m ->
                    val r = markerRect(t, m)
                    hypot(r.centerX() - event.x, r.centerY() - event.y)
                } ?: return true
                val r = markerRect(t, hit)
                if (hypot(r.centerX() - event.x, r.centerY() - event.y) <= r.width()) {
                    performClick()
                    cb(hit)
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()

    private companion object {
        const val MAX_TRAIL = 40
    }
}
