package io.github.rtsblood.disbox.util

/** MIME type helpers for names and hints coming from the page. */
object MimeTypes {
    const val OCTET_STREAM = "application/octet-stream"
    private val ESSENCE = Regex("[a-z0-9][a-z0-9!#$&^_.+-]{0,126}/[a-z0-9][a-z0-9!#$&^_.+-]{0,126}")

    /** Lowercased `type/subtype` without parameters, or `null` when malformed or wildcard. */
    fun normalize(value: String?): String? =
        value?.substringBefore(';')?.trim()?.lowercase()?.takeIf { ESSENCE.matches(it) }

    /** Best type for saving [fileName]: an explicit hint wins over the extension lookup. */
    fun forFileName(fileName: String, hint: String?, byExtension: (String) -> String?): String {
        if (hint != null && hint != OCTET_STREAM) return hint
        val extension = fileName.substringAfterLast('.', "").lowercase()
        val fromExtension = extension.takeIf { it.isNotEmpty() }?.let(byExtension)?.let(::normalize)
        return fromExtension ?: hint ?: OCTET_STREAM
    }
}
