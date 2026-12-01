package io.github.rtsblood.disbox.util

/** Turns page-provided names into safe single-segment file names. */
object FileNames {
    const val FALLBACK = "download"
    private const val MAX_LENGTH = 200
    private val FORBIDDEN = Regex("[\\u0000-\\u001f\\u007f/\\\\:*?\"<>|]")

    fun sanitize(name: String?, fallback: String = FALLBACK): String {
        val cleaned = name.orEmpty()
            .replace(FORBIDDEN, "_")
            .trim()
            .trimStart('.')
            .trim()
        val candidate = cleaned.ifEmpty { fallback }
        if (candidate.length <= MAX_LENGTH) return candidate
        val extension = candidate.substringAfterLast('.', "")
        return if (extension.length in 1..16) {
            candidate.take(MAX_LENGTH - extension.length - 1).trimEnd() + "." + extension
        } else {
            candidate.take(MAX_LENGTH)
        }
    }
}
