import { injectCosmetics } from '@ghostery/adblocker-webextension-cosmetics';

injectCosmetics(window, true);

// Lets the app know which of its tabs this page is in, for the number on the shield.
if (window === window.top) {
  browser.runtime.sendMessage({ action: 'whichTab' })
    .then((t) => t && browser.runtime.sendNativeMessage('node', { type: 'tab', tab: t.tab, count: t.count }))
    .catch(() => {});
}
