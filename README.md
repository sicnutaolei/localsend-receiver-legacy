# LocalSend Receiver for Legacy Android (API 19)

English | [简体中文](README.zh-CN.md)

Minimal LocalSend v2 receiver for devices that cannot run the official LocalSend app (Android 5.0+ required) or LocalSend-Kotlin (API 21+ required). Receive-only.

## Tested environment

- Device: Kindle Oasis 1 (IMX6SL), Android 4.4.2 (API 19), armeabi-v7a, ~383 MB RAM
- Sender: LocalSend 1.17.0 (PC)
- TLS: Conscrypt 2.5.2 provides TLS 1.2; NanoHTTPD 2.3.1 serves HTTPS

## Protocol coverage

| Endpoint | Method | Status |
|---|---|---|
| `/api/localsend/v2/register` | POST | Supported |
| `/api/localsend/v2/info` | GET | Supported |
| `/api/localsend/v2/prepare-upload` | POST | Supported |
| `/api/localsend/v2/upload` | POST | Supported |
| `/api/localsend/v2/cancel` | POST | Supported |

## Build

This project uses a manual build script, not Gradle.

Requirements:

- JDK 17 (`JAVA_HOME`, tested with 17.0.2)
- Android SDK Platform 19 (`platforms/android-19/android.jar`)
- Android SDK Build-Tools 36.0.0 (`aapt2`, `d8`, `apksigner`)
- Python 3 (used by `package_apk.py` to assemble the APK)
- bash (Git Bash on Windows)

Build:

```bash
bash build.sh
```

Output: `dist/localsend-receiver-legacy.apk`.

The script runs the following steps:

1. Extracts `classes.jar` from `libs/conscrypt-android-2.5.2.aar`.
2. Runs `aapt2 compile --dir res` to compile resources.
3. Runs `aapt2 link` to link resources and `AndroidManifest.xml`, generating `R.java`.
4. Runs `javac -source 8 -target 8` against `platforms/android-19/android.jar`.
5. Runs `d8 --min-api 19` to produce `classes.dex`.
6. Runs `package_apk.py` to assemble `build/unsigned.apk` with `assets/` and `lib/armeabi-v7a/libconscrypt_jni.so`.
7. Signs with `probe.jks` using `apksigner` (v1 signing only).

## Install

```bash
adb install -r dist/localsend-receiver-legacy.apk
```

## Usage

1. Launch the app. The service starts automatically.
2. Discover the device from LocalSend on a PC (see Known limitations about multicast).
3. Send files. They are saved to `/storage/emulated/0/Download/LocalSend/`.
4. Optional: enable **Confirm before receive** in the app to confirm before accepting files.

## Configuration

- Confirm before receive switch: stored in SharedPreferences (key: `confirm_before_receive`, default off).
- Destination path is fixed and not configurable.

## Known limitations

- Multicast discovery is unreliable across interfaces/subnets: the PC may not receive the device's announcement. Trigger discovery by sending a unicast UDP announce from the PC to the device on port 53317, or enter the device IP manually. This version does not provide an automatic discovery fallback.
- Receiving is unconditional by default: any LocalSend client on the LAN can write files to the device. Use it on a trusted network, or enable Confirm before receive.
- No PIN validation.
- Receive-only, no sending.
- The service runs inside an Activity; it may be reclaimed by the system after going to the background. No foreground Service is used.
- Destination directory is fixed to `/storage/emulated/0/Download/LocalSend/`.

## Technical notes

- Android 4.4 does not enable TLS 1.2 by default; use Conscrypt 2.5.2 (newer versions no longer support API 19/20).
- Conscrypt 2.5.2 AAR declares minSdk 9 and includes the `armeabi-v7a` native library.
- NanoHTTPD custom `IStatus.getDescription()` must include the numeric status code (for example `422 Checksum mismatch`), otherwise the status line is malformed.
- The SHA-256 fingerprint of the self-signed certificate is used as the LocalSend `fingerprint` field.
- `aapt2` generates `R.java` under the package declared in `AndroidManifest.xml`; the generated source directory must be on the `javac` source path.
- The UI uses only platform widgets (`Switch`, `AlertDialog`, `ListView`), with no AndroidX or Material dependencies.
- On this Kindle firmware, `adb shell` exposes storage at `/sdcard` (a link to `/storage/emulated/legacy`), while the app reports `/storage/emulated/0/Download/LocalSend/`. Use `/sdcard/...` for `adb pull`.

## Acknowledgements

This project implements the LocalSend protocol v2.2 independently. It is not affiliated with or derived from the LocalSend project codebase. LocalSend itself is licensed under Apache-2.0.

## License

MIT
