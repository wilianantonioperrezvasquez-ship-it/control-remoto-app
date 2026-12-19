package com.controlremoto.app

import java.security.MessageDigest

private val FINGERPRINT_REGEX = Regex("(?:[0-9A-Fa-f]{2}[:\\s-]?){32}")
private val URL_REGEX = Regex("https://[^\\s\"'<>]+", RegexOption.IGNORE_CASE)
private const val HEX_DIGITS = "0123456789abcdef"

/**
 * Busca una huella SHA-256 (32 pares hex, con o sin ":" / espacios) dentro de cualquier texto,
 * por ejemplo la línea completa "sha256 Fingerprint=64:30:61:...". Devuelve 64 hex en minúsculas o null.
 */
fun extractFingerprint(text: String): String? {
    for (match in FINGERPRINT_REGEX.findAll(text)) {
        val hex = match.value.filter { it != ':' && it != '-' && !it.isWhitespace() }.lowercase()
        if (hex.length == 64 && hex.all { it in HEX_DIGITS }) return hex
    }
    return null
}

fun extractUrl(text: String): String? =
    URL_REGEX.find(text)?.value?.trimEnd('/', '.', ',', ')')

/** Añade https:// y el puerto 8787 si el usuario los omitió. */
fun normalizeUrl(input: String): String {
    var t = input.trim().trimEnd('/')
    if (t.isEmpty()) return t
    if (!t.contains("://")) t = "https://$t"
    val hostPart = t.substringAfter("://")
    if (!Regex(":\\d+(/|\$)").containsMatchIn(hostPart)) t += ":8787"
    return t
}

/** 64:30:61:... en mayúsculas, en una sola línea. */
fun formatFingerprint(hex: String): String = hex.uppercase().chunked(2).joinToString(":")

/** Igual, pero en 4 líneas de 8 pares para compararla fácil con la pantalla de la laptop. */
fun formatFingerprintLines(hex: String): String =
    hex.uppercase().chunked(16).joinToString("\n") { line -> line.chunked(2).joinToString(":") }

fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
