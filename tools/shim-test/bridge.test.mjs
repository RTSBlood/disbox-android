// Contract tests for app/src/main/assets/disbox_bridge.js.
//
// The shim runs in a Node VM context standing in for the WebView page. A fake native side
// speaks the same wire protocol as ExtensionBridge/BridgeSession. The page code exercised here
// is copied verbatim from the live bundle (https://disboxapp.github.io/web/static/js/main.b5958134.js),
// so these tests pin compatibility with what the deployed site actually runs.
//
// Run: node --test tools/shim-test/bridge.test.mjs   (or ./gradlew shimTest)

import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { randomBytes } from 'node:crypto';
import vm from 'node:vm';

const SOURCE = readFileSync(new URL('../../app/src/main/assets/disbox_bridge.js', import.meta.url), 'utf8');
const PLACEHOLDER = '/*__DISBOX_BRIDGE_CONFIG__*/null';
const EXTENSION_ID = 'jklpfhklkhbfgeencifbmkoiaokeieah';
const MAGIC = 0x31584244;
const MIB = 1024 * 1024;
const BRIDGE_URL = `https://disboxapp.github.io/__disbox_extension_bridge__/blob/${'t'.repeat(43)}`;
const PORT_CLOSED = 'The message port closed before a response was received.';
const NO_RECEIVER = 'Could not establish connection. Receiving end does not exist.';

// Verbatim from main.b5958134.js: ExtensionDialog's probe and fetchUrlFromExtension.
// Source: DisboxApp/web (https://github.com/DisboxApp/web), licensed under AGPL-3.0.
const LIVE_BUNDLE_CALLS = `
globalThis.__probe = function (o) {
  try{chrome.runtime.sendMessage("jklpfhklkhbfgeencifbmkoiaokeieah",{message:{}},(function(e){e&&e.installed||o(!0)}))}catch(e){o(!0)}
};
globalThis.__fetchUrlFromExtension = function (t) {
  return new Promise((function(e,n){try{chrome.runtime.sendMessage("jklpfhklkhbfgeencifbmkoiaokeieah",{message:{url:t}},(function(t){t&&"data"in t||e(null),e(t.data)}))}catch(r){e(null)}}));
};
`;

/** Fake native side: same envelopes and semantics as the Kotlin bridge. */
function createNative() {
  const native = {
    requests: [],
    frames: [],
    streams: new Map(),
    closed: [],
    aborted: [],
    shares: [],
    picker: null,
    opened: null,
    pickerResult: { handleId: 1, name: 'picked.mkv' },
    fetchResult: (url) => (url.includes('fail') ? null : BRIDGE_URL),
  };
  native.handle = (data, reply) => {
    if (typeof data !== 'string') {
      const view = new DataView(data);
      assert.equal(view.getUint32(0, true), MAGIC, 'frame magic');
      const id = view.getUint32(4, true);
      const streamId = view.getUint32(8, true);
      native.frames.push({ streamId, size: data.byteLength - 12 });
      native.streams.get(streamId).push(Buffer.from(data.slice(12)));
      reply({ v: 1, id, ok: true, value: {} });
      return;
    }
    const msg = JSON.parse(data);
    assert.equal(msg.v, 1);
    native.requests.push(msg);
    const ok = (value) => reply({ v: 1, id: msg.id, ok: true, value });
    const fail = (name, message) => reply({ v: 1, id: msg.id, ok: false, error: { name, message } });
    const p = msg.params;
    switch (msg.method) {
      case 'hello':
        return ok({});
      case 'runtime.sendMessage': {
        if (p.extensionId !== EXTENSION_ID) return fail('RuntimeLastError', NO_RECEIVER);
        if (!p.message || !p.message.message) return fail('RuntimeLastError', PORT_CLOSED);
        if (!p.message.message.url) return ok({ response: { installed: true } });
        const result = native.fetchResult(p.message.message.url);
        return result ? ok({ response: { data: result } }) : fail('RuntimeLastError', PORT_CLOSED);
      }
      case 'fs.showSaveFilePicker':
        native.picker = p;
        return native.pickerResult ? ok(native.pickerResult) : fail('AbortError', 'The user aborted a request.');
      case 'fs.createWritable':
      case 'download.begin': {
        const streamId = native.streams.size + 1;
        native.streams.set(streamId, []);
        native.opened = { method: msg.method, ...p };
        return ok({ streamId });
      }
      case 'stream.write':
        native.frames.push({ streamId: p.streamId, size: Buffer.from(p.data, 'base64').length, base64: true });
        native.streams.get(p.streamId).push(Buffer.from(p.data, 'base64'));
        return ok({});
      case 'stream.close':
        native.closed.push(p.streamId);
        return ok({ name: 'saved' });
      case 'stream.abort':
        native.aborted.push(p.streamId);
        return ok({});
      case 'share':
        native.shares.push(p);
        return ok({});
      default:
        return fail('NotSupportedError', 'Unsupported bridge method.');
    }
  };
  native.bytes = (streamId) => Buffer.concat(native.streams.get(streamId));
  return native;
}

