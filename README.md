<p align="center">
  <img src="assets/canopy-logo.svg" alt="Canopy Logo" width="136" height="136" />
</p>

<h1 align="center">Canopy</h1>

<p align="center">
  <strong>Modern Android Work Profile &amp; Sandbox Containment Suite</strong><br/>
  100% Kotlin · Material 3 True AMOLED · Capability-Gated Privilege Engine (DPM · Shizuku/Sui · ADB · Root)
</p>

<p align="center">
  <a href="https://github.com/Lytso/Canopy/actions/workflows/build.yml">
    <img src="https://github.com/Lytso/Canopy/actions/workflows/build.yml/badge.svg" alt="Build Status" />
  </a>
  <img src="https://img.shields.io/badge/Android-11%20%E2%80%93%2015%20(API%2030%E2%80%9335)-2DD4BF?style=flat-square" alt="Android 11 to 15" />
  <img src="https://img.shields.io/badge/Kotlin-100%25-7F52FF?style=flat-square" alt="100% Kotlin" />
  <img src="https://img.shields.io/badge/License-GPL--3.0-blue?style=flat-square" alt="GPL-3.0 License" />
  <img src="https://img.shields.io/badge/Languages-EN%20%7C%20PT--BR%20%7C%20ES-0EA5E9?style=flat-square" alt="Languages" />
</p>

---

## Overview

**Canopy** (`com.lytso.canopy`) is a free and open-source (FOSS) Android application built by **Lytso** that turns Android's native **Work Profile** into a high-precision, zero-clutter isolation sandbox — with optional, strictly capability-gated escalation via **Shizuku / Sui (including FolkPatch)**, **ADB**, or **Root (`su`)**.

Designed specifically for modern **Android 11 through Android 15 (API 30–35)**, Canopy enforces a strict architectural rule: **the UI only shows tools your device actually has permission to run**. No dead buttons, no silent failures, and no unwanted root prompts.

