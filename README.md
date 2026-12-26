# Protected Photos

A personal, **100% offline** Android utility that keeps private backup copies of selected photos inside app-private storage and restores them to your device gallery when originals are lost or inaccessible.

---

## Key Features

1. **System Document Picker Selection (`OpenMultipleDocuments`)**
   - Requires **no** `INTERNET` permission and **no** broad library permissions (`READ_MEDIA_IMAGES`, `READ_EXTERNAL_STORAGE`).
   - Selecting one or more photos reads display names only; nothing is copied until you tap **Protect**.
2. **Atomic Protect Pipeline (`ProtectPhotoWorker`)**
   - Streams each source once into a staging `.part` file while computing SHA-256 and detecting image MIME type from magic bytes.
   - Calls `fsync` on the staging descriptor, re-verifies SHA-256, then atomically renames the backup to `copy-<uuid>.vault` alongside a `copy-<uuid>.meta.json` sidecar.
   - External provider I/O runs **outside the vault mutex** so slow providers do not block vault browsing or quick checks.
   - Protecting a photo again is a no-op only if an intact copy of the same bytes exists. If the original was edited in place, or its earlier copy is damaged, a new copy is added and the old one is kept.
   - Original photos are never modified or deleted.
3. **Database Corruption Protection & Self-Recovery**
   - `SafeOpenHelperFactory` overrides SQLite's default silent-delete corruption handler: corrupted database files are preserved as `.corrupt-*`, and the Room index is automatically rebuilt from `.vault` files and `.meta.json` sidecars. A copy that no longer matches its recorded SHA-256 is listed as damaged, never re-certified.
   - Temporary cleanup (`cleanupTempFilesOnly`) **only** removes orphaned `.part` / `.meta.part` files and never deletes `.vault` or `.meta.json` backups.
4. **Independent Vault & Original Status Checks**
   - Opening the app or rotating the screen runs an `O(1)` file attribute check without re-hashing the entire vault.
   - Tapping **Verify** runs on-demand full SHA-256 verification across all backups with live progress.
   - Original readability checks (`OriginalChecker`) enforce a bounded 5-second timeout; without library-wide permissions, missing or revoked originals are honestly reported as **Original inaccessible**.
5. **Verified Gallery Restore (`RestorePhotoWorker`)**
   - Deep-verifies the `.vault` backup's SHA-256 before writing anything externally.
   - Inserts a new `MediaStore` item under `Pictures/ProtectedPhotos` with `IS_PENDING = 1`, streams the bytes, **re-reads and verifies destination SHA-256 while still pending**, and only then sets `IS_PENDING = 0`.
   - Preserves both the vault backup and the original provenance URI.
6. **Export to a Folder You Choose (`ExportVaultWorker`)**
   - Copies every intact vault photo into a new `ProtectedPhotos-<date>` folder on an SD card, USB drive, or any location offered by the system folder picker. No storage permission is needed, and existing files are never overwritten.
   - Exported photos are ordinary image files. Each one is re-read and verified after writing, and `SHA256SUMS.txt` lets you check them on any computer with `sha256sum -c SHA256SUMS.txt`.
   - Large exports resume where they stopped if Android pauses the job. Damaged vault copies are skipped and reported.
7. **Explicit Vault Deletion**
   - Users can delete individual vault copies after a confirmation dialog without touching any original photo on the device.

---

## Storage Boundaries (Important)

- **100% offline:** no `INTERNET` permission, so the app cannot open network connections. No cloud sync, no user accounts, no analytics or telemetry. (WorkManager adds `ACCESS_NETWORK_STATE`, `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED`, and `FOREGROUND_SERVICE` to the merged manifest for job scheduling; none of them grants network or photo access.)
- **Sandbox storage:** vault copies reside in app-private storage (`files/protected_vault/`) without additional encryption beyond the Android app sandbox.
- **Not a device-loss backup:** uninstalling the app or clearing app data permanently deletes all private vault copies and metadata. Keep independent backups for irreplaceable photos, for example with **Export**.
- **Exported photos are no longer private:** any app with access to the chosen location can read them.

---

## Repository Layout

- **Root (`:app`)**: current Kotlin + Jetpack Compose implementation (`io.github.lead21pc.photoprotector`).
- [`legacy/`](legacy/README.md): read-only historical archive (`legacy/photo-guardian/` and `legacy/planning-docs/`), excluded from builds.

---

## Requirements & Building Locally

- **JDK:** Java 21 (`JAVA_HOME`)
- **Android SDK:** `compileSdk = 37` (`android-37.0`), `targetSdk = 36`, `minSdk = 29` (Android 10+)
- **Toolchain:** Gradle `9.6.1`, AGP `9.5.3` (built-in Kotlin `2.2.10`), KSP `2.3.15`, Room `2.8.5`, WorkManager `2.12.0`, Compose BOM `2026.09.00`, Robolectric `4.18.1`

Create an ignored `local.properties` pointing to your Android SDK (`sdk.dir=...`), then run from the repository root:

**Linux / macOS:**
```bash
./gradlew clean :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lintDebug --no-daemon
```

**Windows (PowerShell):**
```powershell
.\gradlew.bat clean :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lintDebug --no-daemon
```

---

## Contributing & Security

- Please read [CONTRIBUTING.md](CONTRIBUTING.md) before opening a pull request.
- Report potential data-loss or security issues privately per [SECURITY.md](SECURITY.md).

## License

Licensed under the [GNU General Public License v3.0](LICENSE).
