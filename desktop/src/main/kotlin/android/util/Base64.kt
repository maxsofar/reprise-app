package android.util

/** The one part of Android's Base64 the shared code uses, on the desktop. */
object Base64 {
    const val NO_WRAP = 2
    fun encodeToString(input: ByteArray, flags: Int): String = java.util.Base64.getEncoder().encodeToString(input)
}
