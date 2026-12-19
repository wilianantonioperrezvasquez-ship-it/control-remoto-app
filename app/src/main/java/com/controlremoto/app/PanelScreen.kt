package com.controlremoto.app

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.net.http.SslCertificate
import android.net.http.SslError
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Panel web del servidor (archivos, terminal, aplicaciones, métricas) dentro de la app.
 * Solo acepta el certificado cuya huella SHA-256 coincide con la que fijaste, comparte la sesión
 * ya iniciada y no navega fuera de tu servidor.
 */
@Composable
fun rememberPanelWebView(client: RemoteClient, onStatus: (String) -> Unit): WebView {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val statusCb by rememberUpdatedState(onStatus)
    var chooserCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        chooserCallback?.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
        chooserCallback = null
    }

    val web = remember(client) {
        WebView(context).apply {
            setBackgroundColor(android.graphics.Color.parseColor("#101827"))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW

            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            client.cookieSnapshot().forEach { (name, value) ->
                cookieManager.setCookie(client.baseUrl, "$name=$value; Path=/; Secure")
            }
            cookieManager.flush()

            webViewClient = PinnedWebViewClient(client.pin, client.baseUrl)
            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?,
                ): Boolean {
                    chooserCallback?.onReceiveValue(null)
                    chooserCallback = filePathCallback
                    picker.launch("*/*")
                    return true
                }
            }
            setDownloadListener { url, _, contentDisposition, mimeType, _ ->
                if (!url.startsWith(client.baseUrl + "/")) {
                    statusCb("Esa descarga no es compatible.")
                    return@setDownloadListener
                }
                val name = URLUtil.guessFileName(url, contentDisposition, mimeType)
                statusCb("Descargando $name…")
                scope.launch {
                    try {
                        val where = withContext(Dispatchers.IO) { saveDownload(context, client, url, name, mimeType) }
                        statusCb("Guardado en $where: $name")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        statusCb("No se pudo descargar: ${e.message}")
                    }
                }
            }
            loadUrl(client.baseUrl + "/")
        }
    }
    DisposableEffect(web) {
        onDispose {
            web.stopLoading()
            web.destroy()
        }
    }
    return web
}

@Composable
fun PanelTab(web: WebView, homeUrl: String) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.Color(0xFF1B2638)).padding(horizontal = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            TextButton(onClick = { if (web.canGoBack()) web.goBack() }) { Text("← Atrás", fontSize = 13.sp) }
            TextButton(onClick = { web.loadUrl("$homeUrl/") }) { Text("Inicio", fontSize = 13.sp) }
            TextButton(onClick = { web.reload() }) { Text("Recargar", fontSize = 13.sp) }
        }
        AndroidView(factory = { web }, modifier = Modifier.fillMaxSize())
    }
}

private class PinnedWebViewClient(private val pin: String, private val base: String) : WebViewClient() {
    override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
        val certificate = error?.certificate
        val der = certificate?.let { SslCertificate.saveState(it)?.getByteArray("x509-certificate") }
        if (der != null && sha256Hex(der) == pin) handler?.proceed() else handler?.cancel()
    }

    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
        val url = request?.url?.toString() ?: return true
        val allowed = url == base || url.startsWith("$base/") || url.startsWith("about:")
        return !allowed
    }
}

internal fun saveDownload(context: Context, client: RemoteClient, url: String, name: String, mime: String?): String {
    val type = mime?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, type)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("No se pudo crear el archivo en Descargas.")
        try {
            val out = resolver.openOutputStream(uri) ?: throw IllegalStateException("No se pudo abrir el archivo.")
            out.use { client.download(url, it) }
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return "Descargas"
    }
    val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
    File(dir, name).outputStream().use { client.download(url, it) }
    return dir.absolutePath
}
