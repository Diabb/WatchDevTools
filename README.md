# WatchDevTools

Quick-access Wear OS app & tile for 1-tap developer toggles (Wireless debugging, Stay awake,
Animations) and live device diagnostics that Wear OS does not expose natively — ambient **dB sound
level**, live sensor readings, full battery/network/system info — from the app drawer, the Galaxy
Watch button double-press, or one swipe away in the tile carousel.

## Features

- **App + Tile Access** - Launches directly as **DevTools** from the watch app drawer (or Galaxy
  Watch button double-press) with a compact 3-column row of live 1-tap toggles (`ADB`, `Awake`,
  `Animations`), Wi-Fi/Bluetooth/Developer options shortcuts, and scrollable diagnostic cards
  (`DeviceInfoActivity`), or via the Material 3 Wear OS tile
- **ADB Wi-Fi, Stay Awake & Animations 1-Tap Toggles** - Toggle Wireless debugging
  (`adb_wifi_enabled`) and Stay awake while charging (`stay_on_while_plugged_in`) from the app or
  tile (`LoadAction`), cycle system animation scales (`1x` / `0.5x` / `0x`), or trigger a
  **Lockdown** (disables ADB Wi-Fi and resets animations to `1x`, two-tap confirmation) from the
  app, after granting `WRITE_SECURE_SETTINGS` once via ADB; displays the watch's local IPv4 address
  when ADB Wi-Fi is on (toggleable via **Header IP** in the **App** card) or battery % in the tile
  header when below 20%, and automatically falls back to Developer options if the permission is not
  granted
- **Live Wi-Fi & Bluetooth Indicators** - Wi-Fi and Bluetooth shortcut buttons adopt active colors
  when enabled and tonal surface colors when inactive; tapping outside a button refreshes the tile
  on demand
- **Device diagnostics (`Info` / `Infos`)** - Pure-black AMOLED screen (`DeviceInfoActivity`,
  scrollable via the rotating bezel, preserves scroll position on live refreshes, long-press any
  read-only row to copy its value) organized into 5 cards (plus a contextual **Lockdown** button
  under the quick controls whenever ADB or custom animations are active):
    - **Network**: active transport, VPN status, Wi-Fi SSID (when location permission & location
      services are enabled), IPv4 (also tap the header badge to copy), IPv6, gateway, DNS, Private
      DNS (`LinkProperties`), active HTTP proxy (when configured), and Wi-Fi RSSI / link speed /
      band + channel
    - **Sensors**: on-demand ambient sound meter (`~dB` + peak + live bar via `AudioRecord`; tap
      the level row while running to reset the peak; stopped automatically in `onPause()`) and
      on-demand **Live** permission-free sensor readings (barometer `hPa` + estimated altitude,
      ambient light `lux`, compass heading + magnetic field `µT`, off-body wrist status,
      accelerometer `g`, gyroscope `°/s` — all stopped automatically in `onPause()`)
    - **Battery**: level, charging status with power source (AC / USB / Wireless / Dock), power
      saver indicator (when active), health, temperature, **Thermal** throttling status + headroom
      (`PowerManager`), voltage, instant current (`mA`), and charge counter (`mAh`, when
      supported) — live-updated from `ACTION_BATTERY_CHANGED` broadcasts
    - **System**: available/total RAM and internal storage, model, Android/API version, security
      patch, uptime, and a collapsible **Details** section (SoC + core count, GPU OpenGL ES + Vulkan
      version, build, supported ABIs, kernel release, display resolution/DPI/refresh rate/shape,
      font scale + screen timeout, NFC state + shortcut, hardware Keystore/KeyMint/StrongBox, boot
      count)
    - **App**: `WRITE_SECURE_SETTINGS` grant status (tap to copy the `pm grant` command when not
      granted; plus `ADB USB` warning when active), theme switcher (**Default** with staggered
      card entrance on open / **Matrix** with live rain background + CRT scanline/vignette
      overlay / **Cyberpunk** with drifting aurora background, also cycleable via a 7-tap
      Easter egg on the header), **Header IP** toggle, and app version
- **Dev Options, Wi-Fi & Bluetooth Shortcuts** - One-tap access to Developer options, Wi-Fi, and
  Bluetooth settings, plus an **About** button at the bottom
- **Localized UI** - Supports English and French (`values-fr`) with `localeFilters` enabled

## Permissions

- `ACCESS_NETWORK_STATE` & `ACCESS_WIFI_STATE`: read-only local network diagnostics (no `INTERNET`
  permission, zero network calls)
