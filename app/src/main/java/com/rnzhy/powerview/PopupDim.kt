package com.rnzhy.powerview

import android.graphics.drawable.ColorDrawable
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView

// 在打开弹窗的窗口上绘制遮罩，避免遮住独立窗口中的菜单、对话框和输入法。
// ViewOverlay 不处理触摸，点外部关闭仍由弹窗负责。
@Composable
internal fun DimBehindPopup() {
    val root = LocalView.current.rootView
    DisposableEffect(root) {
        val shade = ColorDrawable(0xB8000000.toInt())
        fun resize() = shade.setBounds(0, 0, root.width, root.height)
        val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> resize() }
        resize()
        root.addOnLayoutChangeListener(listener)
        root.overlay.add(shade)
        onDispose {
            root.overlay.remove(shade)
            root.removeOnLayoutChangeListener(listener)
        }
    }
}
