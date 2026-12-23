# Third-Party Notices

PocketDroid itself is licensed under the **GNU General Public License v3.0 or later (`GPL-3.0-or-later`)** — see [LICENSE](LICENSE).

## Native Binaries Built from Source (`scripts/build-native.sh`)

All 4 `arm64-v8a` native binaries are compiled reproducibly from pinned upstream source code (no prebuilt `.so` blobs committed in git):

| Output Binary | Upstream Project | Version / Pinned Ref | License | Source Location |
| --- | --- | --- | --- | --- |
| `libproot.so` | [`termux/proot`](https://github.com/termux/proot) | `v5.1.107.102` (`52d65a4dc140ca554d241a1438ddd4f6b00c9813`) | GPL-2.0-or-later | git submodule `third_party/proot` |
| `libproot-loader.so` | [`termux/proot`](https://github.com/termux/proot) | `v5.1.107.102` (`52d65a4dc140ca554d241a1438ddd4f6b00c9813`) | GPL-2.0-or-later | git submodule `third_party/proot` |
| `libtalloc.so` | Samba [`talloc`](https://www.samba.org/ftp/talloc/) | `2.5.0` (`sha256: 912afa237510ae542a7733998eb18a12bcda35ab6729c8e2ddb43e8d0ebab007`) | LGPL-3.0-or-later | vendored `third_party/talloc/{talloc.c,talloc.h,LICENSE}` + minimal `replace.h` |
| `libandroid-shmem.so` | [`termux/libandroid-shmem`](https://github.com/termux/libandroid-shmem) | `v0.7` (`7f0bd7e25dbdd146265aff7c6a890029e374622d`) | BSD-3-Clause | git submodule `third_party/libandroid-shmem` |

`libtalloc.so` is linked directly with `-Wl,-soname,libtalloc.so` — no `patchelf` binary patching is performed.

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
