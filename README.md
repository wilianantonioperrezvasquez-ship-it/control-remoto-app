# Control Remoto Linux — app Android nativa

App Android (Kotlin + Jetpack Compose) para controlar tu laptop Linux Mint XFCE desde el celular,
conectada por HTTPS con huella SHA-256 fijada.

## Novedades de la versión 2.0

- **Terminal nativa:** ejecuta comandos en tu laptop (bash), conserva la carpeta entre comandos, historial, límite de tiempo.
- **Archivos nativos:** explora carpetas, descarga a Descargas, sube desde el celular, crea carpetas, renombra y borra.
- **Métricas nativas:** CPU con gráfica, RAM, swap, disco, temperatura, batería, red y procesos que más consumen.
- **Escritorio:** clic derecho, doble clic y arrastrar/soltar; teclado ampliado (flechas, Supr, Ctrl+V/A/Z, Super, F5).
- **Menos latencia:** el servidor nuevo captura la pantalla de forma continua (ffmpeg, MJPEG) y la app recibe cada cuadro nuevo apenas existe.
- Requiere el **servidor v2** de la carpeta `servidor/` de este paquete.

## Novedades de la versión 1.1

**Conexión**
- Botón **Pegar** en dirección y huella. La huella se extrae sola de cualquier texto pegado
  (con o sin `:`, espacios o el prefijo `sha256 Fingerprint=`) y se valida en vivo.
- Botón **Leer huella del servidor**: la app lee el certificado que presenta la laptop y te lo muestra
  en 4 líneas para que lo compares con el de la laptop antes de aceptarlo.
- La contraseña se oculta (con botón Ver). Si escribes la dirección sin `https://` o sin puerto, se completa sola (`:8787`).
- La conexión ya no se pierde al girar el celular, y si la sesión expira te devuelve al inicio de sesión.

**Escritorio**
- Menos latencia: la conexión TLS se reutiliza (antes se negociaba una nueva en cada captura) y se quitaron las pausas fijas.
  Se muestra `fps · ms · KB` por cuadro y un selector de FPS máximos.
- Dos modos de mouse: **Directo** (toca donde quieres hacer clic) y **Touchpad** (arrastra para mover el cursor, toca para clic; con velocidad ajustable).
- Zoom con pellizco y desplazamiento, botones +/−/1×, **pantalla completa** (gira el celular a horizontal) y franja lateral **⇅** para la rueda del mouse.
- Pausa, pegar el portapapeles del celular en la laptop y pantalla siempre encendida mientras controlas.

**Panel** (pestaña nueva)
- El panel web del servidor (archivos, terminal, aplicaciones, métricas) dentro de la app, con la misma huella fijada,
  la sesión ya iniciada, subida de archivos y descargas hacia la carpeta Descargas.

## Requisitos del servidor Linux

- Linux Mint XFCE en una sesión X11/Xorg iniciada (no Wayland).
- El servidor actualizado de este paquete, con `scrot` y `xdotool`.
- Celular y laptop en la misma Wi-Fi para conexión local.

## Compilar

Con GitHub Actions (sin instalar nada en el celular): sube el proyecto a un repositorio, abre **Actions**,
ejecuta **Construir APK Android** y descarga el artefacto `ControlRemoto-debug-apk`.
También se compila solo en cada `push` a `main`.

Local: Java 17, Gradle 8.11.1 y Android SDK 35, luego `gradle assembleDebug`.
El APK queda en `app/build/outputs/apk/debug/app-debug.apk`.

**Firma estable:** el workflow guarda la clave de depuración en la caché de GitHub para que las compilaciones
siguientes se instalen *encima* de la anterior sin desinstalar. Si GitHub borra esa caché (a los 7 días sin compilar),
la firma cambia y hay que desinstalar la app una vez.

## Conectar

1. En la laptop inicia Control Remoto y copia la dirección HTTPS (ej. `https://192.168.1.20:8787`).
2. Copia la huella con **Copiar huella HTTPS**, o léela desde la app con **Leer huella del servidor** y compárala.
3. Escribe la contraseña que configuraste y toca **Conectar con seguridad**.

Si reinstalas el servidor o regeneras `cert.pem`, la huella cambia.

## Límites conocidos

- Control de pantalla para X11/Xorg (no Wayland). Necesita `xdotool` y `ffmpeg` (o `scrot` como respaldo).
- La terminal ejecuta comandos de uno en uno (no es interactiva: `top`, `nano`, `ssh` necesitan versiones sin pantalla, p. ej. `top -bn1`).
- No abras el puerto 8787 a Internet. Para acceso externo usa una VPN privada.
