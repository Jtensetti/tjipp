'use strict';

const key = location.hash.slice(1);
history.replaceState(null, '', '/');
const select = selector => document.querySelector(selector);
const statusText = select('#status'), start = select('#start'), stop = select('#stop');
const camera = select('#camera'), video = select('video'), qr = select('#qr');
const code = select('#code'), result = select('#result'), photo = select('img'), timer = select('#timer');
const invalid = 'Ingen säker kontroll kunde göras. Be om en ny QR-kod eller använd en fysisk id-handling.';
const pause = delay => new Promise(resolve => setTimeout(resolve, delay));
let current;

async function post(path, body, signal) {
  const response = await fetch(path, {
    method: 'POST', signal, cache: 'no-store', redirect: 'error',
    headers: { 'Content-Type': 'application/json', 'X-Reader-Key': key },
    body: JSON.stringify(body)
  });
  if (!response.ok) throw new Error();
  return response.json();
}

function stopCamera() {
  video.srcObject?.getTracks().forEach(track => track.stop());
  video.srcObject = null;
  video.hidden = true;
}

function clear(message) {
  const session = current;
  current = null;
  stopCamera();
  session?.controller.abort();
  clearInterval(session?.timer);
  if (session?.handle) post('/close', { handle: session.handle }).catch(() => {});
  if (session?.url) URL.revokeObjectURL(session.url);
  qr.value = code.textContent = timer.textContent = select('h2').textContent = '';
  photo.removeAttribute('src');
  result.hidden = stop.hidden = timer.hidden = code.hidden = true;
  start.hidden = false;
  statusText.textContent = message;
  qr.focus();
}

function begin() {
  start.hidden = true;
  stop.hidden = false;
  stop.textContent = 'Avbryt';
  stop.focus();
  current = { controller: new AbortController() };
  return current;
}

function countdown(session, expiresAt) {
  clearInterval(session.timer);
  function tick() {
    if (session !== current) return;
    const left = Math.ceil(expiresAt - Date.now() / 1000);
    if (left <= 0) return clear('Tiden har gått ut. Läs av en ny QR-kod.');
    timer.hidden = false;
    timer.textContent = 'Stängs om ' + left + ' s';
  }
  session.timer = setInterval(tick, 200);
  tick();
}

async function scan(session, value) {
  stopCamera();
  clearInterval(session.timer);
  timer.hidden = true;
  statusText.textContent = 'Kontaktar utfärdaren…';
  try {
    const { signal } = session.controller;
    const claim = await post('/claim', { qr: value }, signal);
    if (session !== current) return;
    session.handle = claim.handle;
    code.textContent = claim.code;
    code.hidden = false;
    statusText.textContent = 'Jämför koden med besökarens skärm innan besökaren godkänner. Avbryt om koderna skiljer sig.';
    countdown(session, claim.expiresAt);
    while (session === current) {
      await pause(2000);
      if (session !== current) return;
      const data = await post('/collect', { handle: session.handle }, signal);
      if (session !== current || data.waiting) continue;
      session.handle = null;
      code.hidden = true;
      countdown(session, data.expiresAt);
      if (session !== current) return;
      const bytes = Uint8Array.from(atob(data.portrait), c => c.charCodeAt(0));
      session.url = URL.createObjectURL(new Blob([bytes], { type: data.mimeType }));
      photo.src = session.url;
      await photo.decode();
      if (session !== current) return;
      if (Date.now() >= data.expiresAt * 1000 || document.hidden) return clear(invalid);
      select('h2').textContent = data.displayName;
      result.hidden = false;
      statusText.textContent = 'Utfärdarens signatur är verifierad. Jämför ansiktet nu.';
      stop.textContent = 'Stäng och rensa';
      return;
    }
  } catch {
    if (session === current) clear(invalid);
  }
}

select('form').addEventListener('submit', event => {
  event.preventDefault();
  if (current || start.hidden) return;
  const value = qr.value;
  qr.value = '';
  scan(begin(), value);
});

camera.addEventListener('click', async () => {
  if (current || start.hidden) return;
  const session = begin();
  try {
    const detector = new BarcodeDetector({ formats: ['qr_code'] });
    statusText.textContent = 'Håll en enda QR-kod framför kameran.';
    countdown(session, Date.now() / 1000 + 60);
    const stream = await navigator.mediaDevices.getUserMedia({ video: { facingMode: 'environment' } });
    if (current !== session) return stream.getTracks().forEach(track => track.stop());
    video.srcObject = stream;
    video.hidden = false;
    await video.play();
    while (current === session) {
      const codes = await detector.detect(video);
      if (current !== session) return;
      if (codes.length === 1) return scan(session, codes[0].rawValue);
      await pause(150);
    }
  } catch {
    if (current === session) clear('Kameran kunde inte användas. Anslut en extern QR-läsare.');
  }
});

stop.addEventListener('click', () => clear('Kontrollen är stängd. Läs av en ny QR-kod.'));
function hide() {
  if (current || qr.value) clear('Kontrollen avbröts när sidan doldes. Läs av en ny QR-kod.');
}
document.addEventListener('visibilitychange', () => { if (document.hidden) hide(); });
window.addEventListener('pagehide', hide);
if (/^[a-f0-9]{64}$/.test(key)) {
  start.hidden = false;
  qr.focus();
  if (!window.BarcodeDetector || !navigator.mediaDevices) {
    camera.hidden = true;
    statusText.textContent += ' Den här webbläsaren kräver en extern QR-läsare.';
  }
} else {
  statusText.textContent = 'Öppna hela startlänken från läsarens terminal.';
}
