// Builds app/src/main/assets/shield. Run: npm install && npm run build
import { build } from 'esbuild';
import { FiltersEngine } from '@ghostery/adblocker';
import { createHash } from 'node:crypto';
import fs from 'node:fs';
import { engineConfig } from './src/config.js';

const out = '../app/src/main/assets/shield/';
const lib = JSON.parse(fs.readFileSync('package.json')).dependencies['@ghostery/adblocker'];
const get = async (path, ref) => {
  const r = await fetch(`https://raw.githubusercontent.com/ghostery/adblocker/${ref}/packages/adblocker/assets/${path}`);
  if (!r.ok) throw new Error(`${r.status} ${path}`);
  return r.text();
};

// Only EasyList and EasyPrivacy ship inside the app (CC BY-SA 3.0). The rest is fetched by the phone.
const lists = [await get('easylist/easylist.txt', 'master'), await get('easylist/easyprivacy.txt', 'master')];
const base = FiltersEngine.parse(lists.join('\n'), engineConfig).serialize();
const resources = await get('ublock-origin/resources.json', 'v' + lib);
// Everything is here: only now may the old files go.
fs.rmSync(out, { recursive: true, force: true });
fs.mkdirSync(out, { recursive: true });
fs.writeFileSync(out + 'base.engine', base);

const define = {
  __BUILD__: JSON.stringify(lib + '-' + createHash('sha256').update(base).digest('hex').slice(0, 8)),
  __RESOURCES_SHA__: JSON.stringify(createHash('sha256').update(resources).digest('hex')),
};
for (const name of ['background', 'worker', 'content', 'media']) {
  const r = await build({ entryPoints: [`src/${name}.js`], bundle: true, minify: true, format: 'iife', target: 'firefox128', define, write: false, legalComments: 'none' });
  fs.writeFileSync(`${out}${name}.js`, r.outputFiles[0].text.replaceAll('__LIB__', lib));
}
fs.writeFileSync(out + 'manifest.json', JSON.stringify({
  manifest_version: 2,
  name: 'NODE Shield',
  version: fs.readFileSync('../version.txt', 'utf8').trim(),
  description: 'The ad and tracker blocker built into Neorbit.',
  browser_specific_settings: { gecko: { id: 'shield@nodedevelopment' } },
  permissions: ['webRequest', 'webRequestBlocking', 'tabs', 'http://*/*', 'https://*/*', 'nativeMessaging', 'nativeMessagingFromContent', 'geckoViewAddons', 'unlimitedStorage'],
  background: { scripts: ['background.js'] },
  content_scripts: [{ matches: ['http://*/*', 'https://*/*'], js: ['media.js', 'content.js'], run_at: 'document_start', all_frames: true, match_about_blank: true }],
}, null, 2));
fs.writeFileSync(out + 'NOTICE.txt', `NODE Shield uses:
- @ghostery/adblocker ${lib}, Mozilla Public License 2.0, https://github.com/ghostery/adblocker
- EasyList and EasyPrivacy, by The EasyList authors (https://easylist.to/), used under CC BY-SA 3.0. Converted to a binary form, otherwise unchanged.
The uBlock Origin filters are downloaded by the browser from their public address and are not part of this app.
`);
for (const f of fs.readdirSync(out)) console.log(f, fs.statSync(out + f).size);
