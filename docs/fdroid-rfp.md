# F-Droid RFP (Request For Packaging) Draft

Post as a new issue at: <https://gitlab.com/fdroid/rfp/-/issues/new>

---

**Title:** `Pocket Droid - Self-hosted Alpine Linux & n8n server via PRoot`

### App Information

- **Application ID:** `io.github.rithubaran1995_eng.pocketdroid`
- **Source Repo:** <https://github.com/rithubaran1995-eng/PocketDroid>
- **License:** `GPL-3.0-or-later`
- **Supported ABI:** `arm64-v8a`
- **Min / Target / Compile SDK:** `29` / `37` / `37`
- **AGP / Kotlin:** `9.5.3` / `2.2.10`
- **Summary:** Runs a sandboxed Alpine Linux environment via PRoot (no root) and hosts modular services such as n8n 24/7 with a Material 3 UI.
- **AntiFeatures / Disclosures:** See open policy questions below.

### Questions for F-Droid Reviewers Before Full Packaging Work

Before converting the native binaries to full source builds and preparing a reproducible build recipe, I want to confirm whether Pocket Droid is eligible under F-Droid's inclusion policy:

1. **`n8n` licensing (Sustainable Use License):**
   - Pocket Droid itself is `GPL-3.0-or-later` and does **not** bundle `n8n` in the APK.
   - However, its first built-in module (`N8nModule`) lets the user explicitly click **Install** to download and run `n8n` `2.50.16` via `npm` inside Alpine Linux. `n8n` is licensed under the **Sustainable Use License** (fair-code / source-available, restricts commercial resale/managed hosting, not OSI-approved FOSS).
   - Would F-Droid accept this with an AntiFeature (e.g., `NonFreeDep` / `NonFreeNet`), or would the built-in module catalog need to offer only OSI-FOSS services?
2. **Prebuilt native libraries in `app/src/main/jniLibs/arm64-v8a/`:**
   - Currently `libproot.so`, `libproot-loader.so`, `libtalloc.so`, and `libandroid-shmem.so` are sourced from Termux `aarch64` `.deb` packages (`THIRD_PARTY_NOTICES.md`).
   - I understand main F-Droid requires compiling these 4 libraries from source (`termux/proot`, `talloc`, `termux/libandroid-shmem`) during the build — if item 1 is accepted, I will replace the prebuilt `.so` files with NDK/CMake source builds (or an F-Droid `build:` recipe) and verify reproducible builds.
3. **Toolchain support:**
   - The project currently uses `compileSdk = 37`, `targetSdk = 37`, `AGP = 9.5.3`, and `composeBom = 2026.08.00`. Please let me know if F-Droid's buildserver requires pinning to an older stable SDK/AGP release.
4. **Already prepared for F-Droid:**
   - Unique `applicationId` (`io.github.rithubaran1995_eng.pocketdroid`)
   - `dependenciesInfo { includeInApk = false; includeInBundle = false }`
   - Optional release signing (unsigned builds work out of the box)
   - `fastlane/metadata/android/en-US/` metadata structure
   - Zero trackers, ads, or proprietary SDKs
   - Cleartext HTTP restricted strictly to `127.0.0.1` and `localhost`