function createPage({
  origin = 'https://disboxapp.github.io',
  binary = true,
  chunkSize = MIB,
  native = createNative(),
  topFrame = true,
  userActivation = true,
  preexisting = {},
} = {}) {
  const listeners = [];
  const port = {
    postMessage(data) {
      const payload = typeof data === 'string' ? data : data.slice(0); // copied, like IPC
      setImmediate(() => native.handle(payload, (reply) => setImmediate(() => {
        for (const listener of listeners) listener({ data: JSON.stringify(reply) });
      })));
    },
    addEventListener(type, listener) {
      if (type === 'message') listeners.push(listener);
    },
  };

  class SandboxURL extends URL {}
  class HTMLAnchorElement {
    constructor() { this.attributes = new Map(); this.href = ''; this.clicks = 0; }
    hasAttribute(name) { return this.attributes.has(name); }
    getAttribute(name) { return this.attributes.has(name) ? this.attributes.get(name) : null; }
    setAttribute(name, value) { this.attributes.set(name, String(value)); }
    get download() { return this.getAttribute('download') || ''; }
  }
  HTMLAnchorElement.prototype.click = function click() { this.clicks += 1; };

  const reported = [];
  const consoleErrors = [];
  const unrefTimeout = (fn, ms, ...args) => {
    const timer = setTimeout(fn, ms, ...args);
    timer.unref();
    return timer;
  };
  const context = vm.createContext({
    console: { log: console.log, warn: console.warn, error: (...args) => consoleErrors.push(args.map(String).join(' ')) },
    setTimeout: unrefTimeout,
    clearTimeout,
    URL: SandboxURL,
    Blob,
    TextEncoder,
    TextDecoder,
    WritableStream,
    DOMException,
    crypto: globalThis.crypto,
    btoa,
    atob,
    fetch: globalThis.fetch,
    reportError: (error) => reported.push(error),
    location: { href: `${origin}/web/` },
    document: { baseURI: `${origin}/web/` },
    navigator: { userActivation: { isActive: userActivation } },
    HTMLAnchorElement,
    addEventListener() {},
    __disboxNative: port,
    ...preexisting,
  });
  vm.runInContext(topFrame ? 'globalThis.top = globalThis;' : 'globalThis.top = {};', context);

  const config = { v: 1, origin: 'https://disboxapp.github.io', objectName: '__disboxNative', extensionId: EXTENSION_ID, binary, chunkSize };
  const script = SOURCE.replace(PLACEHOLDER, JSON.stringify(config));
  const run = (code) => vm.runInContext(code, context);
  run(script);
  run(LIVE_BUNDLE_CALLS);

  return {
    context,
    native,
    reported,
    consoleErrors,
    run,
    reinject: () => run(script),
    emit: (message) => { for (const listener of listeners) listener({ data: JSON.stringify(message) }); },
  };
}

const settle = () => new Promise((resolve) => setTimeout(resolve, 25));

async function until(condition, timeoutMs = 2000) {
  const start = Date.now();
  while (!condition()) {
    if (Date.now() - start > timeoutMs) throw new Error('timed out');
    await new Promise((resolve) => setTimeout(resolve, 5));
  }
}

// ----------------------------------------------------------------------------- extension

test('live ExtensionDialog probe sees the extension as installed', async () => {
  const page = createPage();
  let dialogShown = false;
  page.context.__probe(() => { dialogShown = true; });
  await settle();
  assert.equal(dialogShown, false);
  const probe = page.native.requests.find((r) => r.method === 'runtime.sendMessage');
  assert.deepEqual(probe.params, { extensionId: EXTENSION_ID, message: { message: {} } });
});

test('live fetchUrlFromExtension resolves to the bridge URL', async () => {
  const page = createPage();
  const url = 'https://cdn.discordapp.com/attachments/1/2/42_0?ex=1&is=2&hm=3';
  assert.equal(await page.context.__fetchUrlFromExtension(url), BRIDGE_URL);
  const request = page.native.requests.find((r) => r.method === 'runtime.sendMessage');
  assert.equal(request.params.message.message.url, url);
  assert.deepEqual(page.reported, []);
});

