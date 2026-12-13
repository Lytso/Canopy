# Security Policy

## Supported Versions

Canopy targets modern Android security baselines and actively supports:

| Version | Android Versions | Status |
|---|---|---|
| `2.0-canopy` (`com.lytso.canopy`) | Android 11 – Android 15 (API 30–35) | ✅ Actively Supported |
| `< 2.0` (Legacy Shelter) | Android 7 – 10 | ❌ Unsupported |

## Security Architecture & Trust Boundaries

Canopy follows a **least-privilege, capability-gated** model:

1. **DPM Native Tier (`STANDARD`)**: Uses only standard Android `DevicePolicyManager` Profile Owner APIs. Never requests shell or root privileges.
2. **Shell Tier (`Shizuku` / `Sui` / `ADB`, `uid 2000`)**: Executes shell operations through a bound `UserService` (`ShelterShellService`) or local ADB. Canopy always probes `Process.myUid()` inside the helper process and never assumes Root on Sui providers (such as FolkPatch) unless `uid == 0` is explicitly verified.
3. **Root Tier (`su`, `uid 0`)**: Strictly opt-in with an instant `0ms` lockout switch. Root-only capabilities (per-UID `iptables` firewall, Work Profile airplane mode, live kernel sockets, data cloning) remain completely hidden unless Root is actively verified and enabled.
4. **Cross-Profile Intent Authentication**: Internal cross-profile intents are HMAC-signed with an auto-generated per-device key that is never included in JSON config exports.
5. **Automation API**: External broadcast automation requires a rotating per-device secret token; unauthorized intents are rejected and logged.
6. **Direct Boot Storage**: Configuration preferences and crash reports use Android Device-Encrypted (`DE`) storage (`createDeviceProtectedStorageContext()`) so Canopy operates safely even while the Work Profile's Credential-Encrypted (`CE`) key is evicted behind a separate Work Challenge password.

## Reporting a Vulnerability

If you discover a security vulnerability in Canopy, please report it responsibly via **GitHub Security Advisories** at:
<https://github.com/Lytso/Canopy/security/advisories/new>

Please include:
- Android version & ROM/device details
- Active privilege tier (`DPM`, `ADB`, `Shizuku/Sui`, or `Root`)
- Clear reproduction steps or diagnostic report from Canopy's built-in crash reporter
