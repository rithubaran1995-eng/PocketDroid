# IzzyOnDroid Submission Draft

Post as a new issue at: <https://gitlab.com/IzzyOnDroid/repo/-/issues/new>

*(Replace `<commit/tag>` once `v1.0.0` is published and signed on GitHub, and verify `fastlane/metadata/android/en-US/images/` includes screenshots.)*

---

**Title:** `Pocket Droid (io.github.rithubaran1995_eng.pocketdroid)`

### Application Details

- **Package Name (`applicationId`):** `io.github.rithubaran1995_eng.pocketdroid`
- **Source Code:** <https://github.com/rithubaran1995-eng/PocketDroid>
- **Releases (Signed APK, `arm64-v8a`):** <https://github.com/rithubaran1995-eng/PocketDroid/releases>
- **License:** `GPL-3.0-or-later`
- **Category:** System / Development (Self-hosted server)
- **APK Size:** ~6.5 MB (`arm64-v8a` only; well under 30 MB limit)
- **Fastlane Metadata:** Included in repo at `fastlane/metadata/android/en-US/`
- **Trackers / Ads / Proprietary SDKs:** None (AndroidX, Jetpack Compose, Apache Commons Compress, Kotlin Coroutines/Serialization, ZXing Core)

### Transparency & Policy Disclosures

1. **Runtime downloads (strictly opt-in, user-triggered):**
   - **Alpine Linux `3.23.8` (`aarch64`) minirootfs** — downloaded only when the user taps **Setup Alpine**, verified against a pinned SHA-256 checksum.
   - **Node.js & npm** — installed from official Alpine `apk` repositories inside the sandbox.
   - **`n8n` `2.50.16`** — installed via `npm` only when the user explicitly taps **Install** on the `n8n` module.
2. **Licensing note (`n8n`):**
   - Pocket Droid itself is `GPL-3.0-or-later`, and bundled `proot`/`talloc`/`libandroid-shmem` libraries are FOSS (`GPL-2.0+` / `LGPL-3.0+` / `BSD-3-Clause`).
   - `n8n` (downloaded only at runtime on user click, **not** bundled in the APK) uses the **Sustainable Use License** (fair-code / source-available, not OSI-approved FOSS). Please let me know if that requires an AntiFeature or policy decision.
3. **Bundled native libraries (`app/src/main/jniLibs/arm64-v8a/`):**
   - `libproot.so`, `libproot-loader.so`, `libtalloc.so`, and `libandroid-shmem.so` sourced from official Termux `aarch64` packages (documented in `THIRD_PARTY_NOTICES.md`).
4. **Network security:**
   - `res/xml/network_security_config.xml` permits cleartext HTTP **only** for `127.0.0.1` and `localhost` (used for the local `GET /healthz` probe).
   - No built-in self-updater.

### Checklist

- [x] Source code is public under an OSI-approved license (`GPL-3.0-or-later`).
- [x] Release APK is built with `dependenciesInfo { includeInApk = false; includeInBundle = false }`.
- [x] No trackers, analytics, or ads.
- [ ] Release tag `v1.0.0` pushed with signed `pocketdroid-v1.0.0-arm64-v8a.apk` and `SHA256SUMS.txt`.
- [ ] Phone screenshots added under `fastlane/metadata/android/en-US/images/phoneScreenshots/`.