test('failed fetch resolves null (proxy fallback) and contains the page callback crash', async () => {
  const page = createPage();
  assert.equal(await page.context.__fetchUrlFromExtension('https://cdn.discordapp.com/fail'), null);
  await settle();
  // The page callback then reads t.data on undefined; Chrome reports that, it never breaks the bridge.
  assert.equal(page.reported.length, 1);
  assert.equal(page.reported[0].name, 'TypeError');
  assert.ok(page.consoleErrors.some((line) => line.includes(`Unchecked runtime.lastError: ${PORT_CLOSED}`)));
  // The bridge keeps working afterwards.
  assert.equal(await page.context.__fetchUrlFromExtension('https://cdn.discordapp.com/ok'), BRIDGE_URL);
});

test('lastError is visible only inside the callback', async () => {
  const page = createPage();
  page.run(`chrome.runtime.sendMessage("${'a'.repeat(32)}", { message: {} }, (response) => {
    globalThis.__seen = { response, error: chrome.runtime.lastError && chrome.runtime.lastError.message };
  });`);
  await settle();
  assert.deepEqual({ ...page.context.__seen }, { response: undefined, error: NO_RECEIVER });
  assert.equal(page.run('chrome.runtime.lastError'), undefined);
  assert.equal(page.consoleErrors.length, 0, 'checked lastError must not be logged');
});

test('sendMessage from a page requires an extension id', () => {
  const page = createPage();
  assert.throws(() => page.run('chrome.runtime.sendMessage({ message: {} })'), { name: 'TypeError' });
  assert.throws(() => page.run('chrome.runtime.sendMessage({ message: {} }, () => {})'), { name: 'TypeError' });
});

test('promise form resolves the response or rejects with lastError', async () => {
  const page = createPage();
  const response = await page.run(`chrome.runtime.sendMessage("${EXTENSION_ID}", { message: {} })`);
  assert.deepEqual({ ...response }, { installed: true });
  await assert.rejects(page.run(`chrome.runtime.sendMessage("${EXTENSION_ID}", {})`), { message: PORT_CLOSED });
});

test('nothing is installed outside the trusted origin or top frame', async () => {
  for (const options of [{ origin: 'https://disboxapp.github.io.evil.example' }, { origin: 'http://disboxapp.github.io' }, { topFrame: false }]) {
    const page = createPage(options);
    assert.equal(page.run('typeof chrome'), 'undefined', JSON.stringify(options));
    assert.equal(page.run('typeof showSaveFilePicker'), 'undefined');
    await settle();
    assert.equal(page.native.requests.length, 0);
  }
});

test('bridge channel is hidden, hello sent once, re-injection is a no-op', async () => {
  const page = createPage();
  assert.equal(page.run('typeof __disboxNative'), 'undefined');
  page.reinject();
  await settle();
  const hellos = page.native.requests.filter((r) => r.method === 'hello');
  assert.equal(hellos.length, 1);
  assert.match(hellos[0].doc, /^[0-9a-f-]{32,36}$/);
  assert.ok(page.native.requests.every((r) => r.doc === hellos[0].doc));
});

// ----------------------------------------------------------------------------- downloads

const PICK_AND_WRITE = (blobExpr) => `(async () => {
  // Same call shape as file-utils.js pickLocationAsWritable() + DisboxFileManager.downloadFile().
  const handle = await showSaveFilePicker({ suggestedName: 'movie.mkv', types: [{ description: '.mkv', accept: { 'video/x-matroska': ['.mkv'] } }] });
  const writer = (await handle.createWritable()).getWriter();
  await writer.write(${blobExpr});
  await writer.close();
  return handle.name;
})()`;

test('showSaveFilePicker streams a downloaded Blob in 1 MiB binary frames', async () => {
  const page = createPage();
  const bytes = randomBytes(2 * MIB + MIB / 2);
  page.context.__blob = new Blob([bytes]);
  assert.equal(await page.run(PICK_AND_WRITE('__blob')), 'picked.mkv');
  assert.deepEqual({ ...page.native.picker }, { suggestedName: 'movie.mkv', mimeType: 'video/x-matroska' });
  assert.deepEqual(page.native.frames.map((f) => f.size), [MIB, MIB, MIB / 2]);
  assert.ok(page.native.bytes(1).equals(bytes));
  assert.deepEqual(page.native.closed, [1]);
});

