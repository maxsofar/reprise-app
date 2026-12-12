package dev.reprise.desktop

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference

internal interface Dwmapi : Library {
    fun DwmSetWindowAttribute(hwnd: Pointer, attribute: Int, value: IntByReference, size: Int): Int
}

/**
 * Makes the Windows title bar black with white text, so it reads as part of the app (the window keeps its
 * resizing, snapping and buttons). Older Windows ignores the colour settings and keeps a dark bar.
 */
fun darkTitleBar(handle: Long) {
    if (!isWindows || handle == 0L) return
    runCatching {
        val dwm = Native.load("dwmapi", Dwmapi::class.java)
        val hwnd = Pointer(handle)
        fun set(attribute: Int, value: Int) = dwm.DwmSetWindowAttribute(hwnd, attribute, IntByReference(value), 4)
        set(20, 1) // DWMWA_USE_IMMERSIVE_DARK_MODE: dark buttons
        set(34, 0x000000) // DWMWA_BORDER_COLOR (Windows 11)
        set(35, 0x000000) // DWMWA_CAPTION_COLOR (Windows 11)
        set(36, 0xFFFFFF) // DWMWA_TEXT_COLOR (Windows 11)
    }
}
