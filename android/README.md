# PDF Watermark for Android

Android port of the CLI in this repository: pick one or more PDFs (or a whole folder),
type a watermark text, and get 45° tiled watermark copies — fully offline.

- **Targets Android 17** (`compileSdk = 37`, `targetSdk = 37`), minSdk 29 (Android 10).
- **No storage or network permission requested.** No `READ_MEDIA_*`, no
  `MANAGE_EXTERNAL_STORAGE`, no `INTERNET`. (The only merged permission is AndroidX's
  self-defined `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`, invisible to the user.)
  Files come from the system document picker's per-item grant; folder mode gets access
  only to the exact folder tree the user picked. Inputs are never scanned or listed
  outside that grant.
- **No background process survives leaving.** There is no `Service`, no
  `WorkManager`/`JobScheduler`, no alarms, no foreground notification. The job runs
  on one `ExecutorService` owned by `MainActivity`; `onDestroy()` (back, finish, or
  swipe from Recents) sets the cancel flag, interrupts the worker, and deletes temp
  files. Swiping the app away leaves nothing running.
- **Outputs**: picked files → `Download/PDF-Watermark/` via `MediaStore.Downloads`
  (scoped storage, no permission); picked folder → `watermarked/` inside that tree,
  mirroring subfolders. Existing outputs are skipped.

## How it works

- `PdfEngine` uses **PDFBox-Android** (`com.tom-roush:pdfbox-android`) to append to
  every page of an existing PDF.
- The watermark is drawn by Android's own `Canvas` with `Typeface.DEFAULT` at 45°,
  tiled over the page at 16% opacity, and stamped as a transparent PNG image — so
  any Chinese/Unicode watermark text renders with the system font, offline, without
  bundling or embedding a font. Pages stored with `/Rotate 90/180/270` are
  pre-rotated so the text stays diagonal in the viewer.
- Page count, page size, and body text are preserved; the watermark is an overlay
  image, not a re-render of the document.

## Build

Requirements: JDK 17+, Android SDK Platform 37.0 and Build-Tools 37.0.0.

```bash
cd android
export ANDROID_HOME="$HOME/Android/Sdk"      # or set sdk.dir in local.properties
./gradlew :app:assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The Gradle wrapper pins Gradle 9.9.4 and Android Gradle Plugin 9.5.3.

### Signed release build

Release signing reads credentials from `~/.config/pdf-watermark/signing.properties`
(`0600`, with `storeFile`, `storePassword`, `keyAlias`, `keyPassword`) or from the
`PDFWM_KEYSTORE`, `PDFWM_STORE_PASSWORD`, `PDFWM_KEY_ALIAS`, `PDFWM_KEY_PASSWORD`
environment variables. Neither the keystore nor its passwords belong in this repo.
Without those values `assembleRelease` still builds, just unsigned.

```bash
./gradlew :app:assembleRelease
# APK: app/build/outputs/apk/release/app-release.apk (signed with APK Signature Scheme v2)
apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
```

Create a keystore once (keep it safe; future updates must use the same key):

```bash
keytool -genkeypair -keystore ~/.config/pdf-watermark/pdf-watermark-release.jks \
  -storetype PKCS12 -alias pdfwatermark -keyalg RSA -keysize 4096 -validity 10000
```

## UI

- Watermark text field (prefill example `仅供本人保租房申请` in the hint only)
- **Pick PDF files** → system file picker, multi-select (`application/pdf`)
- **Pick a folder** → system folder picker, recursive PDF scan
- Progress line with page counter, **Cancel** button, final written/skipped/failed
  summary, and a short privacy note

## Limits

- Password-protected PDFs are reported as failed (no password prompt yet).
- Very large pages are downscaled so the watermark bitmap stays bounded (1600 px
  long side); the text is still crisp because it is generated at that resolution.
- Watermark style is fixed at 45°, 16% opacity, 9% of the shorter page side — the
  same defaults as the CLI.
