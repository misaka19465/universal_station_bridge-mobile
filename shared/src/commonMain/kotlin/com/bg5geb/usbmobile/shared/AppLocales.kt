package com.bg5geb.usbmobile.shared

/** 两端资源目录支持的 BCP 47 语言标签。具体语言匹配和回退由系统负责。 */
object AppLocales {
    const val fallback = "en"
    val supported = listOf(fallback, "zh-Hans")
}
