# Security Policy

## Threat Model & Scope

**Protected Photos** is an offline, single-user Android utility. Its primary security and safety goal is **preventing silent backup data loss** and avoiding external network exposure:

- The app declares **no `INTERNET` permission** and performs no network requests.
- Private vault copies live in Android app-private storage (`files/protected_vault/`) without an additional encryption layer beyond OS sandboxing.
- Rooted device access, physical device loss, app uninstallation, and clearing app data are outside the protection boundary and are not claimed as defended scenarios.

## Reporting a Vulnerability or Data-Loss Bug

If you discover a data-loss vector, path-traversal bug, unintended file deletion, or permission bypass:

1. **Do not** open a public issue with exploit details if it affects user data safety.
2. Report it privately using GitHub's **Security Advisories** (*Security -> Advisories -> Report a vulnerability*) on this repository.
3. Include the Android API level, device/emulator details, steps to reproduce, and affected file/component if known.
