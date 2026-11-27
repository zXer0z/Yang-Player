<div align="center">

<img src="docs/assets/yang-icon.png" width="112" alt="Logo de Yang Player">

<h1>Yang Player</h1>

<p>Reproductor de música para Android con biblioteca local, Navidrome, YouTube y motor de audio propio en C.</p>

<p><b>Android 8.0+ · Kotlin · Jetpack Compose · Media3 · Sin root</b></p>

<p>
  <a href="https://zxer0z.github.io/Yang-Player/">Web del proyecto</a> &nbsp;·&nbsp;
  <a href="https://github.com/zXer0z/Yang-Player/releases/latest">Descargar APK</a> &nbsp;·&nbsp;
  <a href="#compilar">Compilar</a>
</p>

</div>

---

## Capturas

<p align="center">
  <table>
    <tr>
      <th>Canciones</th>
      <th>Reproductor</th>
      <th>Hi-Fi</th>
    </tr>
    <tr>
      <td><img src="docs/screenshots/songs.webp" width="240" alt="Lista de canciones con orden y filtros"></td>
      <td><img src="docs/screenshots/player.png" width="240" alt="Reproductor de Yang"></td>
      <td><img src="docs/screenshots/hifi.png" width="240" alt="Perfiles de Hi-Fi"></td>
    </tr>
  </table>
</p>

<details>
<summary><b>Menú de reproducción</b></summary>
<br>
<p align="center">
  <img src="docs/screenshots/playback-options.png" width="320" alt="Aleatorio, repetición y temporizador dentro del menú">
</p>
</details>

<sub>Las portadas musicales mostradas pertenecen a sus respectivos titulares; este repositorio no distribuye música.</sub>

---

## Qué incluye

<table>
  <tr>
    <td width="50%" valign="top">
      <p><b>Reproductor</b></p>
      <p>
        Portada en modo clásico o vinilo, fondo dinámico o desenfocado con los
        colores de la carátula, tema OLED y acento personalizable. Desliza la
        portada para cambiar de pista, ordena la cola, programa una pausa por
        minutos o al terminar el tema y recupera tu última sesión sin iniciar
        audio de golpe.
      </p>
    </td>
    <td width="50%" valign="top">
      <p><b>Biblioteca local</b></p>
      <p>
        Explora canciones, álbumes, artistas, carpetas, favoritos y playlists
        locales. Ordena y filtra desde controles separados, consulta tus
        estadísticas de escucha y elimina archivos de forma permanente con la
        confirmación nativa de Android.
      </p>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <p><b>Sonido y Hi-Fi</b></p>
      <p>
        Motor PCM propio en C con AudioTrack, AAudio, OpenSL ES y modo Yang
        Hi-Res (AAudio exclusivo cuando está disponible). Incluye EQ paramétrico
        de 10 bandas, preamplificador, limitador, perfiles por salida
        (altavoz, Bluetooth, Jack/AUX, USB) y monitor con espectro, pico, RMS y
        factor de cresta.
      </p>
    </td>
    <td width="50%" valign="top">
      <p><b>Navidrome</b></p>
      <p>
        Conecta tu servidor desde <b>Tú → Conexión a servidor</b> usando HTTPS
        o una IP privada en red local/VPN. Elige si reproducir el archivo
        original o un bitrate reducido, filtra canciones descargadas y desliza
        hacia abajo en <b>Canciones</b> para refrescar el catálogo.
      </p>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <p><b>YouTube integrado</b></p>
      <p>
        Cambia entre Dispositivo, Navidrome y YouTube en Inicio y Canciones.
        Incluye recomendaciones, autosugerencias, cuenta conectada opcional,
        reproductor de video con selector de calidad y comentarios, y descarga de
        audio o video a la carpeta que elijas.
      </p>
    </td>
    <td width="50%" valign="top">
      <p><b>Letras, datos y puente con Yin</b></p>
      <p>
        Lee letras integradas o importadas, busca letras sincronizadas en LRCLIB,
        completa carátulas y metadatos sin alterar los archivos originales y lee
        extractos de Wikipedia. En dispositivos compatibles,
        <a href="https://github.com/zXer0z/Yin-Control">Yin Control</a> puede
        encargarse de la salida de audio por el puente autenticado.
      </p>
    </td>
  </tr>
</table>

---

## Arquitectura

| Módulo | Función |
|---|---|
| `ui/` | Pantallas en Compose, reproductor, cola y biblioteca |
| `player/` | `MediaSession`, restauración de sesión, temporizador e historial |
| `audio/` + `cpp/` | Procesamiento PCM en C y backends de salida |
| `data/` + `lyrics/` | Biblioteca local, metadatos, Wikipedia, estadísticas y letras |
| `online/` | Catálogo, cuenta, reproducción y descargas de YouTube |
| `shared/yin-bridge/` | Protocolo autenticado para comunicarse con Yin Control |

