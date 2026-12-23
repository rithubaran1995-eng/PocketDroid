# Third-Party Notices

PocketDroid itself is licensed under the **GNU General Public License v3.0 or later (`GPL-3.0-or-later`)** — see [LICENSE](LICENSE).

## Bundled Native Binaries (`app/src/main/jniLibs/arm64-v8a/`)

The following `arm64-v8a` binaries are currently bundled from official Termux `aarch64` packages (`libtalloc.so.2` `DT_NEEDED`/`DT_SONAME` patched to `libtalloc.so` for Android dynamic linking):

| Binary | Project | License | Upstream Source |
| --- | --- | --- | --- |
| `libproot.so` | PRoot (Termux fork) | GPL-2.0-or-later | <https://github.com/termux/proot> |
| `libproot-loader.so` | PRoot Loader (Termux fork) | GPL-2.0-or-later | <https://github.com/termux/proot> |
| `libtalloc.so` | Samba `talloc` | LGPL-3.0-or-later | <https://talloc.samba.org/> |
| `libandroid-shmem.so` | `libandroid-shmem` | BSD-3-Clause | <https://github.com/termux/libandroid-shmem> |

## Downloaded at Runtime (Not Bundled in the APK)

These components are downloaded only when the user explicitly taps **Setup Alpine** or **Install**:

| Component | Version | License | Notes |
| --- | --- | --- | --- |
| Alpine Linux minirootfs (`aarch64`) | `3.23.8` | Various FOSS (GPL, MIT, BSD, ISC, etc.) | SHA-256 pinned in `AlpineInstaller.kt` |
| Node.js & npm (via Alpine `apk`) | `v24.x` / `11.x` | MIT / Artistic-2.0 | Installed from official Alpine repositories |
| `n8n` (via `npm`) | `2.50.16` | **Sustainable Use License** (fair-code / source-available) | Not OSI-approved FOSS. Commercial hosting/resale as a managed service is restricted. See <https://github.com/n8n-io/n8n/blob/master/LICENSE.md>. |

## Android & JVM Libraries

Declared in `gradle/libs.versions.toml`:

- AndroidX (`core-ktx`, `activity-compose`, `lifecycle-*`, `navigation-compose`, `compose-*`) — Apache-2.0
- Kotlin Coroutines & Kotlinx Serialization — Apache-2.0
- Apache Commons Compress (`org.apache.commons:commons-compress`) — Apache-2.0
- ZXing Core (`com.google.zxing:core`) — Apache-2.0
- JUnit 4 (tests only) — EPL-1.0
