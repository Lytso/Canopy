# Contributing to Canopy

Contributions to **Canopy** are welcome! To keep the codebase clean, fast, and dependable across Android 11–15, please follow these standards:

## Engineering Standards

1. **100% Kotlin**: All application code must be written in Kotlin (no new `.java` files).
2. **Strict Capability Gating**: Never display Shell-only or Root-only controls in modes that cannot execute them, and never silently swallow permission errors or fake success states.
3. **Android 11–15 Compliance**:
   - Use Device-Encrypted (`DE`) storage for any state accessed during `Application.onCreate()` or Direct Boot.
   - Use `ContextCompat.registerReceiver(..., RECEIVER_NOT_EXPORTED)` for dynamic receivers.
   - Declare explicit `foregroundServiceType` for all foreground services.
4. **Localization Parity**: Any new user-facing string added to `values/strings_lytso.xml` must also be translated in `values-pt-rBR/strings_lytso.xml` and `values-es/strings_lytso.xml` with matching format specifiers.
5. **Vector Assets Only**: Keep all app icons and UI graphics as pure SVG / Android VectorDrawable XML.

## License

By submitting a pull request to Canopy, you agree that your contributions will be licensed under the **GNU General Public License v3.0 (GPL-3.0)** as specified in [`LICENSE`](LICENSE).
