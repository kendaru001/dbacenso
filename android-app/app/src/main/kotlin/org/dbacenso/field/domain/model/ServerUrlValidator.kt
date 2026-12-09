package org.dbacenso.field.domain.model

import java.net.URI

/**
 * Valida la URL del backend antes de registrar dispositivos en campo.
 * En builds `release`, exige HTTPS estricto para proteger credenciales y datos GPS.
 */
object ServerUrlValidator {
    fun validate(rawUrl: String, isDebugBuild: Boolean): String? {
        val cleaned = rawUrl.trim()
        if (cleaned.isBlank()) {
            return "Ingresa la URL del servidor"
        }

        val parsed = runCatching { URI(cleaned) }.getOrNull()
        val scheme = parsed?.scheme?.lowercase()
        val host = parsed?.host

        if (parsed == null || scheme.isNullOrBlank() || host.isNullOrBlank()) {
            return "Ingresa una URL válida (ej. https://censo.altamira.gob.mx)"
        }

        return when {
            !isDebugBuild && scheme != "https" ->
                "En versión de producción la URL del servidor debe usar HTTPS (https://...)"
            isDebugBuild && scheme !in setOf("http", "https") ->
                "La URL del servidor debe usar http:// o https://"
            else -> null
        }
    }
}
