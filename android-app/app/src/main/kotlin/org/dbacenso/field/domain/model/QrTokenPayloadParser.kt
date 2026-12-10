package org.dbacenso.field.domain.model

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/** Resultado de parsear un QR o deep link de vinculación (`censo://reg`, URL `/campo`, o código de 6 caracteres). */
data class QrActivationPayload(
    val token: String,
    val apiUrl: String? = null,
)

object QrTokenPayloadParser {
    private val TOKEN_REGEX = Regex("^[A-Z0-9]{6}$")

    fun parse(raw: String): QrActivationPayload? {
        val clean = raw.trim()
        if (clean.isEmpty()) return null

        if (TOKEN_REGEX.matches(clean.uppercase())) {
            return QrActivationPayload(token = clean.uppercase(), apiUrl = null)
        }

        val uri = runCatching { URI(clean) }.getOrNull() ?: return null
        val params = parseQueryParams(uri.rawQuery)

        val candidateToken = (params["token"] ?: params["code"] ?: extractTrailingSegment(uri.path))
            ?.trim()
            ?.uppercase()
            ?.takeIf { TOKEN_REGEX.matches(it) }
            ?: return null

        val rawApi = (params["api"] ?: params["server"] ?: params["base_url"])?.trim()?.trimEnd('/')
        val validApi = rawApi?.takeIf { candidate ->
            val apiUri = runCatching { URI(candidate) }.getOrNull()
            val scheme = apiUri?.scheme?.lowercase()
            scheme in setOf("http", "https") && !apiUri?.host.isNullOrBlank()
        }

        return QrActivationPayload(
            token = candidateToken,
            apiUrl = validApi,
        )
    }

    private fun extractTrailingSegment(path: String?): String? {
        val seg = path?.trim('/')?.substringAfterLast('/')?.trim().orEmpty()
        return seg.takeIf { TOKEN_REGEX.matches(it.uppercase()) }
    }

    private fun parseQueryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val idx = pair.indexOf('=')
            val key = if (idx >= 0) pair.substring(0, idx) else pair
            val value = if (idx >= 0) pair.substring(idx + 1) else ""
            val decKey = URLDecoder.decode(key, StandardCharsets.UTF_8.name()).lowercase()
            val decVal = URLDecoder.decode(value, StandardCharsets.UTF_8.name())
            if (decKey.isNotEmpty() && decVal.isNotEmpty()) {
                out[decKey] = decVal
            }
        }
        return out
    }
}
