// Pairing and message authentication.
// Each person has an X25519 key pair. The first SMS to someone new carries a PAIR
// record with the public key; once both sides have each other's key they derive
// one key per direction, and every SMS carries a 32-bit truncated HMAC.
// Before pairing, a fixed public key is used: that only catches corruption,
// which is fine under the "everyone in the group is trusted" assumption.

import {
  createHash,
  createHmac,
  createPrivateKey,
  createPublicKey,
  diffieHellman,
  generateKeyPairSync,
  hkdfSync,
  type KeyObject,
} from 'node:crypto';

export const MAC_BITS = 32;
export const PUBLIC_MAC_KEY: Uint8Array = createHash('sha256').update('contri-sms-v1-public').digest();

export interface Identity {
  pub: Uint8Array;
  priv: KeyObject;
}

export interface DirectionalKeys {
  send: Uint8Array;
  recv: Uint8Array;
}

export function generateIdentity(): Identity {
  const { publicKey, privateKey } = generateKeyPairSync('x25519');
  return { pub: rawPublicKey(publicKey), priv: privateKey };
}

/** Deterministic identity from a 32-byte seed (tests and test vectors only). */
export function identityFromSeed(seed: Uint8Array): Identity {
  // PKCS#8 wrapper for a raw X25519 private key (RFC 8410).
  const der = Buffer.concat([Buffer.from('302e020100300506032b656e04220420', 'hex'), Buffer.from(seed)]);
  const priv = createPrivateKey({ key: der, format: 'der', type: 'pkcs8' });
  return { pub: rawPublicKey(createPublicKey(priv)), priv };
}

function rawPublicKey(key: KeyObject): Uint8Array {
  const jwk = key.export({ format: 'jwk' });
  return new Uint8Array(Buffer.from(jwk.x!, 'base64url'));
}

function publicKeyObject(raw: Uint8Array): KeyObject {
  return createPublicKey({
    key: { kty: 'OKP', crv: 'X25519', x: Buffer.from(raw).toString('base64url') },
    format: 'jwk',
  });
}

export function compareBytes(a: Uint8Array, b: Uint8Array): number {
  for (let i = 0; i < Math.min(a.length, b.length); i++) if (a[i] !== b[i]) return a[i]! - b[i]!;
  return a.length - b.length;
}

export function deriveKeys(me: Identity, peerPub: Uint8Array): DirectionalKeys {
  const shared = diffieHellman({ privateKey: me.priv, publicKey: publicKeyObject(peerPub) });
  const iAmLow = compareBytes(me.pub, peerPub) < 0;
  const [low, high] = iAmLow ? [me.pub, peerPub] : [peerPub, me.pub];
  const salt = Buffer.concat([low, high]);
  const lowToHigh = new Uint8Array(hkdfSync('sha256', shared, salt, 'contri-sms-v1 low->high', 32));
  const highToLow = new Uint8Array(hkdfSync('sha256', shared, salt, 'contri-sms-v1 high->low', 32));
  return iAmLow ? { send: lowToHigh, recv: highToLow } : { send: highToLow, recv: lowToHigh };
}

/** First MAC_BITS bits of HMAC-SHA256, as a number. */
export function mac32(key: Uint8Array, data: Uint8Array): number {
  return createHmac('sha256', key).update(data).digest().readUInt32BE(0);
}

export function hash16(data: string): number {
  return createHash('sha256').update(data).digest().readUInt16BE(0);
}
