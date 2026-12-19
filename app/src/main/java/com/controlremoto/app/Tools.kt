package com.controlremoto.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.Canvas
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Estado que se conserva al cambiar de pestaña (terminal y carpeta actual de Archivos). */
class ToolsState {
    var termLog by mutableStateOf("Terminal de tu laptop. Escribe un comando y pulsa Enviar.\n")
    var termInput by mutableStateOf("")
    var termCwd by mutableStateOf("")
    var termTimeout by mutableIntStateOf(60)
    val history = ArrayList<String>()
    var historyPos = 0
    var filesPath by mutableStateOf("")
}

private fun fmtBytes(n: Long): String {
    if (n < 1024) return "$n B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var v = n.toDouble() / 1024
    var i = 0
    while (v >= 1024 && i < units.size - 1) { v /= 1024; i++ }
    return "%.1f %s".format(v, units[i])
}

private suspend fun <T> guardedCall(
    onStatus: (String) -> Unit,
    onExpired: () -> Unit,
    block: () -> T,
): T? = try {
    withContext(Dispatchers.IO) { block() }
} catch (e: CancellationException) {
    throw e
} catch (e: HttpFailure) {
    if (e.sessionExpired) onExpired() else onStatus(e.message ?: "Error.")
    null
} catch (e: Exception) {
    onStatus(e.message ?: "Error.")
    null
}

// ---------------------------------------------------------------------------------------------- Terminal

@Composable
fun TerminalTab(client: RemoteClient, state: ToolsState, onStatus: (String) -> Unit, onSessionExpired: () -> Unit) {
    val statusCb by rememberUpdatedState(onStatus)
    val expiredCb by rememberUpdatedState(onSessionExpired)
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()

    LaunchedEffect(state.termLog) {
        delay(60)
        scroll.scrollTo(scroll.maxValue)
    }

    fun append(text: String) {
        var log = state.termLog + text
        if (log.length > 60_000) log = "[…]\n" + log.takeLast(50_000)
        state.termLog = log
    }

    fun runCommand(cmd: String) {
        val c = cmd.trim()
        if (c.isEmpty() || running) return
        if (state.history.lastOrNull() != c) state.history.add(c)
        state.historyPos = state.history.size
        state.termInput = ""
        append("\n$ $c\n")
        running = true
        scope.launch {
            val timeout = state.termTimeout
            val r = guardedCall(statusCb, expiredCb) { client.exec(c, timeout) }
            running = false
            if (r != null) {
                append(r.output)
                if (!r.output.endsWith("\n") && r.output.isNotEmpty()) append("\n")
                if (r.timedOut) append("[detenido: pasó el límite de ${timeout}s]\n")
                else if (r.code != 0) append("[código de salida ${r.code}]\n")
                state.termCwd = r.cwd
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(10.dp)) {
        Text(
            if (state.termCwd.isEmpty()) "Carpeta: ~" else "Carpeta: ${state.termCwd}",
            color = Blue, fontSize = 12.sp, fontFamily = FontFamily.Monospace, maxLines = 1,
        )
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier.weight(1f).fillMaxWidth()
                .background(Color(0xFF0A0F1A), RoundedCornerShape(10.dp))
                .padding(8.dp),
        ) {
            SelectionContainer {
                Text(
                    state.termLog,
                    color = Color(0xFFD7E2F2),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    modifier = Modifier.fillMaxSize().verticalScroll(scroll),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf("ls -la", "df -h", "free -h", "top -bn1 | head -15", "ip -brief a", "whoami").forEach { quick ->
                OutlinedButton(onClick = { state.termInput = quick }) { Text(quick.substringBefore(' '), fontSize = 12.sp) }
            }
            OutlinedButton(onClick = {
                if (state.history.isNotEmpty()) {
                    state.historyPos = (state.historyPos - 1).coerceAtLeast(0)
                    state.termInput = state.history[state.historyPos]
                }
            }) { Text("↑ Anterior", fontSize = 12.sp) }
            OutlinedButton(onClick = {
                state.termTimeout = when (state.termTimeout) { 15 -> 60; 60 -> 300; else -> 15 }
            }) { Text("Límite ${state.termTimeout}s", fontSize = 12.sp) }
            OutlinedButton(onClick = { state.termLog = "" }) { Text("Limpiar", fontSize = 12.sp) }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = state.termInput,
                onValueChange = { state.termInput = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text("Comando") },
                textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Send,
                ),
                keyboardActions = KeyboardActions(onSend = { runCommand(state.termInput) }),
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = { runCommand(state.termInput) }, enabled = !running) { Text(if (running) "…" else "Enviar") }
        }
    }
}

// ---------------------------------------------------------------------------------------------- Archivos

private fun queryNameAndSize(context: Context, uri: Uri): Pair<String, Long> {
    var name = "archivo"
    var size = -1L
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
            val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val si = c.getColumnIndex(OpenableColumns.SIZE)
            if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni)
            if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
        }
    }
    return name to size
}