- `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` *(optional)*: requested on demand only when
  tapping the `SSID` row in `DeviceInfoActivity` to read the connected Wi-Fi network name (Android
  requires location permission + Location enabled to unmask SSID)
- `RECORD_AUDIO` *(optional)*: requested on demand only when tapping **Mic → Measure (~dB)** in the
  **Sensors** card; audio is processed in memory for RMS dB estimation only (never saved or
  transmitted) and released immediately on stop or `onPause()`
- `WRITE_SECURE_SETTINGS` *(optional)*: granted once via ADB (`pm grant`) to enable 1-tap
  `ADB Wi-Fi`, `Stay awake`, and `Animations` toggling; never prompts at runtime and falls back
  cleanly if omitted

## Installation

Download the latest `WatchDevTools-*.apk` (and verify `SHA256SUMS.txt`)
from [Releases](https://github.com/Diabb/WatchDevTools/releases).

Install it on a Wear OS watch with wireless debugging:

```bash
adb pair WATCH_IP:PAIRING_PORT
adb connect WATCH_IP:DEBUG_PORT
adb install -r WatchDevTools-1.1.0.apk
```

Optional: enable 1-tap `ADB Wi-Fi` and `Stay awake` toggling by granting `WRITE_SECURE_SETTINGS`
once (persists across reboots):

```bash
adb shell pm grant com.fredapp.watchdevtools android.permission.WRITE_SECURE_SETTINGS
```

If you installed an earlier test build that used the old package name, remove it first:

```bash
adb uninstall com.fredapps.watchdevtools
```

The 1.0 release package is `com.fredapp.watchdevtools`.

## Add The Tile (Optional)

You can use **DevTools** directly from the app drawer, or also add the tile to your Wear OS
carousel:

1. Long-press on any existing tile in the tile carousel
2. Tap **Add**
3. Find and select **DevTools**
4. The tile is now in your carousel

## Scripting (`adb shell am start`)

Both exported activities can be launched directly from ADB:

```bash
# Open DevTools at the top controls
adb shell am start -n com.fredapp.watchdevtools/.DeviceInfoActivity

# Open DevTools scrolled straight to the diagnostic cards
adb shell am start -n com.fredapp.watchdevtools/.DeviceInfoActivity --ez scroll_to_info true

# Open an allowlisted system Settings screen via the launcher trampoline
# (APPLICATION_DEVELOPMENT_SETTINGS, WIFI_SETTINGS, or BLUETOOTH_SETTINGS)
adb shell am start -n com.fredapp.watchdevtools/.LaunchDevOptionsActivity \
  --es settings_action android.settings.WIFI_SETTINGS
```

## Troubleshooting

- **1-tap toggles open Developer options instead of toggling**: `WRITE_SECURE_SETTINGS` is not
  granted yet. Run
  `adb shell pm grant com.fredapp.watchdevtools android.permission.WRITE_SECURE_SETTINGS` once
  (persists across reboots).
- **ADB Wi-Fi switches back OFF right after toggling ON**: Android's `AdbDebuggingManager` only
  keeps Wireless debugging enabled on a Wi-Fi network you have previously trusted via **Developer
  options → Wireless debugging → Pair device**. Connect to Wi-Fi and pair once from system settings.
- **Tile looks stale**: tap any empty area of the tile to trigger an immediate refresh, or open and
  close the app. If the tile still doesn't update after an upgrade, remove it from the carousel and
  add it again.

## Building

```bash
./gradlew build
```

To build and install directly to a connected watch:

```bash
./gradlew installDebug
```

## Release Builds

Release APKs should be signed with your private Android signing key. Keep signing properties and
keystores outside git; the repository ignores `local.properties`, `*.keystore`, `*.jks`, `*.apk`,
and `*.aab`.

Local signed release build:

```bash
SIGNING_STORE_FILE=/path/to/release.keystore \
SIGNING_STORE_PASSWORD=... \
SIGNING_KEY_ALIAS=... \
SIGNING_KEY_PASSWORD=... \
./gradlew assembleRelease
```

CI releases are automated by `.github/workflows/release.yml` on `v*` tags when the repository
secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD` are configured. Each
release attaches the signed APK and `SHA256SUMS.txt`.

Before tagging a release:

1. Update `versionCode` and `versionName` in `app/build.gradle.kts`
2. Tag and push (`git tag v1.1.0 && git push origin v1.1.0`)

## Project Structure

```text
WatchDevTools/
├── .github/
│   ├── dependabot.yml
│   └── workflows/
│       ├── android.yml                  # CI: build, unit tests, lint, APK artifacts
│       └── release.yml                  # Tag-triggered signed release APK + SHA256SUMS
├── app/
│   ├── build.gradle.kts                 # App module config (AGP, Kotlin, R8, Wear Tiles deps)
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml      # Permissions, activities, Wear OS tile service
│       │   ├── kotlin/com/fredapp/watchdevtools/
│       │   │   ├── DeviceInfoActivity.kt      # Main Wear OS screen (singleTask, 3×2 controls + 5 diagnostic cards)
│       │   │   ├── DevOptionsTileService.kt   # Material 3 Wear OS tile + LoadAction toggles
│       │   │   ├── DevSettings.kt             # Themes, palettes, Settings.Global snapshot & toggles
│       │   │   ├── FormatUtils.kt             # Pure formatters (battery, uptime, wifi channel, ~dB, vulkan, keystore, compass, barometer, gyro)
│       │   │   ├── LaunchDevOptionsActivity.kt# No-UI trampoline for allowlisted Settings actions
│       │   │   ├── LiveSensorsMonitor.kt      # On-demand permission-free live sensor monitor (baro, light, compass, wrist, accel, gyro)
│       │   │   ├── NetworkDiagnostics.kt      # LinkProperties / NetworkInterface address collection
│       │   │   ├── SoundMeter.kt              # On-demand AudioRecord ambient ~dB + peak worker
│       │   │   └── ThemeEffectsViews.kt       # Matrix rain/CRT, Cyberpunk aurora & 7-tap Easter egg Canvas views
│       │   └── res/
│       │       ├── drawable/            # 10 vector icons & 3×2 tile preview
│       │       ├── mipmap-anydpi/       # Adaptive launcher icon
│       │       ├── values/strings.xml   # English strings
│       │       ├── values-fr/strings.xml# French strings
│       │       └── xml/data_extraction_rules.xml # Disables cloud backup & device transfer
│       └── test/kotlin/com/fredapp/watchdevtools/
│           ├── FormatUtilsTest.kt       # Unit tests for pure formatting & math helpers
│           └── SupportedSettingsActionTest.kt # Unit tests for Settings action allowlist
├── gradle/
│   ├── libs.versions.toml               # Version catalog
│   └── wrapper/                         # Gradle wrapper
├── build.gradle.kts                     # Root Gradle config (redirects Windows build dir out of OneDrive)
├── COLLABORATORS.md
├── gradle.properties
├── gradlew
├── gradlew.bat
├── LICENSE
├── README.md
└── settings.gradle.kts
```

## Configuration

- **Min SDK:** 30 (Wear OS 3.0+)
- **Compile SDK:** 36
- **Target SDK:** 36
- **Language:** Kotlin
- **Build toolchain:** AGP 9.5.3 · Gradle 9.9.4 · Java 17
- **Dependencies:** Wear Tiles 1.6.2, ProtoLayout & ProtoLayout Material 3 1.4.2, JUnit 4.13.2
- **Architecture:** Wear OS ProtoLayout Material 3 (`Material3TileService`)
- **Tested on:** Samsung Galaxy Watch6 Classic LTE SM-R965F, Galaxy Watch7 SM-R960

## Development Notes

- The app uses `androidx.wear.tiles` (`Material3TileService`) and
  `androidx.wear.protolayout:protolayout-material3` with automatic inline resource registration and
  no background services
- Unit tests (`./gradlew testDebugUnitTest`, also run by CI via `./gradlew build`) cover the pure
  helpers in `FormatUtils.kt` and the Settings-action allowlist in `LaunchDevOptionsActivity`
- `allWarningsAsErrors` is enabled, so the Kotlin compile is warning-free; lint reports 0 errors
- Unused dependencies were trimmed and R8 minification + resource shrinking
  (`isMinifyEnabled = true`, `isShrinkResources = true`) are enabled for release builds
- Privileged `Settings.Global` toggles run inside `DevOptionsTileService` via ProtoLayout
  `LoadAction` (protected by `BIND_TILE_PROVIDER`); `LaunchDevOptionsActivity` (NoDisplay theme)
  only opens allowlisted Settings screens, and `DeviceInfoActivity` (`singleTask`, keeps screen
  awake only during active mic/live sensor measurements) displays live diagnostics

## Package

- **Application ID:** `com.fredapp.watchdevtools`
- **Version:** 1.1.0
- **Namespace:** `com.fredapp.watchdevtools`

## License

WatchDevTools is licensed under the GNU General Public License v3.0. See [LICENSE](LICENSE) for
details.
