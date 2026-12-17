import { createPublicKey, randomBytes, timingSafeEqual, verify } from 'node:crypto';
import { constants, openSync, fstatSync, closeSync, readFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { execFile } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { promisify } from 'node:util';

const seconds = () => Math.floor(Date.now() / 1000);
const randomId = () => randomBytes(32).toString('hex');
const hex = /^[0-9a-f]{64}$/;
function requireValid(value) {
  if (!value) throw new Error('Kontrollen misslyckades.');
}

function decode(value, maxLength) {
  requireValid(typeof value === 'string' && value.length && value.length <= 4 * Math.ceil(maxLength / 3));
  const result = Buffer.from(value, 'base64');
  requireValid(result.length <= maxLength && result.toString('base64') === value);
  return result;
}

export function configuration({ issuer, audience, secret, publicKey, jp2Python }) {
  const url = new URL(issuer);
  requireValid(url.protocol === 'https:' && url.origin === issuer && process.env.NODE_TLS_REJECT_UNAUTHORIZED !== '0');
  requireValid(typeof audience === 'string' && /^[a-z0-9][a-z0-9_-]{0,62}$/.test(audience));
  requireValid(typeof secret === 'string' && /^[A-Za-z0-9_-]{43,128}$/.test(secret));
  const der = decode(publicKey, 128);
  const key = createPublicKey({ key: der, type: 'spki', format: 'der' });
  requireValid(key.asymmetricKeyType === 'ed25519' && key.export({ type: 'spki', format: 'der' }).equals(der));
  if (jp2Python !== undefined) {
    requireValid(process.platform === 'linux' && process.arch === 'x64'
      && typeof jp2Python === 'string' && /^\/[^\0\n]*\/bin\/python3(?:\.12)?$/.test(jp2Python));
  }
  return { issuer, audience, secret, publicKey: key, jp2Python };
}

function checkPhotoDate(value, now) {
  requireValid(typeof value === 'string' && /^\d{4}-\d\d-\d\d$/.test(value));
  const photo = new Date(value + 'T00:00:00Z');
  requireValid(photo.toISOString().slice(0, 10) === value && photo.getTime() <= now * 1000);
  // A leap-day photograph reaches its fifth anniversary on 28 February.
  photo.setUTCFullYear(photo.getUTCFullYear() + 5);
  if (value.endsWith('-02-29')) photo.setUTCDate(0);
  requireValid(now * 1000 < photo.getTime() + 86_400_000);
}

// The issuer signs the original UTF-8 bytes. Never reserialize before verification.
export function verifyDelivery(response, session, config, now = seconds()) {
  requireValid(response.state === 'READY' && config.publicKey.asymmetricKeyType === 'ed25519');
  const bytes = decode(response.payload, 2_680_000);
  requireValid(verify(null, bytes, config.publicKey, decode(response.signature, 64)));
  const data = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(bytes));
  requireValid(data.type === 'tjipp-meeting-v1' && data.issuer === config.issuer && data.audience === config.audience);
  requireValid(data.id === session.id && data.nonce === session.nonce && data.code === session.code);
  requireValid(Number.isSafeInteger(data.issuedAt) && Number.isSafeInteger(data.expiresAt)
    && data.issuedAt <= now && now < data.expiresAt && data.expiresAt <= data.issuedAt + 30
    && data.expiresAt <= session.expiresAt);
  checkPhotoDate(data.photoDate, now);
  requireValid(typeof data.displayName === 'string' && /^[A-Z][A-Z ]{0,89}$/.test(data.displayName));
  const picture = decode(data.portrait, 2_000_000);
  const starts = prefix => picture.subarray(0, prefix.length).equals(prefix);
  requireValid((data.mimeType === 'image/jpeg' && starts(Buffer.from('ffd8ff', 'hex')))
    || (data.mimeType === 'image/jp2' && (starts(Buffer.from('0000000c6a5020200d0a870a', 'hex'))
        || starts(Buffer.from('ff4fff51', 'hex')))));
  const { displayName, portrait, mimeType, expiresAt } = data;
  return { displayName, portrait, mimeType, expiresAt };
}

async function readJson(stream, maxLength) {
  let total = 0;
  const chunks = [];
  for await (const chunk of stream) {
    total += chunk.length;
    requireValid(total <= maxLength);
    chunks.push(chunk);
  }
  return JSON.parse(Buffer.concat(chunks).toString('utf8'));
}

async function issuerRequest(config, action, { id, nonce }) {
  const response = await fetch(config.issuer + '/meeting/' + action, {
    method: 'POST', redirect: 'error', signal: AbortSignal.timeout(8000),
    headers: { Authorization: 'Bearer ' + config.secret, Origin: config.issuer, 'Content-Type': 'application/json' },
    body: JSON.stringify({ id, nonce })
  });
  requireValid(response.status === 200 && response.headers.get('content-type')?.split(';')[0] === 'application/json');
  return readJson(response.body, action === 'claim' ? 1024 : 3_580_000);
}

