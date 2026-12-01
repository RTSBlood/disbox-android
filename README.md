# Disbox Android (unofficial)

A native Android app (Kotlin, AndroidX WebKit) that runs the **live** Disbox web app,
`https://disboxapp.github.io/web/`, with the behavior of the
[DisboxDownloader](https://github.com/DisboxApp/extension) Chrome extension built in.

> **Unofficial project.** It is not affiliated with, endorsed by, or maintained by DisboxApp
> or Discord. "Disbox" refers to the original project at
> [DisboxApp/web](https://github.com/DisboxApp/web).

The website is loaded as-is from GitHub Pages. It is never forked, bundled or patched. It
detects the "extension" and uses it as it would on desktop Chrome. Downloads go through the
fast native path instead of the third-party CORS proxy, and the "Downloads may be slow" dialog
does not appear.

See [ARCHITECTURE.md](ARCHITECTURE.md) for the audit, design decisions, protocol mapping and
security model.

## Install

Download the APK from this repository's Releases page, or build it yourself (below), then
allow installing apps from unknown sources when Android asks.

## Build

Requirements: JDK 17 or newer (tested with 25) and the Android SDK (`local.properties` →
`sdk.dir`, or `ANDROID_HOME`). AGP installs SDK platform 37 on first build if it is missing
and the licenses are accepted. The Gradle wrapper downloads Gradle 9.9.3 and verifies its
SHA-256.

| Setting | Value | Why |
|---|---|---|
| Application id | `io.github.rtsblood.disbox` | |
| AGP / Kotlin | 9.5.3 / 2.4.21 (AGP built-in Kotlin) | |
| `compileSdk` | 37 | Required by androidx.core 1.19 and OkHttp 5.5 |
| `targetSdk` | 36 | Meets the Play requirement. Android 17 behavior changes have not been tested yet (the one remaining lint warning, `OldTargetApi`, is deliberate) |
| `minSdk` | 29 | Scoped storage and `MediaStore.Downloads` without legacy permissions |

```powershell
./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/disbox-android-1.0.0-debug.apk`. Install it with
`adb install -r app/build/outputs/apk/debug/disbox-android-1.0.0-debug.apk`.

| Task | What it does |
|---|---|
| `./gradlew assembleDebug` | Debug APK (WebView remote debugging on, page console in logcat) |
| `./gradlew assembleRelease` | R8-minified, resource-shrunk release APK, signed with the debug key (see below) |
| `./gradlew testDebugUnitTest` | JVM tests: extension semantics, URL policies, blob store, fetcher, wire protocol |
| `./gradlew lintDebug` | Android Lint |
| `./gradlew shimTest` | Runs the injected JS bridge against the live site's exact call sites (needs Node 20+) |

### Release APK and signing

This project has no dedicated release key. `./gradlew assembleRelease` writes
`app/build/outputs/apk/release/disbox-android-1.0.0-release.apk`. It is optimized, with WebView debugging and
page console logs off, and signed with the Android **debug key** that the Android SDK
generates automatically on the build machine (`%USERPROFILE%\.android\debug.keystore`).

* Publish this release APK, never the `-debug.apk`: the debug build allows anyone with USB
  access to the phone to inspect the page, including the stored webhook URL.
* Android only installs an update over an existing install when both are signed with the
  same key. Build every published release on the same machine and keep a backup of
  `debug.keystore`. An APK built elsewhere (another PC, or the CI artifact) needs an
  uninstall first.
* Debug-signed apps can't be published on Google Play; GitHub Releases is fine.

## Project layout

```
app/src/main/
  assets/disbox_bridge.js          JS shim injected at document start (chrome.runtime, save picker, share)
  java/io/github/rtsblood/disbox/
    MainActivity.kt                WebView host: insets, back navigation, pickers, share, lifecycle
    DisboxApplication.kt           Shared OkHttp client, temp-file store, cleanup scope
    DisboxOrigin.kt                The single trusted origin (exact tuple checks)
    extension/                     Native reimplementation of the Chrome extension
      DisboxExtensionBackground    the extension's message handling, same behavior case by case
      ExtensionFetcher             CORS-free Discord fetch (allowlisted, manual redirects, size cap)
      ExtensionHostPermissions     manifest host_permissions → HTTPS allowlist
      BridgeBlobStore              one-shot same-origin URLs for fetched payloads
    bridge/                        JS ⇄ native channel
      ExtensionBridge              addWebMessageListener + addDocumentStartJavaScript, origin checks
      BridgeSession                per-document request handling and cleanup
      BridgeProtocol               JSON envelopes and binary chunk frames
      BridgeResponses              shouldInterceptRequest responses for bridge URLs
      SaveStreamRegistry           streaming writes with backpressure
    web/                           WebView settings, navigation policy, clients, file chooser
    storage/                       SAF "Save as" picker, MediaStore Downloads targets
    download/                      DownloadListener (blob:/data: via the shim, https via DownloadManager)
    util/                          File-name and MIME-type helpers
  res/xml/network_security_config.xml   HTTPS-only, system CAs
app/src/test/                      JVM unit tests
tools/shim-test/bridge.test.mjs    Node contract tests for the shim
.github/workflows/ci.yml           Build, tests and lint on every push and pull request
```

## How the embedded extension works

1. **Detection.** At document start, `disbox_bridge.js` defines `chrome.runtime.sendMessage`
   in the `https://disboxapp.github.io` top frame only. The site's probe
   `sendMessage("jklpfhklkhbfgeencifbmkoiaokeieah", {message: {}})` is answered
   `{installed: true}` by the Kotlin reimplementation of the extension.
2. **Downloads.** For each file chunk the site sends `{message: {url}}`. Native code fetches
   the Discord CDN URL with OkHttp, without CORS, as the extension's `host_permissions`
   allowed, and only for Discord hosts. The body goes to a temp file, and the answer is
   `{data: "https://disboxapp.github.io/__disbox_extension_bridge__/blob/<token>"}`. The site
   runs `fetch(data)` exactly as it does with the extension's `data:` URL;
   `shouldInterceptRequest` streams the file once and the token is gone.
3. **Saving.** The shim provides `showSaveFilePicker`, replacing WebView's own version, which
   only works if the host app implements it. It opens the system "Save as" dialog, and the
   site's writes stream to the chosen file in 1 MiB binary frames, without buffering the whole
   file in memory.
4. **Uploads.** `<input type="file">` opens the system document picker. Uploads go straight
   from the page to Discord, as on desktop (the extension never handled uploads).
5. **Share.** `navigator.share` opens the Android share sheet.

Messages travel over `WebViewCompat.addWebMessageListener`, restricted to
`https://disboxapp.github.io`. Every message is also checked natively for origin and main frame.

## Using the app

* The site's Home page shows its own "not supported on mobile" warning (it sniffs the user
  agent). Tap **Continue anyway**. Pinch-zoom is enabled because the site's layout is
  desktop-sized.
* Your webhook URL stays in the WebView's local storage on this device. App data is excluded
  from Android backups and device transfer.
* Shared Disbox links (`https://disboxapp.github.io/web/file/…`) can open in the app. Without
  verified App Links, enable it under *Settings › Apps › Disbox Android › Open by default*.

## Credits

* [DisboxApp/web](https://github.com/DisboxApp/web): the Disbox web app this app loads
  (AGPL-3.0). `tools/shim-test/bridge.test.mjs` contains two short excerpts of its deployed
  bundle, used to test compatibility.
* [DisboxApp/extension](https://github.com/DisboxApp/extension): the Chrome extension whose
  behavior is reimplemented here. It is published without a license, so none of its code is
  included.

## License

Copyright (C) 2026 RTSBlood

This program is free software: you can redistribute it and/or modify it under the terms of
the GNU Affero General Public License as published by the Free Software Foundation, either
version 3 of the License, or (at your option) any later version. See [LICENSE](LICENSE).
