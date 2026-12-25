# Advanced Virtual Space (Run)

A powerful Android multi-instance virtualization platform that runs multiple independent instances of Android applications on one device.

## Features

- **Application Library** — import APKs, browse and search installed applications, view package information and instance counts.
- **Instance Manager** — create, launch, stop, and delete virtual instances per application, with per-instance storage reporting and a per-app compatibility report.
- **Dashboard** — total apps, total/running instances, storage usage, RAM monitoring, and quick actions.
- **Virtualization Settings** — backend status, compatibility status, root-mode toggle, device capabilities.
- **Backup Center** — create, inspect, restore, and delete backups with integrity status.
- **Performance Center** — CPU/RAM/storage/battery monitoring and resource bars.
- **Diagnostics** — diagnostic overview, results, storage integrity, and crash/recovery logs.
- **Crash Recovery** — startup and boot-triggered recovery passes with in-app monitoring, crash logging, and repair without discarding valid data.
- **Data Isolation** — every instance gets a permanent UUID and independent persistent storage managed through Room-backed metadata.

## Technology

- Kotlin, Jetpack Compose, Material 3
- Room + SQLite for transactional metadata
- Hilt for dependency injection
- WorkManager-ready service architecture
- Min SDK 30 (Android 11), target SDK 34
- ABIs: arm64-v8a (primary), armeabi-v7a

## CI/CD

All builds run exclusively through GitHub Actions (`.github/workflows/android-ci.yml`):

- Unit tests + lint on every push/PR
- Debug and release APK builds (per-ABI splits)
- Instrumented tests on an emulator
- GitHub Releases with ABI-specific APKs named `Run_<version>_<abi>.apk` on version tags

### Signing

Release signing is configured exclusively through GitHub Secrets (never committed):

- `RELEASE_KEYSTORE_BASE64` — base64-encoded keystore
- `RELEASE_STORE_PASSWORD`
- `RELEASE_KEY_ALIAS`
- `RELEASE_KEY_PASSWORD`

When these secrets are absent, release builds are produced unsigned.

## Known Limitations

- Virtualization backend integration is in progress; the engine interface, instance lifecycle, and storage isolation layers are implemented, but full in-container execution depends on the selected backend's device compatibility.
- Root mode is optional and falls back gracefully when root is unavailable.
- Universal application compatibility is not promised; the compatibility report reflects actual detected capabilities.
- DRM, Play Integrity, and application authentication are never bypassed.

## Building Locally (for development reference only)

Per project policy, production builds run only in CI. For local development inspection:

```bash
./gradlew assembleDebug
```
