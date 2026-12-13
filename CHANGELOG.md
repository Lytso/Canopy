# Changelog

## 2.0.0 — Canopy (Lytso) — 2026-12

Independent open-source evolution derived from Shelter (GPL-3.0), completely rebuilt for modern Android 11–15:

### Branding & Architecture
- **Rebranded to Canopy (`com.lytso.canopy`)** with 100% original pure-SVG / VectorDrawable adaptive & Material You monochrome launcher icons.
- **100% Kotlin rewrite**: migrated all Java classes to Kotlin and removed external setup-wizard submodules.
- **Modern Android Baseline (`minSdk 30` / Android 11 → `targetSdk 35` / Android 15)**:
  - Direct-Boot-safe Device-Encrypted (`DE`) storage (`LocalStorageManager` & `CrashHandler`) fixing crashes during separate Work Profile password unlock.
  - Full Android 14/15 compliance (`RECEIVER_NOT_EXPORTED`, typed Foreground Services with `systemExempted|specialUse`, explicit `PendingIntent` flags, Edge-to-Edge layouts).

### Privilege Engine & Isolation Controls
- **Unified Capability-Gated Privilege Engine**: native **DPM**, **ADB**, **Shizuku / Sui (incl. FolkPatch)** with verified real effective UID (`Process.myUid()`) probing, and **Root (`su`)** with `0ms` instant lockout.
- **Native Work Profile Pause / Resume**: declares `MODIFY_QUIET_MODE` and calls real `UserManager.requestQuietModeEnabled` (matching Android's native Work Profile switch), with seamless native *"Turn on work profile?"* prompt handling.
- **Separate Work Lock (`Work Challenge`)**: complete `device_admin.xml` policies (`limit-password`, `force-lock`, `disable-camera`, `disable-keyguard-features`, etc.) unlocking real separate PIN/biometrics detection, configurable auto-relock timeout, and instant Work-only locking (`FLAG_EVICT_CREDENTIAL_ENCRYPTION_KEY`).
- **Mass Freeze / Unfreeze ALL Work Apps**: freeze every visible Work app (including Play Store, Chrome, and Files) or only the Auto-Freeze list, with 1-tap restore.
- **Bulletproof File Shuttle**: live AppOps checking, automatic 1-tap dual-profile permission grant via Shell/Root, instant `DocumentsContract` root refresh, and binder retry.
- **Hardware Kill-Switches & Shield**: Camera, Screenshots/Recents, Audio Mute, Location, Clipboard Firewall + 1x Bridge, Always-On VPN Lockdown + Allowlist, Private CA Certs, Work HTTP Proxy.
- **Multi-Profile Sandbox Manager**: auto-detects ROM Clone Profiles (e.g. Motorola App Clone / Android Clone), Secondary Isolated Users, and Guest sandboxes alongside Work Profile.
- **Kernel Firewall (Root-only)**: per-UID `iptables`/`ip6tables` rules and Work Profile Airplane Mode, strictly hidden when running in DPM or Shizuku Shell mode.
- **Fast Work App List & Live Counters**: 33× smaller Binder payload (`ApplicationInfoWrapper`), parallel label/flag enrichment, preloading, watchdog timeout recovery, `FLAG_SUSPENDED` detection across both profiles, live filter chip counters, and dual-profile telemetry.
- **Built-in Diagnostic Crash Reporter**: isolated `:crash` process with 1-tap full log copy.
- **Complete EN / PT-BR / ES Localization**: 100% key parity across English, Brazilian Portuguese, and Spanish + adaptive `Auto | EN | PT | ES` in-app language switcher.

---

## Upstream Shelter History (Pre-Canopy)

### 1.9.1 (445)
- Hotfix crashes below Android 11.

### 1.9
- Updated targetSDK to 34 (Android 14) with compatibility fixes.
- More reliable delayed freezing using AlarmManager (thanks parmaster84).
- Support for cross-profile interactions allowlisting (e.g. for Gboard).
- Removed "Fake Camera" feature as it has not been supported since R.
- File Shuttle improvements and NFC payment service stub workaround.

### 1.8
- Updated targetSDK to 33 (Android 13) with compatibility fixes and Material You styling.

### 1.7
- Revamped initial setup process and upgraded targetSDK to 31 (Android 12).

### 1.6
- Added support for Android 11, Documents UI shortcut, and cross-profile contact search controls.
