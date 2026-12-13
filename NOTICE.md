# Copyright & Modification Notice (GNU GPL v3.0)

**Canopy** (`com.lytso.canopy`) is Free and Open-Source Software licensed under the **GNU General Public License v3.0** (`LICENSE`).

## Copyright Notices

- **Original Upstream Work (Shelter)**:
  Copyright (C) 2018–2024 PeterCxy and Shelter contributors
  Original Repository: <https://gitea.angry.im/PeterCxy/Shelter>
  License: GNU General Public License v3.0 (GPL-3.0)

- **Derivative Work & Rewrite (Canopy)**:
  Copyright (C) 2026 Lytso
  Repository: <https://github.com/Lytso/Canopy>
  License: GNU General Public License v3.0 (GPL-3.0)

## Statement of Modifications (GPL-3.0 Section 5a)

In accordance with Section 5(a) of the GNU General Public License v3.0, this work carries prominent notice that **Lytso** modified and substantially expanded the original Shelter codebase beginning in **December 2026**, including but not limited to:

1. Full migration of the codebase to **100% Kotlin** (`minSdk 30`, `targetSdk 35`) and removal of legacy Java sources and external setup-wizard submodules.
2. Independent application identity (`com.lytso.canopy`), authorities, intents, and **100% original Canopy vector artwork** (`assets/canopy-logo.svg` and `ic_canopy_*.xml`), removing all legacy Shelter icon artwork and F-Droid signing metadata.
3. Unified, strictly capability-gated privilege engine supporting native **DPM**, **ADB**, **Shizuku / Sui (including FolkPatch)** with verified real effective UID probing, and **Root (`su`)**.
4. Material 3 True AMOLED UI overhaul (4-tab navigation, live filter chip counters, 2-column App Inspector, 3-tab card Settings, adaptive in-app `Auto | EN | PT | ES` language switcher).
5. Native **Work Challenge** separate lock + auto-relock timeout with complete `device_admin.xml` policy declarations, Direct-Boot-safe Device-Encrypted (`DE`) storage, native **Work Profile Pause/Resume** (`MODIFY_QUIET_MODE`), Mass Freeze/Unfreeze ALL Work apps, Multi-Profile Sandbox Manager, AppOps/Components/Proxy controls, per-UID Kernel Firewall (`iptables`), Split APK support, Authenticated Automation API, Audit Log, and isolated `:crash` Diagnostic Reporter.
6. Android 14 & Android 15 (API 34–35) compliance hardening (`RECEIVER_NOT_EXPORTED`, typed Foreground Services, explicit `PendingIntent` flags, Edge-to-Edge layouts).

## Independence & Trademark Notice

**Canopy** is an independent community-maintained open-source project by **Lytso**. It is **not** affiliated with, endorsed by, or officially supported by PeterCxy, upstream Shelter, RikkaApps, Google, or Android. Please direct all bug reports, feature requests, and support questions for Canopy exclusively to <https://github.com/Lytso/Canopy/issues>.
