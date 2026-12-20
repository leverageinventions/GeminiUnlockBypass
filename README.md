# Gemini Unlock Bypass

A lightweight Xposed / LSPosed / Vector module scoped exclusively to the Google App (`com.google.android.googlequicksearchbox`) that enables Gemini voice commands, custom instructions, and personal results while keeping the device genuinely locked.

## The Problem

Even with lock-screen Gemini settings enabled, the Google App restricts many voice commands, personal results, and automation triggers until you unlock the device. Using long lock timeouts or Extend Unlock workarounds leaves the entire phone unlocked, which is undesirable for security.

## How It Works

Instead of hooking obfuscated internal Google App classes that break on weekly updates, **Gemini Unlock Bypass** hooks only stable, public Android Framework APIs inside Google App processes (`main`, `:interactor`, `:search`):

1. **Keyguard State Spoofing**: Hooks `KeyguardManager.isKeyguardLocked()`, `isDeviceLocked()`, and `inKeyguardRestrictedInputMode()` to return `false`.
2. **Unlock Prompt Bypass**: Intercepts `KeyguardManager.requestDismissKeyguard()` and dispatches `KeyguardDismissCallback.onDismissSucceeded()` asynchronously on the main thread without invoking the system PIN or biometric bouncer.
3. **Overlay Visibility Safeguard**: Hooks `Activity.onCreate()`, `Activity.setShowWhenLocked()`, `Activity.setTurnScreenOn()`, and `Window.setFlags()` strictly for Gemini's `FloatyActivity` so the floating assistant overlay stays above the lock screen even when the app thinks the device is unlocked, while leaving full-screen Gemini (`MainActivity`) behind the lock screen.

## Features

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

This repository includes `.github/workflows/build.yml` configured for manual runs (`workflow_dispatch`) using JDK 17 and Gradle 8.11.1 (`gradle assembleRelease --no-daemon`).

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
