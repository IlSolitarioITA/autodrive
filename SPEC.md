# AutoDrive Infotainment — Technical Spec

## 1. Architecture & Monorepo Modules
Single Android Gradle monorepo (Kotlin, Jetpack Compose, Kotlin DSL + `libs.versions.toml`):
- `:shared-protocol` (Pure Kotlin/JVM library): Shared `@Serializable` DTOs, WebSocket message contracts, constants. Zero Android dependencies.
- `:phone` (Android App - Companion): Background ForegroundService, cellular 4G/5G gateway + local HTTP proxy (port 8766) for tablet internet, MediaSession/NotificationListener bridge, GitHub Releases OTA downloader.
- `:headunit` (Android App - Car Tablet): Landscape-only Android Auto Coolwalk-inspired launcher/dock, native Google Maps integration (Intents + split-screen/overlay control), Media UI, Notification banners, Local Offline Voice Assistant (Vosk/Sherpa-ONNX), offline APK PackageInstaller.

## 2. Connectivity, Audio & Network Rules (CRITICAL)
- **Transport:** Tablet acts as Local Wi-Fi Host (Wi-Fi Direct / LocalOnlyHotspot) running a Ktor WebSocket Server on port `8765`.
- **Dual-Network on Phone:** Phone connects to Tablet Wi-Fi via `WifiNetworkSpecifier` WITHOUT calling `bindProcessToNetwork()`. Only the WebSocket client and local proxy bind to `localWifiNetwork.socketFactory`, while outbound proxy traffic binds to `cellularNetwork.socketFactory`, keeping 4G/5G active on the phone.
- **Internet for Google Maps:** `:phone` runs a lightweight HTTP CONNECT/forward proxy on port `8766` reachable over the local Wi-Fi link so Google Maps on the tablet has 4G/5G access without enabling the phone's hotspot.
- **Bluetooth & MCU Audio Policy:** Car tablet MCU Bluetooth is unreliable for data and keeps the A2DP audio channel muted until the native "Bluetooth Music" app is opened once. On startup/connect, `:headunit` launches the user-configured BT Music package name and brings `:headunit` back to foreground after ~600ms, leaving BT Music alive in background. BT handles ONLY audio (A2DP/HFP). All data, media metadata, album art, notifications, nav commands, and OTA APKs travel over the local WebSocket link.

## 3. Navigation Policy (Native Google Maps)
- `:headunit` uses `com.google.android.apps.maps` installed on the tablet via Android Intents (`google.navigation:q=...`, `geo:...`) in split-screen/multi-window alongside the Coolwalk dock/player.
- Favorites (Home, Work, Recents, Custom) are stored locally and synced between `:phone` and `:headunit`.

## 4. Core Protocol (`:shared-protocol`)
All messages implement `sealed interface AutoMessage` serialized via `kotlinx.serialization.json`:
- `Handshake(deviceName, appVersion, role)` & `Heartbeat(timestamp)`
- `MediaState(title, artist, album, isPlaying, positionMs, durationMs, artworkBase64?, volume, maxVolume, isFavorite)`
- `MediaCommand(action: PLAY_PAUSE | NEXT | PREV | VOLUME_UP | VOLUME_DOWN | SEEK | TOGGLE_FAVORITE, seekPositionMs?)`
- `NotificationEvent(id, appPackage, appName, title, text, timestamp)` & `NotificationAction(id, type: DISMISS | REPLY, replyText?)`
- `NavCommand(action: START_NAVIGATION | STOP_NAVIGATION | SEARCH, query?, lat?, lon?, label?)`
- `NavFavoritesSync(favorites: List<SavedPlace>)`
- `OtaOffer(versionCode, versionName, sha256, totalBytes)` -> `OtaRequest(accept: Boolean)` -> `OtaChunk(offset, dataBase64, isLast)`

## 5. Coding Constraints for AI Agent
- Always read `SPEC.md` first; modify ONLY files requested in the current prompt.
- Strict separation: UI state via `StateFlow`, side effects in repositories/services.
- Min SDK: 26 (Android 8.0) for `:headunit` compatibility, Target SDK: 35.
- No placeholder comments like `// TODO implement later` on core requested functions.
