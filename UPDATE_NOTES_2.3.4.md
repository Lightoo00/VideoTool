# VideoTool 2.3.4

## Tools: one dedicated panel per tool
- Trim, Compress, Convert and Enhance now each have their own options panel (no more hiding/showing children by index).
- Fixed: the "fast trim" checkbox was created but never added to the screen.
- Each tool starts from clean defaults when opened (crop, compression plan, codec, enhancement, audio cleanup).
- Enhance defaults to "Light" picture enhancement; Compress no longer shows enhancement controls.

## Mandatory updater (new Updater.kt)
- The update dialog can no longer be closed to keep using the old version: the only choices are install or exit.
- Fixed: coming back from Android's installer/unknown-sources screen could stack a second update dialog.
- A finished download is reused; the APK is checked to belong to com.videotool before install.
- Progress UI updates only when the percentage changes.

versionCode 9, versionName 2.3.4.