test('base64 fallback when the WebView cannot post ArrayBuffers', async () => {
  const page = createPage({ binary: false, chunkSize: 512 * 1024 });
  const bytes = randomBytes(1300 * 1024);
  page.context.__blob = new Blob([bytes]);
  await page.run(PICK_AND_WRITE('__blob'));
  assert.ok(page.native.frames.every((f) => f.base64));
  assert.deepEqual(page.native.frames.map((f) => f.size), [512 * 1024, 512 * 1024, 276 * 1024]);
  assert.ok(page.native.bytes(1).equals(bytes));
});

test('writes accept strings, typed arrays and write params; seek is refused', async () => {
  const page = createPage();
  await page.run(`(async () => {
    const stream = await (await showSaveFilePicker({ suggestedName: 'a.txt' })).createWritable();
    await stream.write('ab');
    await stream.write(new Uint8Array([99, 100]));
    await stream.write({ type: 'write', data: new TextEncoder().encode('e') });
    await stream.close();
  })()`);
  assert.equal(page.native.bytes(1).toString(), 'abcde');
  await assert.rejects(page.run(`(async () => {
    const stream = await (await showSaveFilePicker({ suggestedName: 'b.txt' })).createWritable();
    await stream.seek(10);
  })()`), { name: 'NotSupportedError' });
});

test('picker cancel rejects with AbortError and needs user activation', async () => {
  const cancelled = createPage();
  cancelled.native.pickerResult = null;
  await assert.rejects(cancelled.run(`showSaveFilePicker({ suggestedName: 'x.bin' })`), { name: 'AbortError' });

  const noGesture = createPage({ userActivation: false });
  await assert.rejects(noGesture.run(`showSaveFilePicker({ suggestedName: 'x.bin' })`), { name: 'SecurityError' });
  await settle();
  assert.equal(noGesture.native.requests.filter((r) => r.method === 'fs.showSaveFilePicker').length, 0);
});

test('blob <a download> is resolved by the shim and streamed to Downloads', async () => {
  const page = createPage();
  // Same pattern as the adapter fallback / MUI CSV export: detached anchor, immediate revoke.
  const url = page.run(`(() => {
    const blob = new Blob(['csv,data'], { type: 'text/csv' });
    const url = URL.createObjectURL(blob);
    const a = new HTMLAnchorElement();
    a.href = url;
    a.setAttribute('download', 'export.csv');
    a.click();
    URL.revokeObjectURL(url);
    return url;
  })()`);
  page.emit({ v: 1, event: 'download.requested', params: { url, mimeType: '', fileName: 'guessed.bin' } });
  await until(() => page.native.closed.length === 1);
  assert.deepEqual({ ...page.native.opened }, { method: 'download.begin', fileName: 'export.csv', mimeType: 'text/csv' });
  assert.equal(page.native.bytes(1).toString(), 'csv,data');
});

// ----------------------------------------------------------------------------- share

test('navigator.share forwards normalized data; invalid input is a TypeError', async () => {
  const page = createPage();
  const shareUrl = 'https://disboxapp.github.io/web/file/?name=a.png&size=3#eJzLKCkpKLbS1y8vL9fLTEnNTczJTMxLTc4vSgEAa6wJeA--';
  await page.run(`navigator.share({ title: 'a.png', url: ${JSON.stringify(shareUrl)} })`);
  assert.deepEqual({ ...page.native.shares[0] }, { title: 'a.png', url: shareUrl });
  await assert.rejects(page.run(`navigator.share({ url: 'javascript:alert(1)' })`), { name: 'TypeError' });
  await assert.rejects(page.run(`navigator.share({})`), { name: 'TypeError' });
  assert.equal(page.run(`navigator.canShare({ url: 'https://example.com' })`), true);
  assert.equal(page.run(`navigator.canShare({ files: [1] })`), false);
});

test('a native navigator.share is kept', () => {
  const nativeShare = () => 'native';
  const page = createPage({ preexisting: { navigator: { share: nativeShare, userActivation: { isActive: true } } } });
  assert.equal(page.context.navigator.share, nativeShare);
  assert.equal(page.run('typeof chrome.runtime.sendMessage'), 'function');
});

test("WebView's own showSaveFilePicker is replaced by the bridge picker", async () => {
  // Seen on WebView 157: the native picker exists but aborts unless the host handles MODE_SAVE.
  const nativePicker = async () => { throw new DOMException('The user aborted a request.', 'AbortError'); };
  const page = createPage({ preexisting: { showSaveFilePicker: nativePicker } });
  assert.notEqual(page.context.showSaveFilePicker, nativePicker);
  const bytes = randomBytes(1000);
  page.context.__blob = new Blob([bytes]);
  assert.equal(await page.run(PICK_AND_WRITE('__blob')), 'picked.mkv');
  assert.ok(page.native.bytes(1).equals(bytes));
});
