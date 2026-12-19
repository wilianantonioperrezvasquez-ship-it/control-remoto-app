package com.controlremoto.app

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.URLEncoder
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

data class ExecResult(val output: String, val code: Int, val cwd: String, val timedOut: Boolean)
data class FsEntry(val name: String, val dir: Boolean, val size: Long, val mtime: Long)
data class DirListing(val path: String, val parent: String?, val entries: List<FsEntry>)

class HttpFailure(val code: Int, message: String) : Exception(message) {
    val sessionExpired: Boolean get() = code == 401
}

private const val MAX_FRAME_BYTES = 12_000_000

/**
 * Cliente HTTPS con huella SHA-256 fijada.
 *
 * Mejora de latencia: la fábrica SSL y el verificador se crean UNA sola vez y se reutilizan en todas
 * las peticiones, y ya no se llama a disconnect() tras cada respuesta. Así Android mantiene viva la
 * conexión TLS (keep-alive) en lugar de repetir el saludo TLS completo en cada captura de pantalla.
 */
class RemoteClient(base: String, fingerprint: String) {
    val baseUrl: String = base.trim().trimEnd('/')
    val pin: String = extractFingerprint(fingerprint)
        ?: fingerprint.lowercase().filter { it in "0123456789abcdef" }

    private val cookies = LinkedHashMap<String, String>()
    @Volatile private var csrf: String = ""

    init {
        require(baseUrl.startsWith("https://", ignoreCase = true)) { "Usa HTTPS; HTTP no está permitido en esta app." }
        require(pin.length == 64) { "La huella SHA-256 debe tener 64 caracteres hexadecimales (tiene ${pin.length})." }
    }

