package jp.demo.mistlocation

import android.graphics.PointF

/**
 * Mist のゾーンの形（メートル単位）。中継サーバー（GET /api/floor）から受け取り、マップ画像の上に重ねる。
 */
data class FloorZone(val name: String, val polygon: List<PointF>) {
    fun contains(x: Float, y: Float): Boolean {
        var inside = false
        var j = polygon.size - 1
        for (i in polygon.indices) {
            val a = polygon[i]
            val b = polygon[j]
            if ((a.y > y) != (b.y > y) && x < (b.x - a.x) * (y - a.y) / (b.y - a.y) + a.x) inside = !inside
            j = i
        }
        return inside
    }

    val center: PointF
        get() = PointF(polygon.map { it.x }.average().toFloat(), polygon.map { it.y }.average().toFloat())

    val top: Float get() = polygon.minOf { it.y }
    val left: Float get() = polygon.minOf { it.x }

    companion object {
        fun rect(name: String, l: Float, t: Float, r: Float, b: Float) =
            FloorZone(name, listOf(PointF(l, t), PointF(r, t), PointF(r, b), PointF(l, b)))
    }
}

/** フロア図の上に置く印（備品など） */
data class MapMarker(
    val id: String,
    val x: Float,
    val y: Float,
    val kind: AssetKind,
    val selected: Boolean = false,
)

enum class AssetKind { DISPLAY, CAMERA, SPEAKER, LAPTOP, OTHER;

    companion object {
        /** 備品の名前から絵柄を決める */
        fun guess(name: String): AssetKind = when {
            listOf("ディスプレイ", "モニタ", "テレビ", "TV", "Display").any { name.contains(it, true) } -> DISPLAY
            listOf("カメラ", "Camera").any { name.contains(it, true) } -> CAMERA
            listOf("スピーカー", "マイク", "Speaker").any { name.contains(it, true) } -> SPEAKER
            listOf("PC", "パソコン", "ノート", "Laptop", "タブレット").any { name.contains(it, true) } -> LAPTOP
            else -> OTHER
        }
    }
}

/** BLE タグを付けた備品（Asset Visibility）。位置はメートル */
data class AssetItem(
    val id: String,
    val name: String,
    val x: Float?,
    val y: Float?,
    val zone: String,
    val lastSeen: Long,
    val onMap: Boolean,
) {
    val kind: AssetKind get() = AssetKind.guess(name)
}