Documentación técnica: [Motor de audio](docs/audio-engine.md) · [Puente con Yin](docs/yin-bridge.md) · [Metadatos y letras](docs/metadata-completion.md) · [Funciones de reproducción](docs/library-features.md)

---

## Compilar

Cada repositorio se compila por separado; Yang no necesita el código de Yin para usar su motor local.

**Requisitos:** JDK 17, Android SDK 36, Build Tools 36.0.0 y NDK r27c (`27.2.12479018`). El wrapper incluido usa Gradle 8.9. Configura `JAVA_HOME` y la ruta del SDK mediante `ANDROID_HOME` o un `local.properties` propio.

```powershell
git clone https://github.com/zXer0z/Yang-Player.git
cd Yang-Player
./tools/Prepare-DebugSigning.ps1
# Si no tienes el NDK instalado en el SDK:
./tools/Fetch-Ndk.ps1
./gradlew.bat :app:assembleRelease --console=plain
```

El APK queda en `app/build/outputs/apk/release/app-release.apk` (también hay `./gradlew` para Unix y puedes pasar `-PndkPath=RUTA_AL_NDK` si ya tienes el NDK instalado).

La configuración pública firma los builds con el keystore estándar de desarrollo de tu equipo (`Prepare-DebugSigning.ps1` crea uno si falta; no se publica ninguna clave privada). Para conectar compilaciones propias de Yang y Yin, compila ambas con el mismo keystore o pasa `-PyinCertSha256=...` / `-PyangCertSha256=...` según corresponda.

### Web del proyecto

La web está en `website/` (Astro) y se publica en GitHub Pages desde `main`:

```sh
cd website
npm ci
npm run dev
```

`npm run build` genera los archivos estáticos en `website/dist/`.

---

## Preguntas frecuentes

<details>
<summary><b>¿El formato que muestra Hi-Fi es exactamente lo que llega al DAC o a mis auriculares?</b></summary>
<br>

La telemetría distingue el formato solicitado del flujo abierto por la aplicación en Android. La resolución física del DAC interno o externo y el códec Bluetooth real dependen del dispositivo y del sistema.

</details>

<details>
<summary><b>¿Cómo configuro Navidrome si uso red local o VPN?</b></summary>
<br>

Ve a **Tú → Conexión a servidor** e introduce la URL de tu servidor junto con tu usuario y contraseña. Puedes usar HTTPS público o una dirección HTTP privada si accedes dentro de tu LAN o mediante VPN. Luego activa **Usar biblioteca del servidor**.

</details>

<details>
<summary><b>¿Completar metadatos o carátulas modifica mis archivos de audio?</b></summary>
<br>

No. Los complementos de carátulas, datos o letras se guardan dentro de Yang para conservar intactos tus archivos originales. En el caso de descargas desde YouTube, puedes completar metadatos o eliminar el archivo desde el menú de cada descarga.

</details>

<details>
<summary><b>¿Cómo recibo actualizaciones de la app?</b></summary>
<br>

Yang comprueba si hay versiones nuevas en GitHub Releases. Puedes revisarlo manualmente en **Tú → Ajustes → Buscar actualizaciones** y Android te pedirá confirmación antes de instalar. Un APK firmado con otra clave no puede actualizar una instalación previa con distinta firma.

</details>

---

## Créditos y fuentes

<p align="center">
  <a href="https://github.com/TeamNewPipe/NewPipeExtractor"><b>NewPipeExtractor</b></a> &nbsp;·&nbsp;
  <a href="https://lrclib.net"><b>LRCLIB</b></a> &nbsp;·&nbsp;
  <a href="https://www.wikipedia.org"><b>Wikipedia</b></a> &nbsp;·&nbsp;
  <a href="https://developer.apple.com/library/archive/documentation/AudioVideo/Conceptual/iTuneSearchAPI/"><b>Apple Catalog</b></a> &nbsp;·&nbsp;
  <a href="https://github.com/jellyfin/jellyfin-androidx-media"><b>Jellyfin FFmpeg (referencia Media3)</b></a>
</p>

---

## Licencia y aviso

Yang Player se distribuye bajo **GPL-3.0-or-later** junto con NewPipeExtractor v0.26.5. Consulta [LICENSE](LICENSE), los avisos en [NewPipe-NOTICES.md](app/src/main/assets/licenses/NewPipe-NOTICES.md) y las huellas de las dependencias en `app/libs` dentro de [dependency-sha256.json](docs/dependency-sha256.json).

- Wikipedia conserva su atribución y licencia CC BY-SA 4.0 en los extractos mostrados.
- La integración con YouTube es **no oficial** mediante NewPipeExtractor; este proyecto no está afiliado a YouTube, Apple, LRCLIB ni Wikipedia.
- Proyecto en desarrollo probado principalmente en un LG V60; el software se entrega tal cual, sin garantías.