// Only verified original bytes enter the local renderer. Never forward a token,
// name, issuer configuration or the parent process's environment.
async function renderPng(python, portrait) {
  const command = promisify(execFile)(python,
    ['-I', '-B', fileURLToPath(new URL('./render_jp2.py', import.meta.url))], {
      encoding: 'buffer', timeout: 8000, killSignal: 'SIGKILL', maxBuffer: 25_000_000,
      env: { PATH: '/usr/bin:/bin', LANG: 'C.UTF-8', OPENBLAS_NUM_THREADS: '1', OMP_NUM_THREADS: '1' }
    });
  const input = command.child.stdin;
  input?.on('error', () => command.child.kill('SIGKILL'));
  input?.end(decode(portrait, 2_000_000));
  const { stdout } = await command;
  const width = stdout.readUInt32BE(16), height = stdout.readUInt32BE(20);
  requireValid(stdout.subarray(0, 16).equals(Buffer.from('89504e470d0a1a0a0000000d49484452', 'hex'))
    && width > 0 && height > 0 && width <= 4096 && height <= 4096 && width * height <= 8_000_000
    && stdout.subarray(-12).equals(Buffer.from('0000000049454e44ae426082', 'hex')));
  return stdout.toString('base64');
}

// Only the tab that started a check can retrieve its result. No persistent sessions.
export function newReader(config, send = issuerRequest, render = renderPng) {
  let current;
  return async function handle(path, body) {
    if (path === '/claim') {
      requireValid(typeof body.qr === 'string' && /^tjipp:meeting:v1:[0-9a-f]{64}$/.test(body.qr));
      const session = { id: body.qr.slice(-64), nonce: randomId(), handle: randomId() };
      current = session;
      const started = seconds();
      const { code, expiresAt } = await send(config, 'claim', session);
      requireValid(session === current && typeof code === 'string' && /^\d{6}$/.test(code)
        && Number.isSafeInteger(expiresAt) && expiresAt > seconds() && expiresAt <= started + 90);
      Object.assign(session, { code, expiresAt });
      setTimeout(() => { if (session === current) current = null; }, 91_000).unref();
      return { handle: session.handle, code, expiresAt };
    }
    const session = current;
    requireValid(session && session.handle === body.handle && seconds() < session.expiresAt);
    if (path === '/close') {
      current = null;
      return {};
    }
    requireValid(path === '/collect' && !session.busy);
    session.busy = true;
    try {
      const result = await send(config, 'collect', session);
      requireValid(session === current && seconds() < session.expiresAt);
      if (result.state === 'PENDING') {
        session.busy = false;
        return { waiting: true };
      }
      const verified = verifyDelivery(result, session, config);
      if (verified.mimeType !== 'image/jp2' || !config.jp2Python) return verified;
      const portrait = await render(config.jp2Python, verified.portrait);
      requireValid(session === current && seconds() < verified.expiresAt);
      return { ...verified, portrait, mimeType: 'image/png' };
    } finally {
      if (session === current && session.busy) current = null;
    }
  };
}

const files = new Map([
  ['/', ['text/html', 'index.html']],
  ['/app.js', ['text/javascript', 'app.js']],
  ['/style.css', ['text/css', 'style.css']]
].map(([path, [type, name]]) => [path, [type, readFileSync(new URL(name, import.meta.url))]]));

export function localServer(handle, token) {
  const server = createServer({ requestTimeout: 5000, headersTimeout: 5000 }, async (request, response) => {
    response.setHeader('Cache-Control', 'no-store');
    response.setHeader('Referrer-Policy', 'no-referrer');
    response.setHeader('X-Content-Type-Options', 'nosniff');
    response.setHeader('Cross-Origin-Resource-Policy', 'same-origin');
    response.setHeader('Permissions-Policy', 'camera=(self), microphone=(), geolocation=()');
    response.setHeader('Content-Security-Policy', "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; media-src 'self' blob:; img-src blob:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'");
    try {
      const host = '127.0.0.1:' + server.address().port;
      requireValid(request.headers.host === host);
      if (request.method === 'GET' && files.has(request.url)) {
        const [type, file] = files.get(request.url);
        response.setHeader('Content-Type', type + '; charset=utf-8');
        return response.end(file);
      }
      const key = request.headers['x-reader-key'];
      requireValid(request.method === 'POST' && request.headers.origin === 'http://' + host
        && request.headers['content-type'] === 'application/json' && typeof key === 'string' && hex.test(key)
        && timingSafeEqual(Buffer.from(key), Buffer.from(token)));
      const result = await handle(request.url, await readJson(request, 512));
      response.setHeader('Content-Type', 'application/json');
      response.end(JSON.stringify(result));
    } catch {
      response.writeHead(403).end();
    }
  });
  return server;
}

if (import.meta.main) {
  try {
    const fd = openSync(process.argv[2], constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
    const info = fstatSync(fd);
    requireValid(info.isFile() && info.size <= 4096 && (info.mode & 0o077) === 0);
    const config = configuration(JSON.parse(readFileSync(fd, 'utf8')));
    closeSync(fd);
    const token = randomId();
    const server = localServer(newReader(config), token);
    server.listen(0, '127.0.0.1', () => {
      console.log('Öppna i ett privat fönster på denna dator. Håll startlänken hemlig.');
      console.log('http://127.0.0.1:' + server.address().port + '/#' + token);
    });
  } catch {
    console.error('Kunde inte starta läsaren. Kontrollera inställningarna och filbehörigheten.');
    process.exitCode = 1;
  }
}
