package com.controlremoto.app

import android.app.Activity
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("control-remoto", MODE_PRIVATE)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Blue, background = Navy, surface = Panel)) {
                ControlRemoteApp(
                    savedUrl = prefs.getString("url", "") ?: "",
                    savedPin = prefs.getString("pin", "") ?: "",
                    onSaveConnection = { url, pin -> prefs.edit().putString("url", url).putString("pin", pin).apply() },
                )
            }
        }
    }
}

@Composable
private fun ControlRemoteApp(savedUrl: String, savedPin: String, onSaveConnection: (String, String) -> Unit) {
    var baseUrl by remember { mutableStateOf(savedUrl) }
    var fingerprint by remember { mutableStateOf(extractFingerprint(savedPin)?.let { formatFingerprint(it) } ?: savedPin) }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var client by remember { mutableStateOf<RemoteClient?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Conecta con tu laptop Linux Mint XFCE.") }
    var activeTab by remember { mutableIntStateOf(0) }
    var fullscreen by remember { mutableStateOf(false) }
    var probed by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val activity = LocalContext.current as? Activity

    // Pantalla completa real: oculta barras del sistema (se recuperan deslizando desde el borde).
    LaunchedEffect(fullscreen, client) {
        val window = activity?.window ?: return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (fullscreen && client != null) controller.hide(WindowInsetsCompat.Type.systemBars())
        else controller.show(WindowInsetsCompat.Type.systemBars())
    }

    BackHandler(enabled = client != null && fullscreen) { fullscreen = false }

    fun disconnect(message: String) {
        val old = client
        client = null
        fullscreen = false
        activeTab = 0
        status = message
        if (old != null) scope.launch { withContext(Dispatchers.IO) { old.logout() } }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = Navy) {
        val current = client
        if (current == null) {
            LoginScreen(
                baseUrl = baseUrl,
                onBaseUrl = { baseUrl = it },
                fingerprint = fingerprint,
                onFingerprint = { fingerprint = it },
                password = password,
                onPassword = { password = it },
                showPassword = showPassword,
                onShowPassword = { showPassword = it },
                busy = busy,
                status = status,
                onPasteUrl = {
                    val text = clipboard.getText()?.text.orEmpty()
                    val url = extractUrl(text) ?: text.trim().takeIf { it.isNotEmpty() && !it.contains(' ') }
                    if (url != null) { baseUrl = url; status = "Dirección pegada." } else status = "El portapapeles no tiene una dirección."
                },
                onPasteFingerprint = {
                    val fp = extractFingerprint(clipboard.getText()?.text.orEmpty())
                    if (fp != null) { fingerprint = formatFingerprint(fp); status = "Huella pegada y válida." }
                    else status = "El portapapeles no tiene una huella completa (64 caracteres hex). Cópiala otra vez."
                },
                onProbe = {
                    val url = normalizeUrl(baseUrl)
                    baseUrl = url
                    busy = true
                    status = "Leyendo el certificado del servidor…"
                    scope.launch {
                        try {
                            probed = withContext(Dispatchers.IO) { probeFingerprint(url) }
                            status = "Compara la huella con la de tu laptop."
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            status = "No pude contactar el servidor: ${e.message}. ¿Está encendido y en el mismo Wi-Fi?"
                        } finally { busy = false }
                    }
                },
                onConnect = {
                    if (!busy) {
                        val url = normalizeUrl(baseUrl)
                        baseUrl = url
                        busy = true
                        status = "Comprobando certificado e iniciando sesión…"
                        scope.launch {
                            try {
                                val created = withContext(Dispatchers.IO) {
                                    val c = RemoteClient(url, fingerprint)
                                    c.login(password)
                                    c
                                }
                                client = created
                                onSaveConnection(url, created.pin)
                                password = ""
                                status = "Conectado a tu laptop."
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                status = e.message ?: "No se pudo conectar."
                            } finally { busy = false }
                        }
                    }
                },
            )
        } else {
            val web = rememberPanelWebView(current) { status = it }
            val tools = remember(current) { ToolsState() }
            BackHandler(enabled = !fullscreen && activeTab == 4) {
                if (web.canGoBack()) web.goBack() else activeTab = 0
            }
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                if (!(fullscreen && activeTab == 0)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Control Remoto", color = TextMain, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                            Text(status, color = Muted, fontSize = 11.sp, maxLines = 2)
                        }
                        TextButton(onClick = { disconnect("Sesión cerrada.") }) { Text("Salir") }
                    }
                    ScrollableTabRow(selectedTabIndex = activeTab, edgePadding = 8.dp, containerColor = Panel, contentColor = Blue) {
                        listOf("Escritorio", "Terminal", "Archivos", "Métricas", "Panel", "Notas").forEachIndexed { i, label ->
                            Tab(selected = activeTab == i, onClick = { activeTab = i }, text = { Text(label) })
                        }
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (activeTab) {
                        0 -> DesktopTab(
                            client = current,
                            fullscreen = fullscreen,
                            onToggleFullscreen = { fullscreen = !fullscreen },
                            onStatus = { status = it },
                            onSessionExpired = { disconnect("La sesión expiró. Vuelve a iniciar sesión.") },
                        )
                        1 -> TerminalTab(
                            client = current,
                            state = tools,
                            onStatus = { status = it },
                            onSessionExpired = { disconnect("La sesión expiró. Vuelve a iniciar sesión.") },
                        )
                        2 -> FilesTab(
                            client = current,
                            state = tools,
                            onStatus = { status = it },
                            onSessionExpired = { disconnect("La sesión expiró. Vuelve a iniciar sesión.") },
                        )
                        3 -> MetricsTab(
                            client = current,
                            onStatus = { status = it },
                            onSessionExpired = { disconnect("La sesión expiró. Vuelve a iniciar sesión.") },
                        )
                        4 -> PanelTab(web, current.baseUrl)
                        else -> NotesTab(
                            client = current,
                            onStatus = { status = it },
                            onSessionExpired = { disconnect("La sesión expiró. Vuelve a iniciar sesión.") },
                        )
                    }
                }
            }
        }
    }

    val pending = probed
    if (pending != null) {
        AlertDialog(
            onDismissRequest = { probed = null },
            title = { Text("Verifica la huella") },
            text = {
                Column {
                    Text("El servidor presenta esta huella. Compárala con la de tu laptop (Control Remoto Linux → Copiar huella HTTPS) antes de aceptarla:")
                    Spacer(Modifier.height(12.dp))
                    Text(formatFingerprintLines(pending), fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = Blue)
                }
            },
            confirmButton = {
                TextButton(onClick = { fingerprint = formatFingerprint(pending); probed = null; status = "Huella guardada." }) { Text("Coincide, usar") }
            },
            dismissButton = { TextButton(onClick = { probed = null }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun LoginScreen(
    baseUrl: String,
    onBaseUrl: (String) -> Unit,
    fingerprint: String,
    onFingerprint: (String) -> Unit,
    password: String,
    onPassword: (String) -> Unit,
    showPassword: Boolean,
    onShowPassword: (Boolean) -> Unit,
    busy: Boolean,
    status: String,
    onPasteUrl: () -> Unit,
    onPasteFingerprint: () -> Unit,
    onProbe: () -> Unit,
    onConnect: () -> Unit,
) {
    val fpHex = extractFingerprint(fingerprint)
    val hasUrl = baseUrl.isNotBlank()
    Column(
        modifier = Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(22.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("CONTROL REMOTO", color = Blue, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text("Tu laptop, en tu mano.", color = TextMain, fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            "Escribe la dirección y la huella SHA-256 que muestra tu laptop. La huella verifica que te conectas a tu servidor, aunque el certificado sea propio.",
            color = Muted,
        )
        Spacer(Modifier.height(20.dp))
        OutlinedTextField(
            value = baseUrl,
            onValueChange = onBaseUrl,
            label = { Text("Dirección, ej. https://192.168.1.20:8787") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            trailingIcon = { TextButton(onClick = onPasteUrl) { Text("Pegar") } },
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = fingerprint,
            onValueChange = onFingerprint,
            label = { Text("Huella SHA-256 del certificado") },
            modifier = Modifier.fillMaxWidth(),
            isError = fingerprint.isNotBlank() && fpHex == null,
            supportingText = {
                Text(
                    when {
                        fpHex != null -> "✓ Huella válida (64 caracteres)"
                        fingerprint.isBlank() -> "Pégala completa o usa «Leer huella del servidor»."
                        else -> "Incompleta o con errores: necesito los 32 pares de letras y números."
                    },
                )
            },
            trailingIcon = { TextButton(onClick = onPasteFingerprint) { Text("Pegar") } },
        )
        OutlinedButton(onClick = onProbe, enabled = !busy && hasUrl, modifier = Modifier.fillMaxWidth()) {
            Text("Leer huella del servidor (la verificas tú)")
        }
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = password,
            onValueChange = onPassword,
            label = { Text("Contraseña del control remoto") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = { TextButton(onClick = { onShowPassword(!showPassword) }) { Text(if (showPassword) "Ocultar" else "Ver") } },
        )
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = onConnect,
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy && hasUrl && fpHex != null && password.isNotBlank(),
        ) { Text(if (busy) "Conectando…" else "Conectar con seguridad") }
        Spacer(Modifier.height(12.dp))
        Text(status, color = Muted)
        Spacer(Modifier.height(16.dp))
        Text(
            "En la laptop: abre Control Remoto Linux → Copiar huella HTTPS. La dirección aparece después de iniciar el servidor. Ambos equipos deben estar en el mismo Wi-Fi.",
            color = Muted,
            fontSize = 13.sp,
        )
    }
}

@Composable
private fun NotesTab(client: RemoteClient, onStatus: (String) -> Unit, onSessionExpired: () -> Unit) {
    var notes by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    suspend fun <T> guarded(block: () -> T): T? = try {
        withContext(Dispatchers.IO) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: HttpFailure) {
        if (e.sessionExpired) onSessionExpired() else onStatus(e.message ?: "Error con las notas.")
        null
    } catch (e: Exception) {
        onStatus(e.message ?: "Error con las notas.")
        null
    }

    LaunchedEffect(client) {
        guarded { client.loadNotes() }?.let { notes = it; loaded = true }
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("Notas sincronizadas con ~/Notas-celular.txt", color = Muted, fontSize = 12.sp)
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = notes,
            onValueChange = { notes = it },
            modifier = Modifier.fillMaxWidth().weight(1f),
            label = { Text("Tus notas") },
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                scope.launch { guarded { client.loadNotes() }?.let { notes = it; loaded = true; onStatus("Notas recargadas.") } }
            }) { Text("Recargar") }
            Button(
                onClick = {
                    scope.launch { if (guarded { client.saveNotes(notes) } != null) onStatus("Notas guardadas en la laptop.") }
                },
                modifier = Modifier.weight(1f),
                enabled = loaded,
            ) { Text("Guardar en la laptop") }
        }
    }
}