private fun uploadUri(context: Context, client: RemoteClient, dir: String, uri: Uri): String {
    val (name, size) = queryNameAndSize(context, uri)
    val resolver = context.contentResolver
    if (size >= 0) {
        resolver.openInputStream(uri)?.use { client.upload(dir, name, it, size) }
            ?: throw IllegalStateException("No pude abrir $name.")
    } else {
        // Tamaño desconocido: se copia primero a un archivo temporal para saber cuánto pesa.
        val tmp = java.io.File.createTempFile("subida", null, context.cacheDir)
        try {
            resolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                ?: throw IllegalStateException("No pude abrir $name.")
            tmp.inputStream().use { client.upload(dir, name, it, tmp.length()) }
        } finally { tmp.delete() }
    }
    return name
}

@Composable
fun FilesTab(client: RemoteClient, state: ToolsState, onStatus: (String) -> Unit, onSessionExpired: () -> Unit) {
    val statusCb by rememberUpdatedState(onStatus)
    val expiredCb by rememberUpdatedState(onSessionExpired)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var listing by remember { mutableStateOf<DirListing?>(null) }
    var loading by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<FsEntry?>(null) }
    var dialog by remember { mutableStateOf("") } // "", "mkdir", "rename", "delete"
    var dialogText by remember { mutableStateOf("") }
    val dateFmt = remember { SimpleDateFormat("dd/MM/yy HH:mm", Locale.getDefault()) }

    fun load(path: String) {
        loading = true
        scope.launch {
            val r = guardedCall(statusCb, expiredCb) { client.listDir(path) }
            loading = false
            if (r != null) { listing = r; state.filesPath = r.path }
        }
    }

    LaunchedEffect(client) { load(state.filesPath) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        val dir = listing?.path
        if (dir != null && uris.isNotEmpty()) {
            scope.launch {
                for (uri in uris) {
                    statusCb("Subiendo…")
                    val name = guardedCall(statusCb, expiredCb) { uploadUri(context, client, dir, uri) }
                    if (name != null) statusCb("Subido: $name")
                }
                load(dir)
            }
        }
    }

    fun fullPath(e: FsEntry): String = (listing?.path ?: "").trimEnd('/') + "/" + e.name

    Column(Modifier.fillMaxSize().padding(10.dp)) {
        Text(listing?.path ?: "Cargando…", color = Blue, fontSize = 12.sp, fontFamily = FontFamily.Monospace, maxLines = 2)
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { listing?.let { load(it.path) } }) { Text("Recargar", fontSize = 12.sp) }
            OutlinedButton(onClick = { load("~") }) { Text("Inicio", fontSize = 12.sp) }
            OutlinedButton(onClick = { picker.launch("*/*") }, enabled = listing != null) { Text("⬆ Subir", fontSize = 12.sp) }
            OutlinedButton(onClick = { dialogText = ""; dialog = "mkdir" }, enabled = listing != null) { Text("Nueva carpeta", fontSize = 12.sp) }
        }
        Spacer(Modifier.height(6.dp))
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Blue)
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            val parent = listing?.parent
            if (parent != null) {
                item {
                    Row(Modifier.fillMaxWidth().clickable { load(parent) }.padding(vertical = 12.dp, horizontal = 6.dp)) {
                        Text("⬆  ..  (carpeta superior)", color = TextMain)
                    }
                }
            }
            items(listing?.entries ?: emptyList(), key = { it.name }) { e ->
                Row(
                    Modifier.fillMaxWidth().clickable { if (e.dir) load(fullPath(e)) else { selected = e } }.padding(vertical = 8.dp, horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(if (e.dir) "📁" else "📄", fontSize = 20.sp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(e.name, color = TextMain, maxLines = 1)
                        Text(
                            (if (e.dir) "carpeta" else fmtBytes(e.size)) + " · " + dateFmt.format(Date(e.mtime * 1000)),
                            color = Muted, fontSize = 11.sp,
                        )
                    }
                    TextButton(onClick = { selected = e }) { Text("⋮", fontSize = 18.sp) }
                }
            }
        }
    }

    val sel = selected
    if (sel != null && dialog.isEmpty()) {
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(sel.name, maxLines = 2) },
            text = { Text(if (sel.dir) "Carpeta" else "Archivo · ${fmtBytes(sel.size)}") },
            confirmButton = {
                Row {
                    if (!sel.dir) {
                        TextButton(onClick = {
                            val path = fullPath(sel)
                            selected = null
                            statusCb("Descargando ${sel.name}…")
                            scope.launch {
                                val where = guardedCall(statusCb, expiredCb) {
                                    saveDownload(context, client, client.downloadUrl(path), sel.name, null)
                                }
                                if (where != null) statusCb("Guardado en $where: ${sel.name}")
                            }
                        }) { Text("Descargar") }
                    }
                    TextButton(onClick = { dialogText = sel.name; dialog = "rename" }) { Text("Renombrar") }
                    TextButton(onClick = { dialog = "delete" }) { Text("Borrar") }
                }
            },
            dismissButton = { TextButton(onClick = { selected = null }) { Text("Cerrar") } },
        )
    }

    if (dialog == "mkdir" || dialog == "rename") {
        AlertDialog(
            onDismissRequest = { dialog = ""; selected = null },
            title = { Text(if (dialog == "mkdir") "Nueva carpeta" else "Renombrar") },
            text = {
                OutlinedTextField(value = dialogText, onValueChange = { dialogText = it }, singleLine = true, label = { Text("Nombre") })
            },
            confirmButton = {
                TextButton(onClick = {
                    val mode = dialog
                    val name = dialogText.trim()
                    val target = selected
                    val dir = listing?.path
                    dialog = ""; selected = null
                    if (name.isNotEmpty() && dir != null) {
                        scope.launch {
                            val ok = guardedCall(statusCb, expiredCb) {
                                if (mode == "mkdir") {
                                    client.fsOp("mkdir", dir, name)
                                } else if (target != null) {
                                    client.fsOp("rename", dir.trimEnd('/') + "/" + target.name, name)
                                }
                                true
                            }
                            if (ok != null) load(dir)
                        }
                    }
                }) { Text("Aceptar") }
            },
            dismissButton = { TextButton(onClick = { dialog = ""; selected = null }) { Text("Cancelar") } },
        )
    }

    if (dialog == "delete" && sel != null) {
        AlertDialog(
            onDismissRequest = { dialog = ""; selected = null },
            title = { Text("¿Borrar «${sel.name}»?") },
            text = { Text(if (sel.dir) "Se borrará la carpeta y todo lo que contiene. No se puede deshacer." else "No se puede deshacer.") },
            confirmButton = {
                TextButton(onClick = {
                    val dir = listing?.path
                    val path = fullPath(sel)
                    dialog = ""; selected = null
                    scope.launch {
                        val ok = guardedCall(statusCb, expiredCb) { client.fsOp("delete", path); true }
                        if (ok != null && dir != null) load(dir)
                    }
                }) { Text("Borrar") }
            },
            dismissButton = { TextButton(onClick = { dialog = ""; selected = null }) { Text("Cancelar") } },
        )
    }
}

