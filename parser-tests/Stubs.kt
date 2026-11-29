package com.choeh.promptcopier
class GalleryActivity { data class Item(val src: String, val label: String, val video: Boolean, val orig: String = src) }
object Store {
    fun trimOn(c: android.content.Context) = true
    fun startMark(c: android.content.Context) = ""
    fun endMark(c: android.content.Context) = ""
}