    private val sslFactory: SSLSocketFactory by lazy {
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                if (chain.isEmpty()) throw CertificateException("El servidor no envió certificado.")
                if (sha256Hex(chain[0].encoded) != pin) {
                    throw CertificateException("La huella HTTPS no coincide. Revisa la huella en tu laptop.")
                }
            }
        }
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }.socketFactory
    }

    // El certificado es autofirmado y su identidad se comprueba por huella, no por nombre de host.
    private val hostVerifier = HostnameVerifier { _, _ -> true }

    private fun cookieHeader(): String? = synchronized(cookies) {
        if (cookies.isEmpty()) null else cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    fun cookieSnapshot(): Map<String, String> = synchronized(cookies) { LinkedHashMap(cookies) }

    private fun captureCookies(conn: HttpURLConnection) {
        val lists = conn.headerFields.entries.filter { it.key.equals("Set-Cookie", ignoreCase = true) }.flatMap { it.value }
        if (lists.isEmpty()) return
        synchronized(cookies) {
            for (header in lists) {
                val pair = header.substringBefore(';')
                val name = pair.substringBefore('=', "").trim()
                if (name.isNotEmpty()) cookies[name] = pair.substringAfter('=', "").trim()
            }
        }
    }

    private fun open(path: String, method: String, readTimeout: Int = 15000, json: Boolean = true): HttpsURLConnection {
        val conn = URL(baseUrl + path).openConnection() as HttpsURLConnection
        conn.connectTimeout = 7000
        conn.readTimeout = readTimeout
        conn.requestMethod = method
        conn.sslSocketFactory = sslFactory
        conn.hostnameVerifier = hostVerifier
        conn.useCaches = false
        cookieHeader()?.let { conn.setRequestProperty("Cookie", it) }
        if (method == "POST") {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", if (json) "application/json; charset=utf-8" else "application/octet-stream")
            if (csrf.isNotBlank()) conn.setRequestProperty("X-CSRF", csrf)
        }
        return conn
    }

    private fun call(path: String, method: String = "GET", payload: JSONObject? = null, readTimeout: Int = 15000): JSONObject {
        val conn = open(path, method, readTimeout)
        try {
            if (payload != null) conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            captureCookies(conn)
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val json = try { JSONObject(text) } catch (_: Exception) { JSONObject() }
            if (code !in 200..299) throw HttpFailure(code, json.optString("error").ifBlank { "Error HTTP $code" })
            return json
        } catch (e: Exception) {
            conn.disconnect()
            throw e
        }
    }

    fun login(password: String) {
        val result = call("/api/login", "POST", JSONObject().put("password", password))
        csrf = result.optString("csrf")
        if (cookieHeader() == null || csrf.isBlank()) throw IllegalStateException("El servidor no creó una sesión válida.")
        call("/api/me")
    }

    /** Descarga una captura de pantalla (JPEG/PNG tal como la entrega el servidor). */
    fun screen(): ByteArray {
        val conn = open("/api/remote/screen", "GET")
        try {
            val code = conn.responseCode
            captureCookies(conn)
            if (code !in 200..299) {
                val msg = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                val error = try { JSONObject(msg).optString("error") } catch (_: Exception) { "" }
                throw HttpFailure(code, error.ifBlank { "Error HTTP $code" })
            }
            val len = conn.contentLength
            val out = ByteArrayOutputStream(if (len in 1..MAX_FRAME_BYTES) len else 256 * 1024)
            conn.inputStream.use { input ->
                val buffer = ByteArray(32 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > MAX_FRAME_BYTES) throw IllegalStateException("La captura supera el tamaño permitido.")
                    out.write(buffer, 0, n)
                }
            }
            return out.toByteArray()
        } catch (e: Exception) {
            conn.disconnect()
            throw e
        }
    }

    /** Descarga una URL del propio servidor (con la sesión y la huella fijada) hacia [out]. */
    fun download(url: String, out: OutputStream): Long {
        require(url.startsWith("$baseUrl/")) { "Solo se pueden descargar archivos de tu propio servidor." }
        val conn = open(url.removePrefix(baseUrl), "GET")
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw HttpFailure(code, "Error HTTP $code")
            var total = 0L
            conn.inputStream.use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    total += n
                }
            }
            return total
        } catch (e: Exception) {
            conn.disconnect()
            throw e
        }
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    /** Ejecuta un comando en la laptop (bash). La carpeta actual se conserva entre comandos de la misma sesión. */
    fun exec(cmd: String, timeoutSec: Int = 60): ExecResult {
        val r = call("/api/exec", "POST", JSONObject().put("cmd", cmd).put("timeout", timeoutSec), readTimeout = (timeoutSec + 10) * 1000)
        return ExecResult(r.optString("output"), r.optInt("code"), r.optString("cwd"), r.optBoolean("timeout"))
    }

    fun listDir(path: String): DirListing {
        val r = call("/api/fs/list?path=" + enc(path))
        val arr = r.optJSONArray("entries")
        val items = ArrayList<FsEntry>()
        if (arr != null) for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            items.add(FsEntry(o.optString("name"), o.optBoolean("dir"), o.optLong("size"), o.optLong("mtime")))
        }
        return DirListing(r.optString("path"), if (r.isNull("parent")) null else r.optString("parent"), items)
    }

    /** op: "mkdir" (path = carpeta, name = nueva), "rename" (path, name), "delete" (path). */
    fun fsOp(op: String, path: String, name: String? = null) {
        val body = JSONObject().put("op", op).put("path", path)
        if (name != null) body.put("name", name)
        call("/api/fs/op", "POST", body)
    }

    fun downloadUrl(path: String): String = baseUrl + "/api/fs/download?path=" + enc(path)

    fun upload(dir: String, name: String, input: InputStream, length: Long) {
        val conn = open("/api/fs/upload?path=" + enc(dir) + "&name=" + enc(name), "POST", readTimeout = 600_000, json = false)
        try {
            conn.setFixedLengthStreamingMode(length)
            conn.outputStream.use { out -> input.copyTo(out, 64 * 1024) }
            val code = conn.responseCode
            captureCookies(conn)
            if (code !in 200..299) {
                val msg = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                val error = try { JSONObject(msg).optString("error") } catch (_: Exception) { "" }
                throw HttpFailure(code, error.ifBlank { "Error HTTP $code" })
            }
            conn.inputStream.use { it.readBytes() }
        } catch (e: Exception) {
            conn.disconnect()
            throw e
        }
    }

    fun metrics(): JSONObject = call("/api/metrics")

    fun action(data: JSONObject) { call("/api/remote/input", "POST", data) }
    fun loadNotes(): String = call("/api/notes").optString("content", "")
    fun saveNotes(content: String) { call("/api/notes", "POST", JSONObject().put("content", content)) }
    fun logout() {
        try { call("/api/logout", "POST", JSONObject()) } catch (_: Exception) {}
        synchronized(cookies) { cookies.clear() }
        csrf = ""
    }
}

/**
 * Lee la huella del certificado que presenta el servidor SIN enviar datos ni contraseña
 * (solo el saludo TLS). El usuario debe compararla con la de su laptop antes de aceptarla.
 */
fun probeFingerprint(base: String): String {
    val url = base.trim().trimEnd('/')
    require(url.startsWith("https://", ignoreCase = true)) { "Usa una dirección que empiece con https://" }
    val acceptAll = object : X509TrustManager {
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
    }
    val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(acceptAll), SecureRandom()) }
    val conn = URL(url).openConnection() as HttpsURLConnection
    conn.connectTimeout = 7000
    conn.readTimeout = 7000
    conn.sslSocketFactory = context.socketFactory
    conn.hostnameVerifier = HostnameVerifier { _, _ -> true }
    try {
        conn.connect()
        val cert = conn.serverCertificates.firstOrNull() as? X509Certificate
            ?: throw IllegalStateException("El servidor no envió certificado.")
        return sha256Hex(cert.encoded)
    } finally {
        conn.disconnect()
    }
}
