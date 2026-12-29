# null-pdf

Lector PDF ultraligero para Android (`Pdf`).

## Especificaciones

- **Application ID**: `com.nulldnx.pdf`
- **Versión**: `1.0.0` (`versionCode = 1`)
- **SDK**: `minSdk 21` / `targetSdk 34` / `compileSdk 34`
- **Lenguaje**: Kotlin

## Características

- Diseñado como **plugin/visor puro** (sin icono en el launcher ni interfaz de biblioteca).
- Ajuste automático de ancho de contenido al rotar la pantalla (estilo ReadEra) con márgenes calibrados.
- Renderizado optimizado para pantallas de baja resolución.
- Alternancia de tema **claro/oscuro** persistente (`ReadingTheme.kt`, `ThemeUtils.kt`).

## Estructura principal

- `ReaderActivity.kt`, `PdfPagesAdapter.kt`, `PdfDbHelper.kt`, `RecentDoc.kt`, `ReadingTheme.kt`, `ThemeUtils.kt`

## Compilación

```bash
./gradlew assembleDebug
```
