package no.aura.os.v2.simkl

import no.aura.compat.Base64

/** The few android.util.Base64 calls SimklV2Client makes, on the common Base64, so the client runs unchanged everywhere. */
internal object AndroidBase64 {
    const val DEFAULT = 0
    const val NO_PADDING = 1
    const val NO_WRAP = 2
    const val URL_SAFE = 8
    fun encodeToString(input: ByteArray, flags: Int): String {
        var e = if (flags and URL_SAFE != 0) Base64.getUrlEncoder() else Base64.getEncoder()
        if (flags and NO_PADDING != 0) e = e.withoutPadding()
        return e.encodeToString(input)
    }
    fun decode(input: String, flags: Int): ByteArray =
        (if (flags and URL_SAFE != 0) Base64.getUrlDecoder() else Base64.getDecoder()).decode(input)
}
