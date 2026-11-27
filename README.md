<div align="center">

<img src="docs/assets/yang-icon.png" width="96" alt="Yang Player">

# Yang Player

Reproductor de música para Android. Junta la música del teléfono, tu servidor Navidrome y YouTube en una sola app, con un motor de audio propio escrito en C.

[![Release](https://img.shields.io/github/v/release/zXer0z/Yang-Player?style=flat-square&color=E5A93C&label=release&logo=github)](https://github.com/zXer0z/Yang-Player/releases/latest)
[![Descargas](https://img.shields.io/github/downloads/zXer0z/Yang-Player/total?style=flat-square&color=4C566A&label=descargas)](https://github.com/zXer0z/Yang-Player/releases)
![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-Compose-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
[![Licencia](https://img.shields.io/github/license/zXer0z/Yang-Player?style=flat-square&color=4C566A&label=licencia)](LICENSE)

[**Descargar APK**](https://github.com/zXer0z/Yang-Player/releases/latest) · [Web del proyecto](https://zxer0z.github.io/Yang-Player/) · [Yin Control](https://github.com/zXer0z/Yin-Control)

</div>

<br>

<p align="center">
  <img src="docs/screenshots/home.webp" width="32%" alt="Inicio con la biblioteca del dispositivo">
  <img src="docs/screenshots/youtube.webp" width="32%" alt="Inicio con recomendaciones de YouTube">
  <img src="docs/screenshots/songs.webp" width="32%" alt="Lista de canciones">
</p>
<p align="center">
  <img src="docs/screenshots/player.webp" width="32%" alt="Reproductor con portada en vinilo">
  <img src="docs/screenshots/lyrics.webp" width="32%" alt="Letras sincronizadas">
  <img src="docs/screenshots/hifi.webp" width="32%" alt="Monitor de audio en la pestaña Hi-Fi">
</p>

## Funciones

| Área | Qué incluye |
| :--- | :--- |
| **Música local** | Canciones, álbumes, artistas, carpetas, favoritos y playlists. Ordenación, filtros y estadísticas de escucha. |
| **Navidrome** | Conexión por HTTPS o IP local/VPN, eligiendo entre el archivo original o un bitrate reducido. |
| **YouTube** | Búsqueda, recomendaciones y cuenta opcional. Video con selector de calidad, PiP, comentarios y descarga de audio o video. |
| **Hi-Fi** | Salida por `AudioTrack`, `AAudio` u `OpenSL ES`, EQ paramétrico de 10 bandas, preamplificador, limitador, perfiles por salida (altavoz, Bluetooth, jack, USB) y monitor de espectro, pico y RMS. |
| **Letras y datos** | Letras sincronizadas de LRCLIB, carátulas y metadatos faltantes, y extractos de Wikipedia. |
| **Aspecto** | Portada clásica o en vinilo, fondo con los colores de la carátula, tema OLED y color de acento a elegir. |
| **Yin Control** | App complementaria que puede encargarse del procesado y la salida en dispositivos compatibles. Ver [Yin Control](https://github.com/zXer0z/Yin-Control). |

```mermaid
flowchart LR
    S["Local · Navidrome · YouTube"] --> E["Motor propio en C<br/>(AudioTrack · AAudio · OpenSL ES)"]
    E --> O["Salida de audio"]
    S -.->|"Opcional (root)"| Y["Yin Control<br/>(DSP FFmpeg 64-bit)"]
    Y -.-> O
```

> [!NOTE]
> El completado de letras, carátulas y datos de Wikipedia nunca modifica tus archivos de audio.

## Instalación

Descarga el APK desde [Releases](https://github.com/zXer0z/Yang-Player/releases/latest) (Android 8.0 o superior). Las actualizaciones se buscan desde **Tú → Ajustes → Buscar actualizaciones**.

## Compilar

Necesitas JDK 17, Android SDK 36 (Build Tools 36.0.0) y NDK r27c (`27.2.12479018`). Define `JAVA_HOME` y `ANDROID_HOME`, o usa un `local.properties`.

```powershell
git clone https://github.com/zXer0z/Yang-Player.git
cd Yang-Player
./tools/Prepare-DebugSigning.ps1
./tools/Fetch-Ndk.ps1          # solo si no tienes el NDK
./gradlew.bat :app:assembleRelease
```

El APK queda en `app/build/outputs/apk/release/`.

<details>
<summary>Notas de compilación en Linux/macOS y firma con Yin Control</summary>

- En Linux/macOS usa `./gradlew` en lugar de `./gradlew.bat`; si el NDK está en otra ruta, pasa `-PndkPath=...`.
- El build se firma con el keystore de depuración de tu equipo (`Prepare-DebugSigning.ps1` lo crea si no existe). Un APK firmado con otra clave no puede actualizar una instalación de la release oficial.
- Para que tus builds de Yang y Yin se comuniquen, fírmalos con la misma clave o usa `-PyinCertSha256=...` / `-PyangCertSha256=...`.

</details>

## Documentación y web

- Detalles técnicos en [docs/](docs): [motor de audio](docs/audio-engine.md), [puente con Yin](docs/yin-bridge.md) y [metadatos y letras](docs/metadata-completion.md).
- Código de la web en [`website/`](website) (Astro).

## Licencia

[GPL-3.0-or-later](LICENSE). Incluye [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) v0.26.5 ([avisos](app/src/main/assets/licenses/NewPipe-NOTICES.md), [hashes de `app/libs`](docs/dependency-sha256.json)).

Usa datos de [LRCLIB](https://lrclib.net), [Wikipedia](https://www.wikipedia.org) (CC BY-SA 4.0) y la [API de búsqueda de Apple](https://developer.apple.com/library/archive/documentation/AudioVideo/Conceptual/iTuneSearchAPI/), y toma como referencia [jellyfin-androidx-media](https://github.com/jellyfin/jellyfin-androidx-media). La integración con YouTube no es oficial y el proyecto no está afiliado a ninguno de estos servicios. Las carátulas de las capturas pertenecen a sus autores.
