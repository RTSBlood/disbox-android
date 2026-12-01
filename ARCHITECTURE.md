# Disbox Android (unofficial) — Architecture

This app is a native Android shell (Kotlin, AndroidX WebKit) around the **live** Disbox
web app at `https://disboxapp.github.io/web/`. It embeds everything the
[DisboxDownloader Chrome extension](https://github.com/DisboxApp/extension) does, so the
website behaves exactly as it does on desktop Chrome with the extension installed. The
website is never modified, forked or bundled: the APK only loads the hosted URL.

## 1. Audit summary

### 1.1 What the extension is

The extension (`manifest_version: 3`, v1.0.0) is a single service worker
(`background.js`) with one `chrome.runtime.onMessageExternal` listener. It always keeps the
channel open, then:

| Incoming request | Extension behavior |
|---|---|
| falsy, or without a truthy `message` | never answers |
| `message` without a truthy `url` | answers `{ installed: true }` (presence probe) |
| `message.url` | `fetch()`es it (CORS lifted by `host_permissions`), reads the body as a Blob, answers `{ data: <base64 data: URL> }` |
| `message.url`, fetch fails | logs the error and never answers |

The extension repository has no license, so this project does not copy its code. The Kotlin
version (`DisboxExtensionBackground`) is a clean-room reimplementation of the behavior above.

| Manifest key | Value | Meaning for Android |
|---|---|---|
| `externally_connectable.matches` | `*://localhost/*`, `*://disboxapp.github.io/*` | Only that origin may talk to the bridge. Localhost is a dev-only origin and is not loaded by the APK. |
| `host_permissions` | `*://*.discordapp.com/*`, `*://*.discord.com/*` | The only hosts the background fetch may read cross-origin. Becomes the native fetch allowlist. |
| `discordappcom_rule.json`, `discordcom_rule.json` | `declarativeNetRequest` `allowAllRequests` rules | **Dead code**: the manifest has no `declarative_net_request` key and no DNR permission, so Chrome never loads them. Nothing to port. |
| `onInstalled` | logs a message | No behavior. |

There is no content script, no storage, no popup and no other permission.

### 1.2 How the website uses it

Verified against both `DisboxApp/web@6efbc7f` and the **deployed** bundle
(`/web/static/js/main.b5958134.js`, last modified 2025-01-18), which match.

| Location | Call | Expectation |
|---|---|---|
| `ExtensionDialog.js` (mounted by `App`) | `chrome.runtime.sendMessage("jklpfhklkhbfgeencifbmkoiaokeieah", { message: {} }, cb)` | `cb(response)` with `response.installed === true`, otherwise the "Downloads may be slow / Install" dialog opens. A thrown `ReferenceError` (no `chrome`) also opens it. |
| `disbox-file-manager.js` `fetchUrlFromExtension(url)` | `chrome.runtime.sendMessage(ID, { message: { url } }, cb)` | `cb({ data })`; the page then runs `await (await fetch(data)).blob()`. If `response` is falsy or has no `data`, it falls back to `https://api.allorigins.win/raw?url=…` (a third-party CORS proxy). |

Everything else the site does is plain web platform:

* **Uploads**: hidden `<input type="file">`, `File.slice().arrayBuffer()` in ~25 MB chunks,
  `fetch()` POST to `https://discordapp.com/api/webhooks/{id}/{token}` (Discord sends CORS
  headers, so the extension was never involved). Metadata goes to `https://disbox-server.fly.dev`.
* **Downloads**: `pickLocationAsWritable()` → bundled `native-file-system-adapter@3.0.0`
  `showSaveFilePicker()`. When the browser has no native `showSaveFilePicker` (Android
  WebView does not), the adapter buffers the **whole file** as Blob parts and finally
  triggers `<a download>` on a `blob:` URL (lazy chunk `631.e0b9cfbd.chunk.js`).
* **Share**: `navigator.share({ title, url })` if present, else `navigator.clipboard.writeText()`.
* **External links**: `target="_blank"` anchors and `window.open()` to GitHub / Discord.
* **State**: the Discord webhook URL (a full-access credential) lives in `localStorage`.
* **Routing**: React Router under `/web`, GitHub Pages `404.html` → `/?/…` redirect trick.

## 2. Chosen architecture

```
┌──────────────── WebView (https://disboxapp.github.io/web/) ────────────────┐
│ live React bundle (unmodified)                                             │
│     │ chrome.runtime.sendMessage(ID, {message:{url}}, cb)                  │
│     ▼                                                                      │
│ disbox_bridge.js  ← injected at document start, origin-scoped              │
│   • chrome.runtime polyfill   • showSaveFilePicker   • navigator.share      │
│   • blob: download resolver                                                │
│     │ __disboxNative.postMessage(JSON | ArrayBuffer)   ▲ replies / events  │
└─────┼──────────────────────────────────────────────────┼───────────────────┘
      ▼   WebViewCompat.addWebMessageListener            │ JavaScriptReplyProxy
┌──────────────────────────── Kotlin ────────────────────┴───────────────────┐
│ ExtensionBridge (origin + main-frame check) → BridgeSession (per document)  │
│   DisboxExtensionBackground  = background.js onMessageExternal, in Kotlin   │
│   ExtensionFetcher (OkHttp, host allowlist) → BridgeBlobStore (temp files)  │
│   SaveStreamRegistry → SAF document / MediaStore Downloads                  │
│ DisboxWebViewClient.shouldInterceptRequest serves one-shot blob URLs        │
└─────────────────────────────────────────────────────────────────────────────┘
```

**Decision: native Kotlin re-implementation of `background.js` + a document-start JS
shim + an origin-scoped `WebMessageListener`, with fetched payloads handed back as
one-shot same-origin URLs served by `shouldInterceptRequest`.**

Why this design:

1. **The extension's only real capability is a CORS-free fetch.** That is a networking
   concern, so it belongs in Kotlin (OkHttp, coroutines, cancellation, timeouts), not in an
   embedded JS engine.
2. **`addWebMessageListener` is the only bridge with built-in origin scoping.** The
   injected object exists only in frames whose origin matches
   `https://disboxapp.github.io`; the native side re-checks the origin tuple and
   `isMainFrame` on every message. It is asynchronous and supports binary
   (`ArrayBuffer`) messages.
3. **`addDocumentStartJavaScript`** installs `window.chrome.runtime` before the bundle's
   first line runs, on every document (initial load, reload, `404.html` redirect). SPA
   route changes keep the same document, so the shim persists. Fallback for very old
   WebView: `evaluateJavascript` in `onPageStarted` (the probe runs in a React effect,
   well after that).
4. **No base64 over the bridge.** The extension answers with a `data:` URL; a 25 MB chunk
   would become a ~33 MB string copied across IPC several times. The page only ever uses
   the value as `fetch(data)`, so the bridge answers with
   `https://disboxapp.github.io/__disbox_extension_bridge__/blob/<256-bit token>` instead.
   `shouldInterceptRequest` streams the temp file for that token exactly once. It is
   same-origin, so there is no CORS, no CSP `connect-src` problem and no copy in JS. Bytes
   are never base64-encoded.
5. **Temp file first, answer second.** The fetch is written fully to app cache before the
   page gets an answer. That keeps the extension's failure semantics: any network error
   means no answer, so the page falls back as it does in Chrome. A failure halfway through
   a stream could not do that.

Alternatives rejected:

| Alternative | Why not |
|---|---|
| Embedded JS runtime (QuickJS/J2V8) running `background.js` | Still needs native fetch + CORS bypass; adds an engine, a polyfilled `FileReader`, and ~1–3 MB for a 30-line script. |
| `addJavascriptInterface` | Exposed to every frame and origin, synchronous, string-only; origin checks would rely on `webView.url` races. |
| Literal `data:` URL parity | Memory blow-up on 25 MB chunks; same observable behavior is achieved via `fetch()`. |
| Streaming the upstream body directly (no temp file) | Mid-stream failures would surface as a corrupt `fetch()` instead of "no response" → proxy fallback. |
| Patching the site (local copy, injected CSS/JS changes to its logic) | Forbidden by the brief and brittle. The shim only adds the missing browser/extension APIs. |

### 2.1 Platform gaps filled in addition to the extension

Desktop Chrome gives the site three more capabilities that Android WebView lacks. Without
them the upload, download and share flows break on mobile, so the shim provides them.
`navigator.share` is only installed when WebView has none. `showSaveFilePicker` is always
installed: WebView 157+ exposes a native one, but in an embedded WebView it only works if the
host app implements a `MODE_SAVE` file chooser, and otherwise rejects with `AbortError`
(observed on a device with WebView 157.0.8103.52). The bridge picker behaves the same on every
WebView version.

| Gap in WebView | Effect on Disbox without it | What the APK provides |
|---|---|---|
| `window.showSaveFilePicker` (missing before WebView 157; host-dependent after) | Older: the adapter buffers the entire file in memory, then fires a `blob:` download WebView can't save. 157+: `AbortError` before the download starts | Native **Storage Access Framework** "Save as" dialog; `createWritable()` returns a real `WritableStream` that streams chunks to the chosen document as they download |
| `<a download href="blob:…">` | `DownloadListener` receives a `blob:` URL native code can't read | Shim keeps a `blob:` URL → `Blob` map (`URL.createObjectURL` hook, 60 s grace after revoke) and streams it to **MediaStore Downloads** |
| `navigator.share` | Falls back to clipboard (activation often expired after network calls) | Android share sheet (`ACTION_SEND`) |
| `<input type=file>` | No picker | `WebChromeClient.onShowFileChooser` → `OpenDocument` / `OpenMultipleDocuments` |

## 3. Protocol mapping

### 3.1 Extension contract

| Web frontend expectation | Injected JS shim (`disbox_bridge.js`) | Native Android handler |
|---|---|---|
| `typeof chrome.runtime.sendMessage === 'function'` | Defines `window.chrome` (if absent) and `chrome.runtime = { sendMessage, lastError }` | — |
| `sendMessage(ID, { message: {} }, cb)` → `cb({ installed: true })` | `rpc('runtime.sendMessage', { extensionId, message })` | `DisboxExtensionBackground.onMessageExternal` → `Respond({installed:true})` |
| `sendMessage(ID, { message: { url } }, cb)` → `cb({ data })`, then `fetch(data).blob()` | Same RPC; passes `response` to `cb` unchanged | `ExtensionFetcher`: allowlist check → OkHttp GET → temp file → `BridgeBlobStore.register` → `Respond({data: "https://disboxapp.github.io/__disbox_extension_bridge__/blob/<token>"})` |
| `fetch(data)` | — | `DisboxWebViewClient.shouldInterceptRequest`: GET + valid token → `200` streaming the file (`Content-Type` from Discord, `Cache-Control: no-store`, `X-Content-Type-Options: nosniff`, `Cross-Origin-Resource-Policy: same-origin`). An unknown, expired or reused token fails the body read, so the page's `.blob()` throws instead of writing an empty chunk; non-GET gets `405`. Bridge paths never reach the network |
| Fetch failure → `cb(undefined)` (port closes) → page resolves `null` → proxy fallback | Calls `cb()` with `chrome.runtime.lastError = { message }` set only during the callback; unchecked errors are logged like Chrome | `NoResponse` → RPC error `"The message port closed before a response was received."` |
| Falsy `request` / `request.message` → extension never answers | Same | `NoResponse` |
| Unknown extension ID | `lastError: "Could not establish connection. Receiving end does not exist."` | `NoReceiver` |
| `sendMessage(message)` without ID from a web page throws | Throws `TypeError` synchronously (page catches it) | — |
| Promise form (MV3) | Returns a `Promise` when no callback is given | — |
| Exception thrown inside the page's callback (e.g. `t.data` on `undefined`) | Reported with `reportError()`, never breaks the bridge | — |

### 3.2 Wire format (shim ⇄ native)

* **Requests** (string): `{"v":1,"doc":"<uuid>","id":N,"method":"…","params":{…}}`
* **Binary stream chunk** (ArrayBuffer): 12-byte little-endian header
  bytes `"DBX1"` (`0x31584244` as u32 LE) `| callId u32 | streamId u32` + payload (≤ 1 MiB).
  Base64 fallback: `method: "stream.write"` with `params.data` when the WebView lacks
  `WEB_MESSAGE_ARRAY_BUFFER`.
* **Replies**: `{"v":1,"id":N,"ok":true,"value":…}` or
  `{"v":1,"id":N,"ok":false,"error":{"name":"AbortError","message":"…"}}`
* **Events** (native → JS): `{"v":1,"event":"download.requested","params":{…}}`

| Method | Params | Value | Native handler |
|---|---|---|---|
| `hello` | — | `{}` | Starts a `BridgeSession` for this document. The previous one is disposed: in-flight fetches cancelled, partial files deleted, tokens revoked |
| `runtime.sendMessage` | `extensionId`, `message` | `{ response }` | `DisboxExtensionBackground` |
| `fs.showSaveFilePicker` | `suggestedName`, `mimeType` | `{ handleId, name }` | `ACTION_CREATE_DOCUMENT` (`AbortError` on cancel) |
| `fs.createWritable` | `handleId` | `{ streamId }` | `ContentResolver.openOutputStream(uri, "wt")` |
| `download.begin` | `fileName`, `mimeType` | `{ streamId }` | `MediaStore.Downloads` insert with `IS_PENDING=1` |
| `stream.write` | binary frame or `streamId`, `data` | `{}` (ack = backpressure) | Serialized write on `Dispatchers.IO` |
| `stream.close` | `streamId` | `{ name }` | flush, close, publish (`IS_PENDING=0`), toast |
| `stream.abort` | `streamId` | `{}` | close + delete the partial document |
| `share` | `title`, `text`, `url` | `{}` | `Intent.createChooser(ACTION_SEND)` |

### 3.3 End-to-end download (desktop parity)

1. User taps **Download** → `showSaveFilePicker()` (shim) → system "Save as" dialog.
2. `fileManager.downloadFile` → for each chunk: webhook `GET /messages/{id}` (page) →
   `sendMessage(ID, {message:{url}})` → native OkHttp → temp file → `{data: bridgeUrl}`.
3. Page `fetch(bridgeUrl)` → intercepted, streamed from the unlinked temp file → `Blob`.
4. Page `writer.write(blob)` → shim slices it into 1 MiB frames → native appends to the
   SAF document; each ack releases the next frame.
5. `writer.close()` → native closes the document and shows a toast.

## 4. Security and origin isolation

Applied from the updated `GoogleChrome/modern-web-guidance` skill (guides
`validate-origins`, `security`, `privacy`, `js`) to the WebView integration layer only:

* **Exact origin tuples, never string prefixes** (`validate-origins`). Native:
  `TrustedOrigin` compares scheme `https`, host `disboxapp.github.io` and port 443 on a
  parsed URL. Userinfo is rejected, so `https://disboxapp.github.io.evil.example` cannot
  match. Shim: `Origin.from(self).isSameOrigin(Origin.from(TRUSTED))` when the Origin API
  exists, with the guide's `new URL().origin` fallback that rejects `"null"`. The bridge
  is also top-frame only.
* **Defense in depth on every message.** The `allowedOriginRules` given to
  `addWebMessageListener` and `addDocumentStartJavaScript` are re-checked natively
  (`sourceOrigin`, `isMainFrame`). Envelopes are size-capped. Stale-document messages are
  dropped. No `addJavascriptInterface`, no `eval`, no `innerHTML` in the shim.
* **Outbound allowlist enforced natively.** The extension's `host_permissions` become an
  OkHttp **network interceptor**, checked on every hop including redirects: `https` only,
  port 443, `discord.com` / `discordapp.com` or a dot-prefixed subdomain. The page cannot
  turn the bridge into a proxy to arbitrary hosts or the local network.
  (`restrict-outbound-connections` is gated by the skill as a volatile, single-engine
  feature; it was not adopted for the page, and the allowlist lives in native code instead.)
* **Served payloads are inert** (`security` companion headers). Every response carries
  `X-Content-Type-Options: nosniff`, `Cross-Origin-Resource-Policy: same-origin` and
  `Cache-Control: no-store`. Tokens are 256-bit `SecureRandom`, single use, and expire
  after 5 minutes.
* **Transport.** `MIXED_CONTENT_NEVER_ALLOW`. `network_security_config.xml` disables
  cleartext and trusts only system CAs; user CAs are trusted only in debug builds. Main
  frame navigation in-app is limited to the trusted origin. Other `http(s)` links open in
  the browser, and only on a user gesture. Every other scheme (`intent:`, `file:`,
  `javascript:`, `content:`) is blocked.
* **WebView hardening.** `allowFileAccess=false`, `allowContentAccess=false`, no
  geolocation, no multiple windows, no third-party cookies, Safe Browsing on, and
  algorithmic darkening off (the site has its own theme). Remote debugging is on only in
  debug builds. Default TLS error handling is kept (never `proceed()`).
* **Privacy** (`privacy`). Webhook URLs and signed Discord attachment URLs are
  credentials, so native code never logs URLs, only hosts and status codes. Page console
  output goes to logcat only in debug builds. `allowBackup=false` and
  `dataExtractionRules` exclude app data (WebView `localStorage` holds the webhook URL)
  from cloud backup and device transfer. Temp files are unlinked once opened, purged by
  TTL, and wiped at startup.
* **User-mediated capabilities.** `showSaveFilePicker` needs transient user activation, as
  in the spec. Saves only reach a document the user picked, or Downloads for an explicit
  `<a download>`. Only one picker can be open at a time.

Residual risks, all on the website side and out of scope because the site must not be
modified:

* The page loads `https://cdn.jsdelivr.net/npm/native-file-system-adapter/mod.js`
  unversioned and without SRI.
* The page keeps the webhook credential in `localStorage`.

Anything running in the page origin can use the bridge, exactly as with the Chrome
extension. The bridge's reach is limited to Discord GETs, user-chosen saves and the share
sheet.

## 5. Lifecycle, cancellation, errors

* One `BridgeSession` per document, identified by a random `doc` id from the shim's
  `hello`. A new document, `onPageStarted`, or `Activity.onDestroy` disposes it: its
  `CoroutineScope` is cancelled (OkHttp calls cancelled through `invokeOnCancellation`),
  open streams are aborted and their partial documents deleted, and blob tokens are
  revoked.
* Errors cross the bridge as `{name, message}` and are rethrown in JS as `DOMException`,
  matching what the page would see from the real APIs (`AbortError`, `NotAllowedError`,
  `InvalidStateError`, …). Extension errors surface as `chrome.runtime.lastError`.
* Rotation and dark-mode changes don't recreate the Activity (`configChanges`), so a
  transfer survives them. A crashed or killed renderer (`onRenderProcessGone`) is
  recovered by recreating the WebView.

## 6. Deliberate deviations from the Chrome extension

| Topic | Chrome + extension | APK | Reason |
|---|---|---|---|
| Fetch answer | `data:` URL | one-shot same-origin URL | Memory; identical for `fetch(data)` |
| Failure timing | callback fires when the service worker's port closes (seconds later) | immediately | Same outcome, faster fallback |
| Schemes | `*://` (http + https) | https only | Discord is https-only; no cleartext |
| Non-2xx upstream | body returned as data | body returned as data | **Kept for parity** (the page does not check status) |
| Hosts without permission but with CORS | may succeed | refused | Strict allowlist |

## 7. Known limitations

* The website itself shows "Disbox is not currently supported on mobile devices" on its
  Home page (UA sniffing) and is laid out for desktop. Tap **Continue anyway**; pinch-zoom
  is enabled. The UA is not spoofed.
* Long transfers run in the foreground WebView. Android may kill them after the app has
  been in the background for a long time; there is no foreground service.
* Very old WebView builds without `WEB_MESSAGE_LISTENER` (before Chromium 82) get an
  "update Android System WebView" screen instead of a degraded bridge.
