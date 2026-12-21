# Gemini Unlock Bypass

[![Latest Release](https://img.shields.io/github/v/release/leverageinventions/GeminiUnlockBypass?style=flat-square)](https://github.com/leverageinventions/GeminiUnlockBypass/releases)
[![Build APK](https://img.shields.io/github/actions/workflow/status/leverageinventions/GeminiUnlockBypass/build.yml?style=flat-square&label=build)](https://github.com/leverageinventions/GeminiUnlockBypass/actions)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg?style=flat-square)](https://github.com/leverageinventions/GeminiUnlockBypass/blob/main/LICENSE)
[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white)](https://github.com/leverageinventions/GeminiUnlockBypass/releases)

A lightweight Xposed / LSPosed / Vector module scoped exclusively to the Google App (`com.google.android.googlequicksearchbox`) that enables Gemini voice commands, custom instructions, and personal results while keeping the device genuinely locked.

## The Problem

Even with lock-screen Gemini settings enabled, the Google App restricts many voice commands, personal results, and automation triggers until you unlock the device. Using long lock timeouts or Extend Unlock workarounds leaves the entire phone unlocked, which is undesirable for security.

## How It Works

Instead of hooking obfuscated internal Google App classes that break on weekly updates, **Gemini Unlock Bypass** hooks only stable, public Android Framework APIs inside Google App processes (`:search` / main), while intentionally leaving `:interactor` untouched. Whenever the device is genuinely unlocked, all hooks remain completely passive so the Google App behaves 100% natively. When the keyguard is actually active:

1. **Native Lock-Screen Launch**: Leaves `:interactor` untouched and lets `FloatyActivity` read the real lock state on the main thread from `Instrumentation.callActivityOnCreate()` until `Activity.onWindowFocusChanged(true)`, preserving Google's stock clean-wallpaper keyguard occlusion across both cold starts and warm launches.
2. **Keyguard State Spoofing**: After `FloatyActivity.onCreate()` completes, hooks `KeyguardManager.isKeyguardLocked()`, `isDeviceLocked()`, and `inKeyguardRestrictedInputMode()` in `:search` to return `false`.
3. **Unlock Prompt Bypass & Visibility Guards**: Intercepts `KeyguardManager.requestDismissKeyguard()` to invoke `KeyguardDismissCallback.onDismissSucceeded()` asynchronously without triggering the system bouncer, and prevents `FloatyActivity` from clearing `showWhenLocked`, `turnScreenOn`, or `FLAG_SHOW_WALLPAPER` while keeping full-screen Gemini (`MainActivity`) behind the lock screen.

## Features

- **Zero Interference While Unlocked**: Checks the real Android keyguard state internally and leaves normal unlocked Google App behavior completely untouched.
- **Update-Resilient**: Relies strictly on public Android Framework APIs with zero obfuscated Google App signatures.
- **Minimal Scope**: Scoped exclusively to `com.google.android.googlequicksearchbox` — zero hooks in `system_server` or banking/third-party apps.
- **Lightweight & Zero Permissions**: Headless module with no background services, no UI bloat, and no Android runtime permissions.

## Scope & Limitations

- **Works while locked**: Gemini voice/text responses, personal results, background actions, and Tasker / AutoInput automations triggered from Gemini's floating overlay.
- **Still protected by Android**: Launching external app UIs that do not declare `showWhenLocked="true"` (such as Google Maps, WhatsApp, or Chrome) remains governed by `system_server` and will still require unlocking.

## Requirements

- Android 12+ (API 31+, tested on Android 15 / One UI 8.0)
- Active Xposed framework (Vector, LSPosed, or compatible)

## Installation

1. Download the latest `GeminiUnlockBypass-vX.Y.Z.apk` from **Releases** (or **Actions -> Artifacts**).
2. Install the APK.
3. Open Vector / LSPosed -> **Modules** -> **Gemini Unlock Bypass**, unhide **System apps** if needed, enable the module, and ensure only **Google** (`com.google.android.googlequicksearchbox`) is checked in the scope.
4. Force-stop the **Google** app (no reboot required).

## Building from Source

This repository includes `.github/workflows/build.yml` configured for manual runs (`workflow_dispatch`) using JDK 17 and Gradle 8.11.1 (`gradle assembleRelease --no-daemon`). Leaving the `version_name` input blank automatically bumps the patch version and `versionCode` in `app/build.gradle.kts` and commits the update; entering a custom version (e.g. `1.1.0`) overrides it and subsequent blank runs continue incrementing from that version.

To sign release builds consistently across updates, configure these repository secrets under **Settings -> Secrets and variables -> Actions**:

- `KEYSTORE_BASE64`
- `KEYSTORE_PASSWORD`
- `KEY_ALIAS`
- `KEY_PASSWORD`

If `KEYSTORE_BASE64` is not set, Gradle automatically falls back to the standard `debug` signing config.

## Security Notice

Because the Google App treats the device as unlocked while this module is active, anyone who triggers Voice Match on a locked phone may be able to access Gemini personal results or trigger voice-activated automations without unlocking the device.

## License

Released under the GNU General Public License v3.0 (GPL-3.0).
