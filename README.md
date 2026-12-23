# Pocket Droid

Run a sandboxed **Alpine Linux** environment on Android (no root required, via `proot`) and host self-hosted services such as **n8n** 24/7 from a Material 3 Jetpack Compose GUI.

[![Get it on Obtainium](assets/badge_obtainium.png)](obtainium://app/%7B%22id%22%3A%22io.github.rithubaran1995_eng.pocketdroid%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Frithubaran1995-eng%2FPocketDroid%22%2C%22author%22%3A%22rithubaran1995-eng%22%2C%22name%22%3A%22Pocket%20Droid%22%2C%22additionalSettings%22%3A%22%7B%5C%22apkFilterRegEx%5C%22%3A%5C%22arm64-v8a%5C%5C%5C%5C.apk%24%5C%22%7D%22%7D)

## Downloads

- **GitHub Releases:** [Latest release APK (`arm64-v8a`)](https://github.com/rithubaran1995-eng/PocketDroid/releases/latest)
- **Obtainium:** Tap the badge above or import [`obtainium-config.json`](obtainium-config.json)
- **Komi Store:** Automatically tracks public GitHub Releases (`pocketdroid-<version>-arm64-v8a.apk`)
- **F-Droid / IzzyOnDroid:** Not yet listed (see [Distribution status](#distribution-status))

Verify downloaded APKs against `SHA256SUMS.txt` attached to each release.

## Features

- **No-root Alpine Linux runtime:** Downloads Alpine `3.23.8` (`aarch64`) minirootfs with pinned SHA-256 verification and runs it under `proot`.
- **Modular service architecture:** `SupervisorService` (`foregroundServiceType="specialUse"`) manages enabled `Module` implementations registered in `ModuleRegistry`, with 15s checks, exponential backoff, crash-loop protection (5 failures), partial wake lock, Wi-Fi lock, charging-only mode, and boot-on-charge support.
- **Built-in `n8n` module (`2.50.16`, port `5678`):** HTTP `GET /healthz` monitoring with debouncing and 600s startup grace, pre-launch port-in-use guard, clean process-tree shutdown (`SIGTERM` → `SIGKILL` fallback), and low-overhead runtime environment variables.
- **Connect on local network:** Ranks active phone IPv4 addresses (Hotspot, Wi-Fi, USB/Ethernet), displays a scannable QR code, Copy/Share buttons, **Allow other devices on the network** (`N8N_LISTEN_ADDRESS`), and an optional validated **Address for webhook links** (`N8N_WEBHOOK_URL` / `N8N_EDITOR_BASE_URL`).
- **Live monitoring cards:** RAM, app-only CPU (`/proc/self/stat`), storage, Wi-Fi/app network rates, and battery level/charging/temperature (with > 40 °C warning).
- **Alpine CLI & rotating logs:** Interactive `/bin/sh` shell with **Running… / Ready** status tracking, command history, and a log viewer backed by rotating files (1 MiB × 3).

## Screenshots

| Dashboard | Alpine CLI | Logs | Settings |
| :---: | :---: | :---: | :---: |
| ![Dashboard](fastlane/metadata/android/en-US/images/phoneScreenshots/1_dashboard.png) | ![Alpine CLI](fastlane/metadata/android/en-US/images/phoneScreenshots/2_cli.png) | ![Logs](fastlane/metadata/android/en-US/images/phoneScreenshots/3_logs.png) | ![Settings](fastlane/metadata/android/en-US/images/phoneScreenshots/4_settings.png) |

*(Rendered from Jetpack Compose `@Preview` screens; swap with live device captures anytime.)*

## Requirements

- Android 10 (API 29) or newer
- `arm64-v8a` (64-bit ARM) device

## Security & Privacy Notes

- No ads, analytics, or telemetry.
- Cleartext HTTP is permitted only for loopback (`127.0.0.1` and `localhost`) via `network_security_config.xml` for local `/healthz` checks.
- When **Allow other devices on the network** is enabled, `n8n` binds to `0.0.0.0:5678` — anyone on your Wi-Fi or hotspot can reach the login page. Use strong hotspot and `n8n` passwords.
- `Alpine Linux`, `Node.js`, and `n8n` are downloaded only when you explicitly tap **Setup Alpine** or **Install**.

## Build from Source

```bash
./gradlew testDebugUnitTest assembleDebug
```

For signed release builds, create an untracked `keystore.properties` in the project root (or set `KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` environment variables):

```properties
storeFile=path/to/your-release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

Without signing credentials, `./gradlew assembleRelease` builds an unsigned APK cleanly.

### GitHub Actions Release Workflow

To publish signed APKs automatically on `v*` tags via [`.github/workflows/release.yml`](.github/workflows/release.yml), add these repository secrets:

- `KEYSTORE_BASE64` (`base64` of your `.jks` keystore)
- `KEYSTORE_PASSWORD`
- `KEY_ALIAS`
- `KEY_PASSWORD`

## Distribution Status

- **GitHub Releases / Obtainium / Komi Store:** Ready after creating the public repo, adding signing secrets, and pushing tag `v1.0.0`.
- **IzzyOnDroid / Main F-Droid:** Requires follow-up before submission:
  1. Replace the 4 prebuilt `.so` libraries in `app/src/main/jniLibs/arm64-v8a/` with source builds (required for main F-Droid).
  2. Confirm policy compatibility for `n8n` (licensed under the **Sustainable Use License**, not OSI-approved FOSS).
  3. Confirm release APK size (≤ 30 MB for IzzyOnDroid) and `compileSdk 37` / AGP `9.5.3` builder availability.

## License & Third-Party Notices

Pocket Droid is licensed under **GPL-3.0-or-later** — see [LICENSE](LICENSE).
See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for bundled `proot`/`talloc`/`libandroid-shmem` attributions and runtime-downloaded component licenses (including `n8n`'s Sustainable Use License).