> **Upstream Origin & Independence**: Canopy is an independent open-source derivative originally forked from [Shelter](https://gitea.angry.im/PeterCxy/Shelter) by PeterCxy, completely rewritten in Kotlin with a modern Material 3 AMOLED architecture, unified privilege layer, Direct-Boot-safe storage, and original vector branding. See [NOTICE.md](NOTICE.md) and [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) for full copyright, modification notices, and third-party license disclosures.

---

## Three-Tier Capability Architecture

Canopy dynamically detects your active privilege tier and reveals only the controls supported by that tier:

| Capability | DPM Native (Zero Root) | Shizuku / Sui / ADB (`uid 2000`) | Root (`uid 0` / `su`) |
|---|:---:|:---:|:---:|
| Work Profile App Freeze / Unfreeze & Soft Pause | ✅ | ✅ | ✅ |
| Mass Freeze / Unfreeze ALL Work Apps (incl. Play Store) | ✅ | ✅ | ✅ |
| Separate Work Profile Lock (`Work Challenge`) + Auto-Relock | ✅ | ✅ | ✅ |
| Auto-Freeze Engine (Screen-Off Delay + Inactivity + Burners) | ✅ | ✅ | ✅ |
| Hardware Kill-Switches (Camera, Screenshot, Audio, GPS, Clipboard) | ✅ | ✅ | ✅ |
| Always-On VPN Lockdown + Allowlist + Private CA Certs | ✅ | ✅ | ✅ |
| Runtime Permissions Matrix, Managed Configs & User Restrictions | ✅ | ✅ | ✅ |
| Cross-Profile File Shuttle (`DocumentsProvider`) | ✅ | ✅ *(1-tap auto-grant)* | ✅ *(1-tap auto-grant)* |
| True Work Profile Pause / Resume (`MODIFY_QUIET_MODE`) | ⚙️ *(System switch)* | ✅ *(1-tap native)* | ✅ *(1-tap native)* |
| Main Profile Freeze / Pause & Force-Stop | — | ✅ | ✅ |
| Silent Install / Clone / Uninstall (incl. Split APKs) | — | ✅ | ✅ |
| AppOps Editor, Standby Buckets & Component Manager | — | ✅ | ✅ |
| Work HTTP Proxy & Multi-Profile Sandbox Manager | — | ✅ | ✅ |
| Per-UID Kernel Firewall (`iptables` / `ip6tables`) | — | — *(Hidden)* | ✅ |
| Work Profile Airplane Mode (Kernel UID Range Cut) | — | — *(Hidden)* | ✅ |
| Clone App + Private Data & Live Kernel Sockets | — | — *(Hidden)* | ✅ |

> **Honest OS Limitations**
> - **Work Profile Pause (`Quiet Mode`)**: Android reserves `UserManager.requestQuietModeEnabled` for the default launcher or apps holding `android.permission.MODIFY_QUIET_MODE`. On ROMs with the `development` flag (Android 11+), Canopy auto-grants `MODIFY_QUIET_MODE` via Shizuku/ADB/Root for true 1-tap pausing; in pure DPM mode, Canopy opens Android's native Work Profile switch directly.
> - **Multiple Work Profiles**: Stock AOSP limits `android.os.usertype.profile.MANAGED` to `1` per primary user (`maxAllowedPerParent=1`). Canopy's Multi-Profile Sandbox Manager automatically detects and lets you create side-by-side **Clone Profiles** (where supported by the ROM), **Secondary Isolated Users**, or **Guest Users** without deleting your active Work Profile.
> - **FolkPatch / Sui UID Verification**: On Sui-based providers, `Shizuku.getUid()` can report the daemon's UID (`0`) even when an app is only granted `SHELL (uid 2000)`. Canopy always verifies the real effective UID (`Process.myUid()`) inside its bound `UserService` and never misidentifies Shell as Root.

---

## Key Highlights

- **100% Kotlin & Modern Android 11–15 Compliance**: Built with `minSdk 30` and `targetSdk 35`, Direct-Boot-safe Device-Encrypted (`DE`) storage (never crashes when unlocking a separate Work Profile PIN/biometrics), Android 14/15 typed Foreground Services, `RECEIVER_NOT_EXPORTED` compliance, and Edge-to-Edge layouts.
- **Material 3 True AMOLED Interface**: Organized into 4 clean tabs (**Main**, **Work**, **Control**, **Logs**), live filter chips with counts, 2-column App Inspector bottom sheet, and 3-tab card Settings (**Automation**, **Isolation**, **Lockdown**).
- **Separate Work Lock (`Work Challenge`)**: Full native `DevicePolicyManager` policies (`limit-password`, `force-lock`, `disable-camera`, `disable-keyguard-features`, etc.) allowing an independent Work PIN/biometrics, configurable auto-relock timeout, and instant Work-only locking (`FLAG_EVICT_CREDENTIAL_ENCRYPTION_KEY`).
- **Bulletproof Cross-Profile File Shuttle**: Live AppOps verification, instant `DocumentsContract` root refresh, automatic 1-tap permission grant across both profiles when Shell/Root is available, and automatic binder retry.
- **Built-in Diagnostic Crash Reporter**: Isolated `:crash` process catches uncaught crashes and operational errors cleanly with full device/access metadata and 1-tap log copy.
- **Full Localization & Adaptive Language Switcher**: 100% translated with verified key parity in **English (`en`)**, **Portuguese — Brazil (`pt-BR`)**, and **Spanish (`es`)**, plus an in-app `Auto | EN | PT | ES` switcher.
- **Authenticated Automation API**: Token-protected broadcast receiver for Termux, Tasker, or ADB scripting + JSON settings backup/restore + Audit Log.

---

## Installation & Setup

1. Download the latest `app-release.apk` from [GitHub Actions](https://github.com/Lytso/Canopy/actions) or [Releases](https://github.com/Lytso/Canopy/releases).
2. Install **Canopy** (`com.lytso.canopy`) on your device running **Android 11 (API 30) or higher**.
3. Complete the built-in setup wizard to provision a fresh Work Profile managed by Canopy.
4. *(Optional)* Open **Control → Access** to connect **Shizuku / FolkPatch (Sui)**, **ADB**, or **Root (`su`)**.

### Uninstalling

Because Canopy acts as your Work Profile Owner:
1. Delete the Work Profile first in **Android Settings → Passwords & accounts → Work** (or **Remove work profile**).
2. Uninstall **Canopy** normally.

---

## Building from Source

Requires **JDK 17** and **Android SDK 35** (`buildToolsVersion 35.0.0`):

```bash
git clone https://github.com/Lytso/Canopy.git
cd Canopy
./gradlew assembleDebug assembleRelease
```

Compiled APKs are written to:
- `app/build/outputs/apk/debug/app-debug.apk`
- `app/build/outputs/apk/release/app-release.apk`

CI builds run automatically on every push via [`.github/workflows/build.yml`](.github/workflows/build.yml).

---

## Legal, License & Credits

- **License**: **GNU General Public License v3.0 (GPL-3.0)** — see [`LICENSE`](LICENSE).
- **Copyright & Modification Notice**: See [`NOTICE.md`](NOTICE.md).
- **Third-Party Libraries & Licenses**: See [`THIRD_PARTY_LICENSES.md`](THIRD_PARTY_LICENSES.md).
- **Security Policy**: See [`SECURITY.md`](SECURITY.md).
- **Contributing**: See [`CONTRIBUTING.md`](CONTRIBUTING.md).

Canopy is built on the foundational work of **Shelter** by **PeterCxy** and its contributors (licensed under GPL-3.0), and uses open-source libraries including **Shizuku API** by **RikkaApps** (Apache-2.0), **AndroidX Jetpack** (Apache-2.0), **Material Components** (Apache-2.0), and **Kotlin / Coroutines** (Apache-2.0).

---

<p align="center">
  Maintained by <strong>Lytso</strong> · Free &amp; Open Source Software (GPL-3.0)
</p>
