package jp.demo.mistlocation

import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Android 15 以降（targetSdk 35+）は画面が端から端まで広がり、ステータスバー（時計・電池の列）の下にも
 * アプリが描かれる。そのままだとヘッダーのボタンがステータスバーに重なって押せないので、
 * ヘッダー（root の最初の子）の上にステータスバーの高さ、root の下にナビゲーションバーの高さの余白を入れる。
 * ヘッダーの緑はステータスバーの裏まで伸びる。
 */
object SystemBars {
    fun fit(root: ViewGroup) {
        val header = root.getChildAt(0) ?: return
        val headerTop = header.paddingTop
        val rootBottom = root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            header.setPadding(header.paddingLeft, headerTop + bars.top, header.paddingRight, header.paddingBottom)
            root.setPadding(bars.left, root.paddingTop, bars.right, rootBottom + bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }
}
