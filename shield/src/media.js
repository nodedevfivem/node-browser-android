// "Keep playing in the background": some websites pause their own video as soon as they hear that the
// screen went off or another app is in front. While something with sound is playing, they do not hear it.
// The app itself stops the sound when this setting is off, so nothing needs to be asked here.
const players = new Set();
let kept = false; // the page still believes it is in front

const loud = (m) => !m.paused && !m.ended && !m.muted && m.volume > 0;
const playing = () => { for (const m of players) if (loud(m)) return true; return false; };
const note = (e) => { if (e.target instanceof HTMLMediaElement) players.add(e.target); };
for (const type of ['play', 'playing', 'volumechange']) document.addEventListener(type, note, true);
document.addEventListener('emptied', (e) => { if (!e.target.isConnected) players.delete(e.target); }, true);

const keep = () => kept || (document.hidden && playing());
const page = document.wrappedJSObject;
const answer = (name, fake) => Object.defineProperty(page, name, {
  configurable: true, enumerable: true, get: exportFunction(() => (keep() ? fake : document[name]), window),
});
answer('hidden', false);
answer('visibilityState', 'visible');

// First in line, before any listener of the page.
window.addEventListener('visibilitychange', (e) => {
  if (document.hidden) {
    if (!playing()) return;
    kept = true;
  } else if (kept) kept = false; // it never heard that it was gone, so it does not need to hear that it is back
  else return;
  e.stopImmediatePropagation();
}, true);
