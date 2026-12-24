// NODE Shield: the ad and tracker blocker built into Neorbit.
import { WebExtensionBlocker } from '@ghostery/adblocker-webextension';

const APP = 'node';
const DAY = 24 * 60 * 60 * 1000;

let blocker = null;
let settings = { on: true, allow: [] };
let allow = new Set();
let port = null;
let source = 'bundled';
const tabs = new Map(); // tab id -> { host, count }
const changed = new Set();
let reportTimer = 0;

const hostOf = (url) => {
  try { return new URL(url).hostname.replace(/^www\./, ''); } catch { return ''; }
};
const tabOf = (id) => {
  let t = tabs.get(id);
  if (!t) tabs.set(id, (t = { host: '', count: 0 }));
  return t;
};
const active = (tabId) => settings.on && !allow.has(tabOf(tabId).host);

// ---------- the filters ----------

const db = () => new Promise((ok, no) => {
  const r = indexedDB.open('shield', 1);
  r.onupgradeneeded = () => r.result.createObjectStore('kv');
  r.onsuccess = () => ok(r.result);
  r.onerror = () => no(r.error);
});
const read = async (key) => {
  const d = await db();
  return new Promise((ok, no) => {
    const r = d.transaction('kv').objectStore('kv').get(key);
    r.onsuccess = () => ok(r.result);
    r.onerror = () => no(r.error);
  });
};
const write = async (key, value) => {
  const d = await db();
  return new Promise((ok, no) => {
    const t = d.transaction('kv', 'readwrite');
    t.objectStore('kv').put(value, key);
    t.oncomplete = () => ok();
    t.onerror = () => no(t.error);
  });
};

const ready = (async () => {
  try {
    const saved = await read('filters');
    if (saved?.build === __BUILD__) {
      blocker = WebExtensionBlocker.deserialize(new Uint8Array(saved.engine));
      source = 'updated';
    }
  } catch (e) { console.warn('saved filters unusable', String(e)); }
  if (!blocker) {
    const file = await fetch(browser.runtime.getURL('base.engine'));
    blocker = WebExtensionBlocker.deserialize(new Uint8Array(await file.arrayBuffer()));
  }
  tell({ type: 'ready', source });
})().catch((e) => console.error('NODE Shield could not start', String(e)));

let updating = false;
async function update() {
  if (updating || !settings.on) return;
  await ready;
  const saved = await read('filters').catch(() => null);
  if (saved?.build === __BUILD__ && Date.now() - saved.time < 3 * DAY) return;
  updating = true;
  // Reading the big lists takes a few seconds, so it happens in a worker and never holds up a page.
  const worker = new Worker('worker.js');
  const done = () => { worker.terminate(); updating = false; };
  worker.onerror = (e) => { console.warn('filter update failed', e.message); done(); };
  worker.onmessage = async ({ data }) => {
    try {
      if (data.error) throw new Error(data.error);
      const fresh = WebExtensionBlocker.deserialize(new Uint8Array(data.engine));
      await write('filters', { build: __BUILD__, time: Date.now(), engine: data.engine });
      blocker = fresh;
      source = 'updated';
      tell({ type: 'ready', source });
    } catch (e) { console.warn('filter update failed', String(e)); } finally { done(); }
  };
  worker.postMessage('update');
}
setTimeout(update, 15_000);
setInterval(update, 6 * 60 * 60 * 1000);

// ---------- requests ----------

function blocked(details) {
  const { tabId } = details;
  if (tabId < 0) return;
  // A page you just left can still send trackers. Those do not count for the new page.
  const from = details.frameAncestors?.length ? details.frameAncestors.at(-1).url : details.documentUrl || details.originUrl;
  if (from && hostOf(from) !== tabOf(tabId).host) return;
  tabOf(tabId).count++;
  changed.add(tabId);
  reportTimer ||= setTimeout(() => {
    reportTimer = 0;
    for (const id of changed) tell({ type: 'count', tab: id, count: tabOf(id).count });
    changed.clear();
  }, 700);
}

function beforeRequest(details) {
  if (details.type === 'main_frame') {
    tabs.set(details.tabId, { host: hostOf(details.url), count: 0 });
    changed.add(details.tabId);
    return {}; // pages you open yourself are never blocked
  }
  if (!active(details.tabId)) return {};
  const answer = blocker.onBeforeRequest(browser, details);
  if (answer.cancel || answer.redirectUrl) blocked(details);
  return answer;
}

const filter = { urls: ['http://*/*', 'https://*/*'] };
// The first pages after opening the app wait the few milliseconds until the filters are loaded.
browser.webRequest.onBeforeRequest.addListener(
  (d) => (blocker ? beforeRequest(d) : ready.then(() => (blocker ? beforeRequest(d) : {}))), filter, ['blocking'],
);
browser.webRequest.onHeadersReceived.addListener(
  (d) => (blocker && active(d.tabId) ? blocker.onHeadersReceived(browser, d) : {}), filter, ['blocking', 'responseHeaders'],
);
browser.tabs.onRemoved.addListener((id) => tabs.delete(id));

browser.runtime.onMessage.addListener((msg, sender) => {
  if (msg?.action === 'whichTab') {
    const t = tabOf(sender.tab.id);
    if (!t.host) t.host = hostOf(sender.tab.url || sender.url);
    return Promise.resolve({ tab: sender.tab.id, count: t.count });
  }
  if (msg?.action !== 'getCosmeticsFilters') return undefined;
  const off = { active: false, scripts: [], styles: '', extended: [] };
  return ready.then(() => {
    if (sender.frameId === 0) tell({ type: 'look', tab: sender.tab?.id, host: tabOf(sender.tab?.id).host, active: active(sender.tab?.id) });
    if (!blocker || !sender.tab || !active(sender.tab.id)) return off;
    return blocker.onRuntimeMessage(browser, msg, sender);
  });
});

// ---------- talking to the app ----------

function tell(message) {
  try { port?.postMessage(message); } catch { /* the app will reconnect */ }
}

function connect() {
  port = browser.runtime.connectNative(APP);
  port.onMessage.addListener((m) => {
    if (m.type === 'settings') {
      settings = { on: m.on !== false, allow: m.allow || [] };
      allow = new Set(settings.allow);
      browser.webRequest.handlerBehaviorChanged();
      tell({ type: 'applied', id: m.id, allow: settings.allow.join(), hosts: [...tabs].map(([id, t]) => id + ':' + t.host).join() });
    }
  });
  port.onDisconnect.addListener(() => { port = null; setTimeout(connect, 2000); });
  if (blocker) tell({ type: 'ready', source });
}
connect();