// ---------------------------------------------------------------------------------------------- Métricas

private class Snapshot(val json: JSONObject)

@Composable
fun MetricsTab(client: RemoteClient, onStatus: (String) -> Unit, onSessionExpired: () -> Unit) {
    val statusCb by rememberUpdatedState(onStatus)
    val expiredCb by rememberUpdatedState(onSessionExpired)
    var snap by remember { mutableStateOf<Snapshot?>(null) }
    val cpuHistory = remember { mutableStateOf<List<Float>>(emptyList()) }

    LaunchedEffect(client) {
        while (isActive) {
            val r = guardedCall(statusCb, expiredCb) { client.metrics() }
            if (r != null) {
                snap = Snapshot(r)
                cpuHistory.value = (cpuHistory.value + r.optDouble("cpu", 0.0).toFloat()).takeLast(60)
            }
            delay(2000)
        }
    }

    val j = snap?.json
    if (j == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Leyendo métricas…", color = Muted) }
        return
    }
    val mem = j.optJSONObject("mem")
    val disk = j.optJSONObject("disk")
    val net = j.optJSONObject("net")
    val memTotal = mem?.optLong("total") ?: 0L
    val memUsed = memTotal - (mem?.optLong("available") ?: 0L)
    val swapTotal = mem?.optLong("swap_total") ?: 0L
    val swapUsed = swapTotal - (mem?.optLong("swap_free") ?: 0L)
    val diskTotal = disk?.optLong("total") ?: 0L
    val diskUsed = disk?.optLong("used") ?: 0L
    val cpu = j.optDouble("cpu", 0.0).toFloat()
    val load = j.optJSONArray("load")
    val uptime = j.optDouble("uptime", 0.0).toLong()
    val battery = j.optJSONObject("battery")
    val procs = j.optJSONArray("procs")

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "${j.optString("host")} · encendida ${uptime / 86400}d ${uptime % 86400 / 3600}h ${uptime % 3600 / 60}m",
            color = Muted, fontSize = 12.sp,
        )
        MetricCard("Procesador", "%.0f %%".format(cpu), "${j.optInt("cores")} núcleos" + (if (load != null && load.length() >= 3) " · carga %.2f %.2f %.2f".format(load.optDouble(0), load.optDouble(1), load.optDouble(2)) else "")) {
            LinearProgressIndicator(progress = { (cpu / 100f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(), color = Blue)
            Spacer(Modifier.height(8.dp))
            val points = cpuHistory.value
            Canvas(Modifier.fillMaxWidth().height(56.dp).background(Color(0x14FFFFFF), RoundedCornerShape(8.dp))) {
                if (points.size >= 2) {
                    val path = Path()
                    points.forEachIndexed { i, v ->
                        val x = size.width * i / (points.size - 1)
                        val y = size.height * (1f - (v / 100f).coerceIn(0f, 1f))
                        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(path, Blue, style = Stroke(width = 2.dp.toPx()))
                }
            }
        }
        MetricCard("Memoria RAM", "${fmtBytes(memUsed)} / ${fmtBytes(memTotal)}", if (swapTotal > 0) "Swap ${fmtBytes(swapUsed)} / ${fmtBytes(swapTotal)}" else "Sin swap") {
            LinearProgressIndicator(progress = { if (memTotal > 0) (memUsed.toFloat() / memTotal).coerceIn(0f, 1f) else 0f }, modifier = Modifier.fillMaxWidth(), color = Blue)
        }
        MetricCard("Disco (/)", "${fmtBytes(diskUsed)} / ${fmtBytes(diskTotal)}", "") {
            LinearProgressIndicator(progress = { if (diskTotal > 0) (diskUsed.toFloat() / diskTotal).coerceIn(0f, 1f) else 0f }, modifier = Modifier.fillMaxWidth(), color = Blue)
        }
        val temp = if (j.isNull("temp")) null else j.optDouble("temp")
        val line = buildString {
            if (temp != null) append("Temperatura %.0f °C   ".format(temp))
            if (battery != null) append("Batería ${battery.optInt("percent")} % (${battery.optString("status")})   ")
            append("Red ↓ ${fmtBytes(net?.optDouble("rx", 0.0)?.toLong() ?: 0L)}/s  ↑ ${fmtBytes(net?.optDouble("tx", 0.0)?.toLong() ?: 0L)}/s")
        }
        MetricCard("Sistema", "", line) {}
        if (procs != null && procs.length() > 0) {
            MetricCard("Procesos que más CPU usan", "", "") {
                for (i in 0 until procs.length()) {
                    val p = procs.getJSONObject(i)
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Text(p.optString("name"), color = TextMain, fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 1)
                        Text("%.1f%% CPU · %.1f%% RAM".format(p.optDouble("cpu"), p.optDouble("mem")), color = Muted, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricCard(title: String, value: String, subtitle: String, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .background(Panel, RoundedCornerShape(14.dp))
            .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(14.dp))
            .padding(14.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            if (value.isNotEmpty()) Text(value, color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        if (subtitle.isNotEmpty()) Text(subtitle, color = Muted, fontSize = 11.sp)
        Spacer(Modifier.height(8.dp))
        content()
    }
}
