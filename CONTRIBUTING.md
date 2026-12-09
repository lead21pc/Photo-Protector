# Contributing to Protected Photos

Thank you for your interest in improving **Protected Photos**. This is a focused, single-user, offline Android utility; every contribution should preserve its simplicity and data-safety guarantees.

## Project Scope

**Welcome contributions:**
- Reliability, concurrency, and storage recovery fixes with regression tests.
- Restore and MediaStore edge-case fixes across Android versions (API 29+).
- UI clarity, accessibility, and localization improvements (`strings.xml`).
- CI, lint, and test coverage improvements.

**Out of scope (will not be merged):**
- `INTERNET` permission, cloud sync, accounts, login, telemetry, analytics, crash-reporting SDKs, ads, or AI/ML network services.
- Broad media-library permissions (`READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO`, `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`).
- Speculative abstractions, heavy DI frameworks, or multi-module rewrites without a concrete problem.

## Architecture & Invariants

1. Keep the single-module structure (`:app`: `ui` -> `data` / `storage` / `worker`).
2. Never overwrite or delete original user photos.
3. Never delete `.vault` or `.meta.json` files during background cleanup or recovery.
4. Keep external `ContentProvider` I/O outside `VaultCoordinator`'s mutex.
5. Room schema version changes must include an explicit data-preserving `Migration`, exported schema JSON, and a migration test. Never use `fallbackToDestructiveMigration`.

## Before Opening a Pull Request

Ensure all checks pass locally from the repository root:

```bash
./gradlew clean :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lintDebug --no-daemon
```

Every PR must pass the CI workflow, including the manifest permission gate that forbids `INTERNET` and broad storage permissions.
