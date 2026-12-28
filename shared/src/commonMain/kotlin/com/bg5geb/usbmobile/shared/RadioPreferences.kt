package com.bg5geb.usbmobile.shared

/** 内置解码模式。NONE 只显示频谱，没有解码时隙。 */
enum class DigitalMode(val periodSeconds: Int) {
    NONE(0),
    FT8(15),
}

/** 频谱横轴的显示宽度，不改变电台频率或 USB 采样率。 */
object SpectrumWidth {
    const val minimumHz = 2500
    const val maximumHz = 5000
    const val defaultHz = 3500

    fun parseHz(input: String): Int? =
        input.trim().toIntOrNull()?.takeIf { it in minimumHz..maximumHz }
}
