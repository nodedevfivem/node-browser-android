// Downloads the newest filter lists and prepares them, away from everything else.
import { FiltersEngine } from '@ghostery/adblocker';
import { engineConfig } from './config.js';

const LISTS = 'https://raw.githubusercontent.com/ghostery/adblocker/master/packages/adblocker/assets/';
const names = [
  'easylist/easylist', 'easylist/easyprivacy',
  ...['filters', 'filters-2020', 'filters-2021', 'filters-2022', 'filters-2023', 'filters-2024', 'filters-2025', 'filters-2026',
    'badware', 'privacy', 'quick-fixes', 'resource-abuse', 'unbreak'].map((n) => 'ublock-origin/' + n),
];
// Small scripts that defuse ads inside pages. Pinned to one version and checked, because they run in web pages.
const RESOURCES = `https://raw.githubusercontent.com/ghostery/adblocker/v__LIB__/packages/adblocker/assets/ublock-origin/resources.json`;

async function text(url) {
  const r = await fetch(url, { cache: 'no-cache', credentials: 'omit' });
  if (!r.ok) throw new Error(`${r.status} for ${url}`);
  return r.text();
}

self.onmessage = async () => {
  try {
    const lists = [];
    for (const n of names) lists.push(await text(`${LISTS}${n}.txt`)); // one by one keeps memory low
    if (lists[0].length < 500_000 || !lists[0].startsWith('[Adblock')) throw new Error('unexpected list');
    const resources = await text(RESOURCES);
    const hash = [...new Uint8Array(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(resources)))].map((b) => b.toString(16).padStart(2, '0')).join('');
    const engine = FiltersEngine.parse(lists.join('\n'), engineConfig);
    if (hash === __RESOURCES_SHA__) engine.updateResources(resources, hash);
    const out = engine.serialize();
    const copy = out.slice().buffer;
    self.postMessage({ engine: copy }, [copy]);
  } catch (e) {
    self.postMessage({ error: String(e) });
  }
};
