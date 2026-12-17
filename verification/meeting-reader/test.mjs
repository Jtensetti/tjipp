import { test } from 'node:test';
import assert from 'node:assert/strict';
import { generateKeyPairSync, sign, randomBytes } from 'node:crypto';
import { once } from 'node:events';
import { configuration, verifyDelivery, newReader, localServer } from './reader.mjs';

const key = generateKeyPairSync('ed25519');
const settings = {
  issuer: 'https://issuer.example', audience: 'test-counter', secret: randomBytes(32).toString('base64url'),
  publicKey: key.publicKey.export({ type: 'spki', format: 'der' }).toString('base64')
};
const config = configuration(settings);
const now = Date.parse('2026-12-15T12:00Z') / 1000;
const session = { id: 'a'.repeat(64), nonce: 'b'.repeat(64), code: '030710', expiresAt: now + 90 };
const qr = 'tjipp:meeting:v1:' + session.id;
const portrait = Buffer.from('ffd8ffe0ffd9', 'hex').toString('base64'); // Synthetic marker bytes only.
const payload = {
  type: 'tjipp-meeting-v1', issuer: config.issuer, audience: config.audience,
  id: session.id, nonce: session.nonce, code: session.code, issuedAt: now, expiresAt: now + 30,
  displayName: 'TEST PERSON', photoDate: '2021-12-15', mimeType: 'image/jpeg', portrait
};
function delivery(overrides = {}, signingKey = key.privateKey) {
  const bytes = Buffer.from(JSON.stringify({ ...payload, ...overrides }));
  return { state: 'READY', payload: bytes.toString('base64'), signature: sign(null, bytes, signingKey).toString('base64') };
}

test('accepts a pinned Ed25519 key and a fixed HTTPS origin only', () => {
  for (const issuer of ['http://issuer.example', 'https://user@issuer.example', 'https://issuer.example/path']) {
    assert.throws(() => configuration({ ...settings, issuer }));
  }
  const ec = generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
  assert.throws(() => configuration({ ...settings, publicKey: ec.publicKey.export({ type: 'spki', format: 'der' }).toString('base64') }));
  assert.throws(() => configuration({ ...settings, secret: 'short' }));
});

test('verifies raw bytes and returns only data required for comparison', () => {
  assert.deepEqual(verifyDelivery(delivery(), session, config, now), {
    displayName: payload.displayName, portrait, mimeType: 'image/jpeg', expiresAt: now + 30
  });
  const image = Buffer.from('0000000c6a5020200d0a870a', 'hex').toString('base64');
  assert.equal(verifyDelivery(delivery({ portrait: image, mimeType: 'image/jp2' }), session, config, now).portrait, image);
  const tampered = delivery({ displayName: 'OTHER PERSON' });
  tampered.signature = delivery().signature;
  assert.throws(() => verifyDelivery(tampered, session, config, now));
  assert.throws(() => verifyDelivery(delivery({}, generateKeyPairSync('ed25519').privateKey), session, config, now));
});

test('rejects binding, lifetime, date, encoding and image failures even when signed', () => {
  for (const override of [
    { type: 'login' }, { issuer: 'https://untrusted.example' }, { audience: 'other' },
    { id: 'c'.repeat(64) }, { nonce: 'd'.repeat(64) }, { code: '999999' },
    { issuedAt: now + 1 }, { expiresAt: now }, { expiresAt: now + 31 }, { expiresAt: now + 0.1 },
    { photoDate: '2021-12-14' }, { photoDate: '2026-12-16' }, { photoDate: '2026-02-29' },
    { photoDate: undefined }, { portrait: portrait + '=' }, { mimeType: 'image/png' },
    { mimeType: 'image/jp2' }, { displayName: 'TEST\u202ePERSON' }
  ]) assert.throws(() => verifyDelivery(delivery(override), session, config, now));
  assert.throws(() => verifyDelivery(delivery(), { ...session, expiresAt: now + 29 }, config, now));
});

test('leap-day fifth anniversary ends on 28 February UTC', () => {
  for (const day of ['2029-02-28', '2029-03-01']) {
    const t = Date.parse(day + 'T12:00Z') / 1000;
    const run = () => verifyDelivery(delivery({ photoDate: '2024-02-29', issuedAt: t, expiresAt: t + 15 }),
      { ...session, expiresAt: t + 30 }, config, t);
    if (day === '2029-02-28') assert.equal(run().portrait, portrait);
    else assert.throws(run);
  }
});

