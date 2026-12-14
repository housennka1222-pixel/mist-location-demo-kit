package jp.demo.mistlocation

import android.graphics.Bitmap

/**
 * メイン画面で読み込んだフロアマップを、ほかの画面（備品の場所など）でも使うための置き場。
 */
object MapHolder {
    @Volatile var bitmap: Bitmap? = null
    @Volatile var ppm: Double = 0.0
    @Volatile var widthPx: Double = 0.0
    @Volatile var siteId: String = ""
    @Volatile var mapId: String = ""
    @Volatile var mapName: String = ""
    /** サーバーから受け取ったゾーンの形 */
    @Volatile var zones: List<FloorZone> = emptyList()

    /** FloorMapView に、いま分かっているフロアを描かせる */
    fun applyTo(view: FloorMapView) {
        bitmap?.let { view.setMap(it, ppm, widthPx) }
        view.zones = zones
    }
}
