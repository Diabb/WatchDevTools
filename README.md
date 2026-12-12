# WatchDevTools

Quick-access Wear OS tile for developer settings, 1-tap Wireless debugging toggling, and live device/network diagnostics — all one swipe away without navigating through the full settings menu.

## Features

- **ADB Wi-Fi 1-Tap Toggle** - Toggle Wireless debugging (`adb_wifi_enabled`) directly from the tile after granting `WRITE_SECURE_SETTINGS` once via ADB; highlights in amber/orange (`#C85A00`) when active, displays the watch's local IPv4 address in the tile title, and automatically falls back to opening Developer options if the permission is not granted
- **Live Wi-Fi & Bluetooth Indicators** - Wi-Fi and Bluetooth shortcut buttons highlight in blue (`#1F4A8C`) when active and use AMOLED dark charcoal (`#242629`) when inactive
- **Technical Device Info (`Info` / `Infos`)** - Opens a pure-black AMOLED diagnostic screen (`DeviceInfoActivity`, scrollable via the rotating bezel) showing:
  - **Network**: active transport, IPv4, IPv6, gateway, DNS, Wi-Fi RSSI/link speed/band, and MAC address (displays `Hidden (Android 11+)` when masked by Android privacy restrictions, with an **About (MAC)** shortcut to system settings)
  - **ADB**: `ADB Wi-Fi`, `ADB`, and `WRITE_SECURE_SETTINGS` grant status
  - **Battery**: level, charging status, temperature, and voltage
  - **Memory**: available/total RAM and internal storage
  - **System**: model, Android/API version, security patch, build, and uptime
- **Dev Options, Wi-Fi & Bluetooth Shortcuts** - One-tap access to Developer options, Wi-Fi, and Bluetooth settings
- **Localized UI** - Supports English and French (`values-fr`) with `localeFilters` enabled

## Permissions

- `ACCESS_NETWORK_STATE` & `ACCESS_WIFI_STATE`: read-only local network diagnostics (no `INTERNET` permission, zero network calls)
- `WRITE_SECURE_SETTINGS` *(optional)*: granted once via ADB (`pm grant`) to enable 1-tap `ADB Wi-Fi` toggling; never prompts at runtime and falls back cleanly if omitted

## Installation

Download `WatchDevTools-1.0.apk` from the [WatchDevTools 1.0 release](https://github.com/FredApps/WatchDevTools/releases/tag/1.0).

Install it on a Wear OS watch with wireless debugging:

```bash
adb pair WATCH_IP:PAIRING_PORT
adb connect WATCH_IP:DEBUG_PORT
adb install -r WatchDevTools-1.0.apk
```

Optional: enable 1-tap `ADB Wi-Fi` toggling by granting `WRITE_SECURE_SETTINGS` once (persists across reboots):

```bash
adb shell pm grant com.fredapp.watchdevtools android.permission.WRITE_SECURE_SETTINGS
```

If you installed an earlier test build that used the old package name, remove it first:

```bash
adb uninstall com.fredapps.watchdevtools
```

The 1.0 release package is `com.fredapp.watchdevtools`.

## Add The Tile

Add the tile to your Wear OS device manually:

1. Long-press on any existing tile in the tile carousel
2. Tap **Add**
3. Find and select **DevTools**
4. The tile is now in your carousel

No app drawer icon - this is purely a tile-based utility.

## Building

```bash
./gradlew build
```

To build and install directly to a connected watch:

```bash
./gradlew installDebug
```

## Release Builds

Release APKs/AABs should be signed with your private Android signing key. Keep signing properties and keystores outside git; the repository ignores `local.properties`, `*.keystore`, `*.jks`, `*.apk`, and `*.aab`.

The GitHub 1.0 APK is debug-signed for direct sideloading from the release page.

Before publishing a release:

1. Update `versionCode` and `versionName` in `app/build.gradle.kts`
2. Build the release artifact with `./gradlew assembleRelease`
3. Sign the artifact using your local signing configuration

## Configuration

- **Min SDK:** 30 (Wear OS 7.0)
- **Compile SDK:** 36
- **Target SDK:** 35
- **Language:** Kotlin
- **Architecture:** Wear OS Protolayout (tile-based UI)
- **Tested on:** Samsung Galaxy Watch6 Classic LTE SM-R965F

## Development Notes

- The app uses `androidx.wear.tiles` and Protolayout for tile rendering with no background services or polling (0% idle battery impact)
- Unused dependencies were trimmed and R8 minification + resource shrinking (`isMinifyEnabled = true`, `isShrinkResources = true`) are enabled for release builds (~481 KB release APK)
- Resource caching is managed via `RESOURCES_VERSION`; bump this constant when layout schema changes
- Tile buttons invoke `LaunchDevOptionsActivity` (NoDisplay theme) for Settings intents and ADB Wi-Fi toggling, or `DeviceInfoActivity` for live diagnostics

## Package

- **Application ID:** `com.fredapp.watchdevtools`
- **Version:** 1.0.0
- **Namespace:** `com.fredapp.watchdevtools`

## License

WatchDevTools is licensed under the GNU General Public License v3.0. See [LICENSE](LICENSE) for details.
