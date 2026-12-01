/*
 * Disbox extension bridge for Android WebView.
 *
 * Injected by the app at document start into https://disboxapp.github.io (top frame only).
 * It gives the unmodified live site what desktop Chrome + the DisboxDownloader extension give it:
 *
 *   chrome.runtime.sendMessage   the extension's message API, answered by native Kotlin
 *   window.showSaveFilePicker    "Save as" + streaming writes (Storage Access Framework)
 *   navigator.share              Android share sheet
 *   <a download href="blob:">    streamed to Downloads (WebView can't read blob: URLs natively)
 *
 * navigator.share and the chrome object are only installed when WebView lacks them.
 * showSaveFilePicker is always provided: WebView's own version depends on host support.
 * No eval, no HTML sinks. Messages go through the origin-scoped object injected by
 * WebViewCompat.addWebMessageListener; native re-validates origin and frame on every message.
 */
(() => {
  'use strict';

  const CONFIG = /*__DISBOX_BRIDGE_CONFIG__*/null;
  if (!CONFIG || CONFIG.v !== 1) return;

  const GUARD = Symbol.for('io.github.rtsblood.disbox.bridge');
  if (globalThis[GUARD]) return;

  // Top-level browsing context only.
  try {
    if (globalThis.top !== globalThis) return;
  } catch {
    return;
  }

  /** Exact origin comparison (validate-origins): Origin API when present, else parsed URLs. */
  function isTrustedContext(trusted) {
    try {
      if (typeof globalThis.Origin === 'function' && typeof globalThis.Origin.from === 'function') {
        return globalThis.Origin.from(globalThis).isSameOrigin(globalThis.Origin.from(trusted));
      }
      const here = new URL(globalThis.location.href);
      return here.origin !== 'null' && here.origin === new URL(trusted).origin;
    } catch {
      return false;
    }
  }

  if (!isTrustedContext(CONFIG.origin)) return;

  const port = globalThis[CONFIG.objectName];
  if (!port || typeof port.postMessage !== 'function') return;
  Object.defineProperty(globalThis, GUARD, { value: true });
  // Keep the raw channel private to this closure when the platform allows it.
  try {
    delete globalThis[CONFIG.objectName];
  } catch {
    /* non-configurable: harmless, native validates everything */
  }

  // ---------------------------------------------------------------------------
  // Small utilities with fallbacks for older WebView builds.
  // ---------------------------------------------------------------------------

  const withResolvers = typeof Promise.withResolvers === 'function'
    ? () => Promise.withResolvers()
    : () => {
        let resolve;
        let reject;
        const promise = new Promise((res, rej) => {
          resolve = res;
          reject = rej;
        });
        return { promise, resolve, reject };
      };

  const report = typeof globalThis.reportError === 'function'
    ? (error) => globalThis.reportError(error)
    : (error) => setTimeout(() => {
        throw error;
      });

  function randomId() {
    if (typeof crypto.randomUUID === 'function') return crypto.randomUUID();
    const bytes = crypto.getRandomValues(new Uint8Array(16));
    return Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
  }

  function toBase64(bytes) {
    if (typeof bytes.toBase64 === 'function') return bytes.toBase64();
    // Raw binary string for btoa(), built in chunks to stay under argument limits.
    let binary = '';
    for (let i = 0; i < bytes.length; i += 0x8000) {
      binary += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
    }
    return btoa(binary);
  }

  function defineValue(target, name, value) {
    Object.defineProperty(target, name, { value, writable: true, configurable: true, enumerable: true });
  }

  // ---------------------------------------------------------------------------
  // RPC over the native channel.
  // ---------------------------------------------------------------------------

  const DOC_ID = randomId();
  const MAGIC = 0x31584244; // "DBX1" little-endian
  const HEADER_BYTES = 12;
  const CHUNK_BYTES = CONFIG.chunkSize;
  const pending = new Map();
  let nextId = 1;

  function track() {
    const id = nextId++;
    const deferred = withResolvers();
    pending.set(id, deferred);
    return { id, promise: deferred.promise, fail: (error) => { pending.delete(id); deferred.reject(error); } };
  }

  function call(method, params) {
    const { id, promise, fail } = track();
    try {
      port.postMessage(JSON.stringify({ v: 1, doc: DOC_ID, id, method, params }));
    } catch (error) {
      fail(error);
    }
    return promise;
  }

  /** Sends one ≤ CHUNK_BYTES piece of a stream; resolves when native has written it. */
  function sendChunk(streamId, bytes) {
    const { id, promise, fail } = track();
    try {
      if (CONFIG.binary) {
        const frame = new Uint8Array(HEADER_BYTES + bytes.byteLength);
        const header = new DataView(frame.buffer);
        header.setUint32(0, MAGIC, true);
        header.setUint32(4, id, true);
        header.setUint32(8, streamId, true);
        frame.set(bytes, HEADER_BYTES);
        port.postMessage(frame.buffer);
      } else {
        port.postMessage(JSON.stringify({
          v: 1, doc: DOC_ID, id, method: 'stream.write', params: { streamId, data: toBase64(bytes) },
        }));
      }
    } catch (error) {
      fail(error);
    }
    return promise;
  }

  function toError(error) {
    const name = error && typeof error.name === 'string' ? error.name : 'UnknownError';
    const message = error && typeof error.message === 'string' ? error.message : 'Bridge failure';
    if (name === 'TypeError') return new TypeError(message);
    const result = new DOMException(message, name === 'RuntimeLastError' ? 'OperationError' : name);
    if (name === 'RuntimeLastError') Object.defineProperty(result, 'runtimeLastError', { value: true });
    return result;
  }

  function onNativeMessage(event) {
    let message;
    try {
      message = JSON.parse(event.data);
    } catch {
      return;
    }
    if (!message || message.v !== 1) return;
    if (typeof message.event === 'string') {
      handleEvent(message.event, message.params || {});
      return;
    }
    const deferred = pending.get(message.id);
    if (!deferred) return;
    pending.delete(message.id);
    if (message.ok) deferred.resolve(message.value);
    else deferred.reject(toError(message.error));
  }

  if (typeof port.addEventListener === 'function') port.addEventListener('message', onNativeMessage);
  else port.onmessage = onNativeMessage;

  call('hello', {}).catch(() => {});

  // ---------------------------------------------------------------------------
  // chrome.runtime: the DisboxDownloader extension (externally_connectable).
  // ---------------------------------------------------------------------------

  const NO_EXTENSION_ID = 'chrome.runtime.sendMessage() called from a webpage must specify an '
    + 'Extension ID (string) for its first argument.';
  let lastError;
  let lastErrorChecked = false;

  function invokeCallback(callback, response, error) {
    lastError = error ? { message: error.message } : undefined;
    lastErrorChecked = false;
    try {
      if (error) callback();
      else callback(response);
    } catch (thrown) {
      report(thrown);
    } finally {
      if (lastError && !lastErrorChecked) console.error(`Unchecked runtime.lastError: ${lastError.message}`);
      lastError = undefined;
    }
  }

  function sendMessage(...args) {
    const callback = typeof args[args.length - 1] === 'function' ? args.pop() : undefined;
    const [extensionId, message] = args;
    if (args.length < 2 || typeof extensionId !== 'string') throw new TypeError(NO_EXTENSION_ID);
    // Same JSON serialization contract as Chrome extension messaging (throws on cycles/BigInt).
    const serialized = JSON.parse(JSON.stringify({ message: message === undefined ? null : message }));
    const outcome = call('runtime.sendMessage', { extensionId, message: serialized.message }).then(
      (value) => ({ response: value ? value.response : undefined }),
      (error) => ({ error }),
    );
    if (callback) {
      outcome.then(({ response, error }) => invokeCallback(callback, response, error));
      return undefined;
    }
    return outcome.then(({ response, error }) => {
      if (error) throw new Error(error.message);
      return response;
    });
  }

  const runtime = {};
  Object.defineProperty(runtime, 'sendMessage', { value: sendMessage, enumerable: true });
  Object.defineProperty(runtime, 'lastError', {
    enumerable: true,
    get() {
      lastErrorChecked = true;
      return lastError;
    },
  });

  const chromeObject = typeof globalThis.chrome === 'object' && globalThis.chrome !== null ? globalThis.chrome : {};
  if (!chromeObject.runtime || typeof chromeObject.runtime.sendMessage !== 'function') {
    Object.defineProperty(chromeObject, 'runtime', { value: runtime, configurable: true, enumerable: true });
  }
  if (globalThis.chrome !== chromeObject) defineValue(globalThis, 'chrome', chromeObject);

  // ---------------------------------------------------------------------------
  // Streaming writes shared by showSaveFilePicker and blob downloads.
  // ---------------------------------------------------------------------------

  const notSupported = (what) => new DOMException(`${what} is not supported by this file stream.`, 'NotSupportedError');

  async function writeData(streamId, chunk, position) {
    let data = chunk;
    const isParams = data !== null && typeof data === 'object' && !(data instanceof Blob)
      && !(data instanceof ArrayBuffer) && !ArrayBuffer.isView(data);
    if (isParams) {
      if (data.type !== 'write') throw notSupported(`"${String(data.type)}"`);
      if (data.position != null && data.position !== position) throw notSupported('Writing at another position');
      data = data.data;
    }
    if (typeof data === 'string') data = new TextEncoder().encode(data);

    if (data instanceof Blob) {
      let written = 0;
      for (let offset = 0; offset < data.size; offset += CHUNK_BYTES) {
        const piece = new Uint8Array(await data.slice(offset, offset + CHUNK_BYTES).arrayBuffer());
        await sendChunk(streamId, piece);
        written += piece.byteLength;
      }
      return written;
    }

    let bytes;
    if (data instanceof ArrayBuffer) bytes = new Uint8Array(data);
    else if (ArrayBuffer.isView(data)) bytes = new Uint8Array(data.buffer, data.byteOffset, data.byteLength);
    else throw new TypeError('The provided value is not of type (ArrayBuffer or ArrayBufferView or Blob or USVString or WriteParams).');
    for (let offset = 0; offset < bytes.byteLength; offset += CHUNK_BYTES) {
      await sendChunk(streamId, bytes.subarray(offset, offset + CHUNK_BYTES));
    }
    return bytes.byteLength;
  }

  /** A WritableStream shaped like FileSystemWritableFileStream (sequential writes only). */
  function createWritableFileStream(streamId) {
    let position = 0;
    const stream = new WritableStream({
      async write(chunk) {
        position += await writeData(streamId, chunk, position);
      },
      async close() {
        await call('stream.close', { streamId });
      },
      async abort() {
        await call('stream.abort', { streamId }).catch(() => {});
      },
    });
    Object.defineProperties(stream, {
      write: {
        value: async (data) => {
          const writer = stream.getWriter();
          try {
            await writer.write(data);
          } finally {
            writer.releaseLock();
          }
        },
      },
      seek: { value: async () => { throw notSupported('Seeking'); } },
      truncate: { value: async () => { throw notSupported('Truncating'); } },
    });
    return stream;
  }

  // ---------------------------------------------------------------------------
  // window.showSaveFilePicker (File System Access) → system "Save as" dialog.
  // ---------------------------------------------------------------------------

  const MIME_TYPE = /^[a-z0-9][a-z0-9!#$&^_.+-]*\/[a-z0-9][a-z0-9!#$&^_.+-]*$/i;

  function firstAcceptedMimeType(types) {
    if (!Array.isArray(types)) return '';
    for (const type of types) {
      const accept = type && type.accept;
      if (accept && typeof accept === 'object') {
        const match = Object.keys(accept).find((key) => MIME_TYPE.test(key));
        if (match) return match;
      }
    }
    return '';
  }

  function createFileHandle(handleId, name) {
    const handle = {
      kind: 'file',
      name,
      async getFile() {
        throw new DOMException('Reading a file picked for saving is not supported.', 'NotAllowedError');
      },
      async createWritable(options = {}) {
        const { streamId } = await call('fs.createWritable', {
          handleId,
          keepExistingData: Boolean(options && options.keepExistingData),
        });
        return createWritableFileStream(streamId);
      },
      async isSameEntry(other) {
        return other === handle;
      },
      async queryPermission() {
        return 'granted';
      },
      async requestPermission() {
        return 'granted';
      },
    };
    Object.defineProperty(handle, Symbol.toStringTag, { value: 'FileSystemFileHandle' });
    return Object.freeze(handle);
  }

  // Installed even when WebView exposes its own showSaveFilePicker (WebView 157+): in an
  // embedded WebView the native picker only works if the host app implements a MODE_SAVE file
  // chooser, otherwise it rejects with AbortError. This app provides the picker through the
  // bridge instead (SAF "Save as" + streamed writes), which behaves the same on every version.
  {
    defineValue(globalThis, 'showSaveFilePicker', async function showSaveFilePicker(options = {}) {
      const activation = globalThis.navigator && globalThis.navigator.userActivation;
      if (activation && !activation.isActive) {
        throw new DOMException('Must be handling a user gesture to show a file picker.', 'SecurityError');
      }
      const settings = options || {};
      const suggestedName = typeof settings.suggestedName === 'string' ? settings.suggestedName : '';
      const { handleId, name } = await call('fs.showSaveFilePicker', {
        suggestedName,
        mimeType: firstAcceptedMimeType(settings.types),
      });
      return createFileHandle(handleId, name);
    });
  }

  // ---------------------------------------------------------------------------
  // navigator.share → Android share sheet.
  // ---------------------------------------------------------------------------

  function normalizeShareData(data) {
    if (data === null || typeof data !== 'object') {
      throw new TypeError("Failed to execute 'share' on 'Navigator': No known share data fields supplied.");
    }
    if (data.files !== undefined && !(Array.isArray(data.files) && data.files.length === 0)) {
      throw new TypeError("Failed to execute 'share' on 'Navigator': Sharing files is not supported.");
    }
    const result = {};
    if (data.title !== undefined) result.title = String(data.title);
    if (data.text !== undefined) result.text = String(data.text);
    if (data.url !== undefined) {
      let url;
      try {
        url = new URL(String(data.url), globalThis.document ? globalThis.document.baseURI : undefined);
      } catch {
        throw new TypeError("Failed to execute 'share' on 'Navigator': Invalid URL");
      }
      if (url.protocol !== 'https:' && url.protocol !== 'http:') {
        throw new TypeError("Failed to execute 'share' on 'Navigator': Invalid URL");
      }
      result.url = url.href;
    }
    if (!('title' in result) && !('text' in result) && !('url' in result)) {
      throw new TypeError("Failed to execute 'share' on 'Navigator': No known share data fields supplied.");
    }
    return result;
  }

  const navigatorTarget = typeof globalThis.Navigator === 'function' ? globalThis.Navigator.prototype : globalThis.navigator;
  if (navigatorTarget && globalThis.navigator && typeof globalThis.navigator.share !== 'function') {
    let sharing = false;
    defineValue(navigatorTarget, 'share', async function share(data) {
      if (sharing) throw new DOMException('An earlier share has not yet completed.', 'InvalidStateError');
      const payload = normalizeShareData(data);
      sharing = true;
      try {
        await call('share', payload);
      } finally {
        sharing = false;
      }
    });
    if (typeof globalThis.navigator.canShare !== 'function') {
      defineValue(navigatorTarget, 'canShare', function canShare(data) {
        try {
          normalizeShareData(data);
          return true;
        } catch {
          return false;
        }
      });
    }
  }

  // ---------------------------------------------------------------------------
  // <a download href="blob:|data:"> → native DownloadListener → back here to read the bytes.
  // ---------------------------------------------------------------------------

  const REVOKE_GRACE_MS = 60_000;
  const MAX_REMEMBERED_NAMES = 32;
  const blobsByUrl = new Map();
  const downloadNames = new Map();

  if (typeof URL.createObjectURL === 'function' && typeof URL.revokeObjectURL === 'function') {
    const createObjectURL = URL.createObjectURL;
    const revokeObjectURL = URL.revokeObjectURL;
    defineValue(URL, 'createObjectURL', function createObjectURLWithTracking(object) {
      const url = createObjectURL.call(URL, object);
      if (object instanceof Blob) blobsByUrl.set(url, object);
      return url;
    });
    defineValue(URL, 'revokeObjectURL', function revokeObjectURLWithGrace(url) {
      revokeObjectURL.call(URL, url);
      // Pages often revoke right after click(); keep the Blob until the download is read.
      if (blobsByUrl.has(url)) {
        setTimeout(() => {
          blobsByUrl.delete(url);
          downloadNames.delete(url);
        }, REVOKE_GRACE_MS);
      }
    });
  }

  function rememberDownload(anchor) {
    try {
      if (!anchor.hasAttribute('download')) return;
      const href = anchor.href;
      if (!/^(blob|data):/i.test(href)) return;
      downloadNames.set(href, anchor.getAttribute('download') || '');
      if (downloadNames.size > MAX_REMEMBERED_NAMES) downloadNames.delete(downloadNames.keys().next().value);
    } catch {
      /* not an anchor we can read */
    }
  }

  // Detached anchors (a.click() without insertion) never reach a document listener.
  if (typeof globalThis.HTMLAnchorElement === 'function') {
    const nativeClick = globalThis.HTMLAnchorElement.prototype.click;
    defineValue(globalThis.HTMLAnchorElement.prototype, 'click', function click() {
      rememberDownload(this);
      return nativeClick.call(this);
    });
  }
  if (typeof globalThis.addEventListener === 'function') {
    globalThis.addEventListener('click', (event) => {
      const target = event.target;
      const anchor = target && typeof target.closest === 'function' ? target.closest('a[download]') : null;
      if (anchor) rememberDownload(anchor);
    }, true);
  }

  async function saveRequestedDownload({ url, mimeType, fileName }) {
    if (typeof url !== 'string') return;
    let streamId;
    try {
      const blob = blobsByUrl.get(url) || await (await fetch(url)).blob();
      const name = downloadNames.get(url) || fileName || 'download';
      downloadNames.delete(url);
      ({ streamId } = await call('download.begin', { fileName: name, mimeType: blob.type || mimeType || '' }));
      await writeData(streamId, blob, 0);
      await call('stream.close', { streamId });
    } catch (error) {
      if (streamId !== undefined) await call('stream.abort', { streamId }).catch(() => {});
      console.error('Disbox: the download could not be saved.', error);
    }
  }

  function handleEvent(name, params) {
    if (name === 'download.requested') saveRequestedDownload(params);
  }
})();
