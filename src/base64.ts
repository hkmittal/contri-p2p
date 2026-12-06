// Base64 over a *bit* stream (not bytes): ceil(bits / 6) characters, no padding.
// Alphabet is the standard one. '+' and '/' sit at the same code points in GSM-7
// and ASCII, unlike '-' / '_' (base64url), so no carrier/handset transcoding risk.

export const B64_ALPHABET = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
const LOOKUP = new Map([...B64_ALPHABET].map((c, i) => [c, i] as const));

export function bitsToB64(bits: readonly number[]): string {
  let out = '';
  for (let i = 0; i < bits.length; i += 6) {
    let v = 0;
    for (let j = 0; j < 6; j++) v = v * 2 + (bits[i + j] ?? 0);
    out += B64_ALPHABET[v];
  }
  return out;
}

export function b64ToBits(text: string): number[] {
  const out: number[] = [];
  for (const c of text) {
    const v = LOOKUP.get(c);
    if (v === undefined) throw new RangeError(`not a base64 character: ${JSON.stringify(c)}`);
    for (let j = 5; j >= 0; j--) out.push((v >> j) & 1);
  }
  return out;
}

/** Pad a bit stream with zeros to a whole number of base64 characters. */
export function padToChar(bits: readonly number[]): number[] {
  const out = bits.slice();
  while (out.length % 6 !== 0) out.push(0);
  return out;
}
