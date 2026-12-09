## Summary

<!-- Describe what this PR changes and why. -->

## Verification Checklist

- [ ] No `INTERNET` permission added to any manifest.
- [ ] No broad storage or media-library permissions (`READ_MEDIA_*`, `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`) added.
- [ ] No cloud, analytics, telemetry, or unnecessary third-party dependencies added.
- [ ] `./gradlew clean :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lintDebug --no-daemon` passes locally.
- [ ] Added or updated unit/Robolectric tests covering the change.
- [ ] If Room schema changed, added an explicit `Migration`, exported schema JSON, and added a migration test.
