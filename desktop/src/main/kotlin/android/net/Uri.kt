package android.net

import java.net.URI
import java.net.URLEncoder

/** The parts of Android's Uri the shared code uses, on the desktop. */
class Uri private constructor(private val uri: URI?) {
    val scheme: String? get() = uri?.scheme
    val host: String? get() = uri?.host
    val port: Int get() = uri?.port ?: -1
    val path: String? get() = uri?.path

    companion object {
        fun parse(text: String) = Uri(runCatching { URI(text) }.getOrNull())
        fun encode(text: String): String = URLEncoder.encode(text, "UTF-8").replace("+", "%20")
    }
}
