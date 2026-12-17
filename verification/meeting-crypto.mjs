import { createPrivateKey, createPublicKey, sign, verify } from 'node:crypto';

// Local pilot only. Never accept a key from a reader, QR or signed evidence.
function decode(text, limit) {
  if (typeof text !== 'string' || text.length > limit) throw Error();
  const bytes = Buffer.from(text, 'base64');
  if (bytes.toString('base64') !== text) throw Error();
  return bytes;
}

try {
  let input = '';
  for await (const chunk of process.stdin) {
    input += chunk;
    if (input.length > 3600000) throw Error();
  }
  const { operation, signer, anchor, payload, signature } = JSON.parse(input);
  let result;
  if (operation === 'verify') {
    const key = createPublicKey({ key: decode(anchor, 200), type: 'spki', format: 'der' });
    if (key.asymmetricKeyType !== 'ed25519' ||
        !verify(null, decode(payload, 8192), key, decode(signature, 88))) throw Error();
    result = 'verified';
  } else {
    const key = createPrivateKey({ key: decode(signer, 256), type: 'pkcs8', format: 'der' });
    if (key.asymmetricKeyType !== 'ed25519') throw Error();
    if (operation === 'sign') {
      result = sign(null, decode(payload, 3580000), key).toString('base64');
    } else if (operation === 'check') {
      const pub = createPublicKey({ key: decode(anchor, 200), type: 'spki', format: 'der' });
      if (pub.asymmetricKeyType !== 'ed25519' ||
          pub.export({type: 'spki', format: 'der'}).toString('base64') !== anchor ||
          pub.equals(createPublicKey(key))) throw Error();
      result = 'ok';
    } else throw Error();
  }
  process.stdout.write(result);
} catch { process.exitCode = 1; }
