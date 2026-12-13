# Third-Party Licenses & Attributions

Canopy (`com.lytso.canopy`) is licensed under the **GNU General Public License v3.0 (GPL-3.0)**.
All runtime dependencies listed below are licensed under **GPL-3.0-compatible** open-source licenses (Apache License 2.0 / GPL-3.0).

---

## 1. Upstream Codebase

| Project | Author / Copyright | License | Source |
|---|---|---|---|
| **Shelter** | Copyright (C) 2018–2024 PeterCxy & contributors | GNU General Public License v3.0 (GPL-3.0) | <https://gitea.angry.im/PeterCxy/Shelter> |

---

## 2. Runtime Dependencies (Included in APK)

| Library / Artifact | Version | Copyright Holder | License | Compatibility |
|---|---|---|---|---|
| `dev.rikka.shizuku:api` & `dev.rikka.shizuku:provider` (**Shizuku API / Sui**) | `13.1.5` | RikkaApps (Haruue Icymoon, RikkaW & contributors) | Apache License 2.0 | GPL-3.0 compatible |
| `androidx.core:core-ktx` | `1.13.1` | The Android Open Source Project (Google LLC) | Apache License 2.0 | GPL-3.0 compatible |
| `androidx.activity:activity-ktx` | `1.9.3` | The Android Open Source Project (Google LLC) | Apache License 2.0 | GPL-3.0 compatible |
| `androidx.fragment:fragment-ktx` | `1.8.4` | The Android Open Source Project (Google LLC) | Apache License 2.0 | GPL-3.0 compatible |
| `androidx.appcompat:appcompat` | `1.7.0` | The Android Open Source Project (Google LLC) | Apache License 2.0 | GPL-3.0 compatible |
| `androidx.preference:preference-ktx` | `1.2.1` | The Android Open Source Project (Google LLC) | Apache License 2.0 | GPL-3.0 compatible |
| `androidx.constraintlayout:constraintlayout` | `2.1.4` | The Android Open Source Project (Google LLC) | Apache License 2.0 | GPL-3.0 compatible |
| `androidx.recyclerview:recyclerview` | `1.3.2` | The Android Open Source Project (Google LLC) | Apache License 2.0 | GPL-3.0 compatible |
| `androidx.swiperefreshlayout:swiperefreshlayout` | `1.1.0` | The Android Open Source Project (Google LLC) | Apache License 2.0 | GPL-3.0 compatible |
| `androidx.localbroadcastmanager:localbroadcastmanager` | `1.1.0` | The Android Open Source Project (Google LLC) | Apache License 2.0 | GPL-3.0 compatible |
| `com.google.android.material:material` | `1.12.0` | Google LLC | Apache License 2.0 | GPL-3.0 compatible |
| `org.jetbrains.kotlin` & `org.jetbrains.kotlinx:kotlinx-coroutines-android` | `2.0.21` / `1.9.0` | JetBrains s.r.o. | Apache License 2.0 | GPL-3.0 compatible |

---

## 3. Build & Test-Only Dependencies (Not Distributed in APK)

| Library / Tool | Version | License |
|---|---|---|
| `junit:junit` (unit tests only) | `4.13.2` | Eclipse Public License 1.0 (EPL-1.0) |
| Android Gradle Plugin (`com.android.tools.build:gradle`) | `8.6.0` | Apache License 2.0 |
| Gradle Build Tool | `8.7` | Apache License 2.0 |

---

## 4. Original Artwork & Branding

- **Canopy Vector Logo & Adaptive/Monochrome Icons** (`assets/canopy-logo.svg`, `ic_canopy_background.xml`, `ic_canopy_foreground.xml`, `ic_canopy_monochrome.xml`, `ic_launcher_canopy.xml`):
  Original pure-SVG / Android VectorDrawable artwork created by **Lytso** (Copyright (C) 2026 Lytso), released under **GPL-3.0** as part of Canopy.
- All legacy upstream Shelter icon PNG/SVG assets were removed from the repository.

---

## 5. License Texts

- **GNU General Public License v3.0**: Full verbatim text is included in [`LICENSE`](LICENSE).
- **Apache License 2.0**: <https://www.apache.org/licenses/LICENSE-2.0>
- **Note on GPL-3.0 & Apache-2.0 Compatibility**: Per the Free Software Foundation (<https://www.gnu.org/licenses/license-list.html#apache2>), Apache License 2.0 is explicitly compatible with GNU GPL version 3. When combined in Canopy, the combined work is distributed under the terms of GNU GPL v3.0.
