package com.controlremoto.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

private const val MAX_ZOOM = 6f

private fun clampOffset(o: Offset, s: Float, w: Float, h: Float): Offset =
    Offset(o.x.coerceIn(w * (1f - s), 0f), o.y.coerceIn(h * (1f - s), 0f))

@Composable
fun DesktopTab(
    client: RemoteClient,
    fullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    onStatus: (String) -> Unit,
    onSessionExpired: () -> Unit,
) {
    val statusCb by rememberUpdatedState(onStatus)
    val expiredCb by rememberUpdatedState(onSessionExpired)
    val clipboard = LocalClipboardManager.current

    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var paused by remember { mutableStateOf(false) }
    var touchpad by remember { mutableStateOf(false) }
    var fpsLabel by remember { mutableStateOf("") }
    var maxFps by remember { mutableIntStateOf(0) } // 0 = sin límite
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var cursor by remember { mutableStateOf(Offset(0.5f, 0.5f)) } // 0..1 sobre la imagen
    var clickMode by remember { mutableIntStateOf(0) } // 0 izquierdo, 1 derecho, 2 doble (se usa una vez)
    var dragMode by remember { mutableStateOf(false) } // touchpad: arrastrar = mantener el botón pulsado
    val movePending = remember { AtomicBoolean(false) }
    var speed by remember { mutableFloatStateOf(1.8f) }
    var textToSend by remember { mutableStateOf("") }
    var viewPx by remember { mutableStateOf(IntSize.Zero) }
    val scrollPending = remember { AtomicBoolean(false) }

    // Mientras esta pestaña está abierta, la pantalla del celular no se apaga.
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    // Cola de acciones: se envían en orden (clic, teclas, texto) sin bloquear la interfaz.
    val queue = remember(client) { Channel<() -> Unit>(Channel.UNLIMITED) }
    LaunchedEffect(queue) {
        for (job in queue) {
            try {
                withContext(Dispatchers.IO) { job() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpFailure) {
                if (e.sessionExpired) expiredCb() else statusCb(e.message ?: "No se pudo enviar la acción.")
            } catch (e: Exception) {
                statusCb(e.message ?: "No se pudo enviar la acción.")
            }
        }
    }
    fun enqueue(job: () -> Unit) { queue.trySend(job) }

    // Bucle de captura: sin pausas fijas; con conexión persistente cada cuadro llega lo antes posible.
    LaunchedEffect(client, paused, maxFps) {
        if (paused) return@LaunchedEffect
        var failures = 0
        var avg = 0f
        while (isActive) {
            val t0 = SystemClock.elapsedRealtime()
            try {
                val bytes = withContext(Dispatchers.IO) { client.screen() }
                val frame = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
                if (frame != null) bitmap = frame else delay(500)
                if (failures > 0) statusCb("Conexión restablecida.")
                failures = 0
                val dt = (SystemClock.elapsedRealtime() - t0).toFloat().coerceAtLeast(1f)
                avg = if (avg == 0f) dt else avg * 0.8f + dt * 0.2f
                fpsLabel = "%.1f fps · %d ms · %d KB".format(1000f / avg, avg.toInt(), bytes.size / 1024)
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpFailure) {
                if (e.sessionExpired) { expiredCb(); return@LaunchedEffect }
                failures++
                statusCb(e.message ?: "Error al capturar la pantalla.")
                delay(1500)
            } catch (e: Exception) {
                failures++
                statusCb(e.message ?: "Se perdió la captura de pantalla.")
                delay((1000L * failures).coerceAtMost(5000L))
            }
            if (maxFps > 0) {
                val wait = 1000L / maxFps - (SystemClock.elapsedRealtime() - t0)
                if (wait > 0) delay(wait)
            }
        }
    }

    fun viewToNorm(p: Offset, size: IntSize): Offset {
        val w = size.width.toFloat()
        val h = size.height.toFloat()
        return Offset(
            (((p.x - offset.x) / scale) / w).coerceIn(0f, 1f),
            (((p.y - offset.y) / scale) / h).coerceIn(0f, 1f),
        )
    }

    fun sendClick(n: Offset, bmp: Bitmap) {
        val x = (n.x * bmp.width).toInt().coerceIn(0, bmp.width - 1)
        val y = (n.y * bmp.height).toInt().coerceIn(0, bmp.height - 1)
        val button = if (clickMode == 1) 3 else 1
        val count = if (clickMode == 2) 2 else 1
        clickMode = 0
        enqueue {
            client.action(JSONObject().put("action", "click").put("x", x).put("y", y).put("button", button).put("count", count))
        }
    }

    fun sendMove(n: Offset, bmp: Bitmap) {
        if (!movePending.compareAndSet(false, true)) return
        val x = (n.x * bmp.width).toInt().coerceIn(0, bmp.width - 1)
        val y = (n.y * bmp.height).toInt().coerceIn(0, bmp.height - 1)
        enqueue {
            try {
                client.action(JSONObject().put("action", "move").put("x", x).put("y", y))
            } finally {
                movePending.set(false)
            }
        }
    }

    /** Pulsa o suelta el botón izquierdo en la posición del cursor (para arrastrar y soltar). */
    fun sendMouse(down: Boolean, n: Offset, bmp: Bitmap) {
        val x = (n.x * bmp.width).toInt().coerceIn(0, bmp.width - 1)
        val y = (n.y * bmp.height).toInt().coerceIn(0, bmp.height - 1)
        enqueue {
            client.action(JSONObject().put("action", "move").put("x", x).put("y", y))
            client.action(JSONObject().put("action", if (down) "mousedown" else "mouseup").put("button", 1))
        }
    }

    fun sendKey(key: String) {
        enqueue { client.action(JSONObject().put("action", "key").put("key", key)) }
    }

    fun sendText(text: String) {
        if (text.isEmpty()) return
        enqueue { client.action(JSONObject().put("action", "text").put("text", text)) }
    }

    fun sendScroll(direction: String, amount: Int): Boolean {
        if (!scrollPending.compareAndSet(false, true)) return false
        enqueue {
            try {
                client.action(JSONObject().put("action", "scroll").put("direction", direction).put("amount", amount))
            } finally {
                scrollPending.set(false)
            }
        }
        return true
    }

    fun zoomBy(factor: Float) {
        val w = viewPx.width.toFloat()
        val h = viewPx.height.toFloat()
        if (w == 0f || h == 0f) return
        val ns = (scale * factor).coerceIn(1f, MAX_ZOOM)
        val c = Offset(w / 2f, h / 2f)
        offset = clampOffset(c - (c - offset) * (ns / scale), ns, w, h)
        scale = ns
    }

    fun resetZoom() {
        scale = 1f
        offset = Offset.Zero
    }

    val screenView: @Composable (Boolean) -> Unit = { fs ->
        ScreenView(
            bmp = bitmap,
            fullscreen = fs,
            touchpad = touchpad,
            scale = scale,
            offset = offset,
            cursor = cursor,
            onViewSize = { viewPx = it },
            onTap = { pos, size ->
                val b = bitmap
                if (b != null) {
                    val n = if (touchpad) cursor else viewToNorm(pos, size).also { cursor = it }
                    sendClick(n, b)
                }
            },
            onTransform = { centroid, pan, zoom, size ->
                val w = size.width.toFloat()
                val h = size.height.toFloat()
                val ns = (scale * zoom).coerceIn(1f, MAX_ZOOM)
                val o = centroid - (centroid - offset) * (ns / scale) + pan
                offset = clampOffset(o, ns, w, h)
                scale = ns
            },
            onCursorDrag = { drag, size ->
                val w = size.width.toFloat()
                val h = size.height.toFloat()
                cursor = Offset(
                    (cursor.x + drag.x / (w * scale) * speed).coerceIn(0f, 1f),
                    (cursor.y + drag.y / (h * scale) * speed).coerceIn(0f, 1f),
                )
                if (scale > 1f) {
                    val target = Offset(w / 2f - cursor.x * w * scale, h / 2f - cursor.y * h * scale)
                    offset = clampOffset(target, scale, w, h)
                }
                if (dragMode) bitmap?.let { sendMove(cursor, it) }
            },
            onDragStart = { if (dragMode) bitmap?.let { sendMouse(true, cursor, it) } },
            onDragEnd = { if (dragMode) bitmap?.let { sendMouse(false, cursor, it) } },
            onScroll = { direction, steps -> sendScroll(direction, steps) },
        )
    }

    if (fullscreen) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            screenView(true)
            Row(
                Modifier.align(Alignment.TopEnd).padding(6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MiniButton(if (touchpad) "Touchpad" else "Directo") { touchpad = !touchpad }
                MiniButton(if (clickMode == 1) "Der ✓" else "Der") { clickMode = if (clickMode == 1) 0 else 1 }
                MiniButton(if (dragMode) "Arrastrar ✓" else "Arrastrar") { dragMode = !dragMode }
                MiniButton("−") { zoomBy(1f / 1.5f) }
                MiniButton("+") { zoomBy(1.5f) }
                MiniButton("Salir ⛶") { onToggleFullscreen() }
            }
        }
        return
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(selected = !touchpad, onClick = { touchpad = false }, label = { Text("Directo") })
            FilterChip(selected = touchpad, onClick = { touchpad = true }, label = { Text("Touchpad") })
            FilterChip(selected = clickMode == 1, onClick = { clickMode = if (clickMode == 1) 0 else 1 }, label = { Text("Clic der.") })
            FilterChip(selected = clickMode == 2, onClick = { clickMode = if (clickMode == 2) 0 else 2 }, label = { Text("Doble clic") })
            FilterChip(selected = dragMode, onClick = { dragMode = !dragMode }, label = { Text("Arrastrar") })
            MiniButton("−") { zoomBy(1f / 1.5f) }
            MiniButton("+") { zoomBy(1.5f) }
            MiniButton("1×") { resetZoom() }
            MiniButton(if (paused) "▶ Reanudar" else "⏸ Pausa") { paused = !paused }
            MiniButton(if (maxFps == 0) "FPS: máx" else "FPS: $maxFps") {
                maxFps = when (maxFps) { 0 -> 5; 5 -> 2; 2 -> 1; else -> 0 }
            }
            MiniButton("⛶ Completa") { onToggleFullscreen() }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            (if (touchpad) (if (dragMode) "Arrastrar activo: el dedo mantiene el botón pulsado" else "Arrastra para mover el cursor · toca para hacer clic") else "Toca para hacer clic · pellizca para acercar") +
                (if (fpsLabel.isNotEmpty()) "  ·  $fpsLabel" else ""),
            color = Muted,
            fontSize = 11.sp,
        )
        Spacer(Modifier.height(6.dp))
        screenView(false)
        if (touchpad) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Velocidad", color = Muted, fontSize = 12.sp)
                Slider(value = speed, onValueChange = { speed = it }, valueRange = 0.6f..4f, modifier = Modifier.weight(1f).padding(start = 8.dp))
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                "ESC" to "esc", "TAB" to "tab", "ENTER" to "enter", "⌫" to "backspace", "SUPR" to "delete",
                "←" to "left", "↑" to "up", "↓" to "down", "→" to "right",
                "Ctrl+C" to "ctrl+c", "Ctrl+V" to "ctrl+v", "Ctrl+A" to "ctrl+a", "Ctrl+Z" to "ctrl+z",
                "Alt+Tab" to "alt+tab", "Super" to "super", "F5" to "F5",
            ).forEach { (label, key) ->
                Button(onClick = { sendKey(key) }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)) {
                    Text(label, fontSize = 12.sp)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = textToSend,
                onValueChange = { textToSend = it },
                modifier = Modifier.weight(1f),
                label = { Text("Escribir en la laptop") },
                singleLine = false,
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = { sendText(textToSend); textToSend = "" }) { Text("Enviar") }
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                val t = clipboard.getText()?.text.orEmpty()
                if (t.isEmpty()) statusCb("El portapapeles del celular está vacío.") else { sendText(t); statusCb("Texto del portapapeles enviado.") }
            }) { Text("Pegar en la laptop") }
            OutlinedButton(onClick = { sendScroll("up", 3) }) { Text("↑ Subir") }
            OutlinedButton(onClick = { sendScroll("down", 3) }) { Text("↓ Bajar") }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun MiniButton(text: String, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
        modifier = Modifier.height(34.dp),
    ) { Text(text, fontSize = 12.sp, fontWeight = FontWeight.Medium) }
}

