// GSM 03.38 helpers. A single SMS holds 160 GSM-7 characters, but ONE character
// outside the GSM-7 set (₹, Hindi, emoji, smart quotes) switches the whole SMS
// to UCS-2 and the limit drops to 70. Every outgoing message must pass isSafeSms().

const GSM7_BASIC =
  '@£$¥èéùìòÇ\nØø\rÅåΔ_ΦΓΛΩΠΨΣΘΞ\u001bÆæßÉ !"#¤%&\'()*+,-./0123456789:;<=>?' +
  '¡ABCDEFGHIJKLMNOPQRSTUVWXYZÄÖÑÜ§¿abcdefghijklmnopqrstuvwxyzäöñüà';
const GSM7_EXTENSION = '\f^{}\\[~]|€'; // each costs 2 characters (escape + char)

const BASIC = new Set(GSM7_BASIC);
const EXTENSION = new Set(GSM7_EXTENSION);

// What we allow ourselves to put in human-readable text: plain ASCII that is in
// the GSM-7 basic table at the same code point. Avoids '@' (0x00 in GSM-7, eaten
// by some stacks) and every 2-character extension symbol.
const SAFE_TEXT = new Set(
  'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789 !"#%&\'()*+,-./:;<=>?',
);

/** Number of GSM-7 septets the text needs, or null if it forces UCS-2. */
export function gsm7Length(text: string): number | null {
  let n = 0;
  for (const c of text) {
    if (BASIC.has(c)) n += 1;
    else if (EXTENSION.has(c)) n += 2;
    else return null;
  }
  return n;
}

export const SMS_LIMIT = 160;

export function isSafeSms(text: string, limit = SMS_LIMIT): boolean {
  const len = gsm7Length(text);
  return len !== null && len <= limit;
}

/** Turn arbitrary user text into GSM-7-safe ASCII for the human-readable part. */
export function toSafeText(input: string): string {
  const replaced = input
    .replace(/₹\s*/g, 'Rs')
    .replace(/[‘’‚′`]/g, "'")
    .replace(/[“”„″]/g, '"')
    .replace(/[–—−]/g, '-')
    .replace(/…/g, '...')
    .normalize('NFKD')
    .replace(/[̀-ͯ]/g, '');
  let out = '';
  for (const c of replaced) {
    if (SAFE_TEXT.has(c)) out += c;
    else if (/\s/.test(c)) out += ' ';
  }
  return out.replace(/\s+/g, ' ').trim();
}