test('QR, browser handle, nonce, concurrent collection, cancellation and replay', async () => {
  const calls = [];
  let release;
  const reader = newReader(config, async (_, action, { id, nonce }) => {
    calls.push({ action, id, nonce });
    const issuedAt = Math.floor(Date.now() / 1000);
    if (action === 'claim') return { code: session.code, expiresAt: issuedAt + 90 };
    if (calls.length === 2) return { state: 'PENDING' };
    await new Promise(resolve => { release = resolve; });
    return delivery({ id, nonce, issuedAt, expiresAt: issuedAt + 20, photoDate: new Date().toISOString().slice(0, 10) });
  });
  await assert.rejects(reader('/claim', { qr: 'https://issuer.example/' + session.id }));
  assert.equal(calls.length, 0);
  const first = await reader('/claim', { qr });
  assert.match(calls[0].nonce, /^[0-9a-f]{64}$/);
  assert.equal(calls[0].id, session.id);
  await assert.rejects(reader('/collect', { handle: session.id }));
  assert.deepEqual(await reader('/collect', first), { waiting: true });
  const pending = reader('/collect', first);
  await assert.rejects(reader('/collect', first));
  release();
  assert.equal((await pending).portrait, portrait);
  await assert.rejects(reader('/collect', first));
  const second = await reader('/claim', { qr });
  assert.notEqual(calls.at(-1).nonce, calls[0].nonce);
  const aborted = reader('/collect', second);
  await reader('/close', second);
  release();
  await assert.rejects(aborted);
});

test('loopback rejects foreign origins, missing capability and query strings; never caches', async t => {
  const token = randomBytes(32).toString('hex');
  let calls = 0;
  const server = localServer(async () => { calls++; return { waiting: true }; }, token);
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  t.after(() => server.close());
  const origin = 'http://127.0.0.1:' + server.address().port;
  const get = await fetch(origin);
  assert.equal(get.headers.get('cache-control'), 'no-store');
  assert.equal((await get.text()).includes(token), false);
  assert.equal((await fetch(origin + '/?x')).status, 403);
  const post = headers => fetch(origin + '/claim', {
    method: 'POST', headers: { 'Content-Type': 'application/json', Origin: origin, 'X-Reader-Key': token, ...headers },
    body: JSON.stringify({ qr })
  });
  assert.equal((await post({ Origin: 'https://other.example' })).status, 403);
  assert.equal((await post({ 'X-Reader-Key': '' })).status, 403);
  assert.equal((await post({})).status, 200);
  assert.equal(calls, 1);
});

test('JP2 display conversion requires opt-in and follows signature verification', async () => {
  const image = Buffer.from('0000000c6a5020200d0a870a', 'hex').toString('base64');
  const response = async (_, action, { id, nonce }) => {
    const issuedAt = Math.floor(Date.now() / 1000);
    if (action === 'claim') return { code: session.code, expiresAt: issuedAt + 90 };
    return delivery({ id, nonce, issuedAt, expiresAt: issuedAt + 20, photoDate: new Date().toISOString().slice(0, 10),
      portrait: image, mimeType: 'image/jp2' });
  };
  const check = async reader => reader('/collect', await reader('/claim', { qr }));
  const withWorker = { ...config, jp2Python: '/private/bin/python3' };
  const native = await check(newReader(config, response, () => assert.fail()));
  assert.equal(native.mimeType, 'image/jp2');
  assert.equal(native.portrait, image);
  let renders = 0;
  const render = async (path, raw) => {
    renders++;
    assert.equal(path, withWorker.jp2Python);
    assert.equal(raw, image);
    return 'synthetic';
  };
  const png = await check(newReader(withWorker, response, render));
  assert.equal(png.mimeType, 'image/png');
  assert.equal(png.portrait, 'synthetic');
  const invalid = async (...args) => ({ ...await response(...args), signature: '' });
  await assert.rejects(check(newReader(withWorker, invalid, render)));
  assert.equal(renders, 1);
  await assert.rejects(check(newReader({ ...config, jp2Python: '/no-such-directory/bin/python3' }, response)));
  await assert.rejects(check(newReader(withWorker, response, async () => { throw Error('timeout'); })));
  assert.throws(() => configuration({ ...settings, jp2Python: 'python3' }));
  assert.throws(() => configuration({ ...settings, jp2Python: null }));
});

test('closing a tab during local JP2 rendering discards the result', async () => {
  const render = Promise.withResolvers();
  const started = Promise.withResolvers();
  const reader = newReader({ ...config, jp2Python: '/private/bin/python3' }, async (_, action, { id, nonce }) => {
    const issuedAt = Math.floor(Date.now() / 1000);
    if (action === 'claim') return { code: session.code, expiresAt: issuedAt + 90 };
    return delivery({ id, nonce, issuedAt, expiresAt: issuedAt + 20, photoDate: new Date().toISOString().slice(0, 10),
      portrait: Buffer.from('ff4fff51', 'hex').toString('base64'), mimeType: 'image/jp2' });
  }, () => { started.resolve(); return render.promise; });
  const claim = await reader('/claim', { qr });
  const pending = reader('/collect', claim);
  await started.promise;
  await reader('/close', claim);
  render.resolve('synthetic');
  await assert.rejects(pending);
});