@Composable
private fun ScreenView(
    bmp: Bitmap?,
    fullscreen: Boolean,
    touchpad: Boolean,
    scale: Float,
    offset: Offset,
    cursor: Offset,
    onViewSize: (IntSize) -> Unit,
    onTap: (Offset, IntSize) -> Unit,
    onTransform: (Offset, Offset, Float, IntSize) -> Unit,
    onCursorDrag: (Offset, IntSize) -> Unit,
    onDragStart: () -> Unit,
    onDragEnd: () -> Unit,
    onScroll: (String, Int) -> Boolean,
) {
    val dragStartCb by rememberUpdatedState(onDragStart)
    val dragEndCb by rememberUpdatedState(onDragEnd)
    val tapCb by rememberUpdatedState(onTap)
    val transformCb by rememberUpdatedState(onTransform)
    val dragCb by rememberUpdatedState(onCursorDrag)
    val scrollCb by rememberUpdatedState(onScroll)

    if (bmp == null) {
        Box(
            Modifier.fillMaxWidth().height(210.dp).background(Panel, RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center,
        ) { CircularProgressIndicator(color = Blue) }
        return
    }

    val image = remember(bmp) { bmp.asImageBitmap() }
    val aspect = bmp.width.toFloat() / bmp.height.toFloat()
    val stripWidth = 38.dp

    BoxWithConstraints(if (fullscreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth()) {
        var viewW = maxWidth - stripWidth
        if (fullscreen) viewW = minOf(viewW, maxHeight * aspect)
        val viewH = viewW / aspect
        Row(Modifier.align(Alignment.Center)) {
            Box(
                Modifier
                    .size(viewW, viewH)
                    .clipToBounds()
                    .background(Color.Black)
                    .onSizeChanged { onViewSize(it) }
                    .pointerInput(touchpad) {
                        detectTapGestures { pos -> tapCb(pos, size) }
                    }
                    .pointerInput(touchpad) {
                        if (touchpad) {
                            detectDragGestures(
                                onDragStart = { dragStartCb() },
                                onDragEnd = { dragEndCb() },
                                onDragCancel = { dragEndCb() },
                            ) { change, drag ->
                                change.consume()
                                dragCb(drag, size)
                            }
                        } else {
                            detectTransformGestures { centroid, pan, zoom, _ ->
                                transformCb(centroid, pan, zoom, size)
                            }
                        }
                    },
            ) {
                Image(
                    bitmap = image,
                    contentDescription = "Pantalla en vivo de la laptop",
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        transformOrigin = TransformOrigin(0f, 0f)
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
                )
                if (touchpad) {
                    Canvas(Modifier.fillMaxSize()) {
                        val c = Offset(cursor.x * size.width * scale + offset.x, cursor.y * size.height * scale + offset.y)
                        drawCircle(Color.Black, radius = 10.dp.toPx(), center = c, style = Stroke(width = 4.dp.toPx()))
                        drawCircle(Color(0xFFFF5252), radius = 10.dp.toPx(), center = c, style = Stroke(width = 2.dp.toPx()))
                        drawCircle(Color(0xFFFF5252), radius = 2.dp.toPx(), center = c)
                    }
                }
            }
            ScrollStrip(Modifier.size(stripWidth, viewH)) { dir, steps -> scrollCb(dir, steps) }
        }
    }
}

/** Franja lateral: desliza el dedo hacia arriba/abajo para usar la rueda del mouse. */
@Composable
private fun ScrollStrip(modifier: Modifier, onScroll: (String, Int) -> Boolean) {
    val stepPx = with(LocalDensity.current) { 26.dp.toPx() }
    Box(
        modifier
            .background(Color(0x22FFFFFF), RoundedCornerShape(topEnd = 10.dp, bottomEnd = 10.dp))
            .pointerInput(Unit) {
                var acc = 0f
                detectVerticalDragGestures(onDragStart = { acc = 0f }) { change, dy ->
                    change.consume()
                    acc += dy
                    val steps = (kotlin.math.abs(acc) / stepPx).toInt()
                    if (steps > 0) {
                        // dedo hacia arriba = el contenido sube = rueda hacia abajo
                        val direction = if (acc < 0) "down" else "up"
                        if (onScroll(direction, steps.coerceAtMost(6))) {
                            val sign = if (acc < 0) -1f else 1f
                            acc -= sign * steps * stepPx
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) { Text("⇅", color = Muted, fontSize = 16.sp) }
}
