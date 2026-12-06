// Compact text codec for descriptions and names (inside the base64 payload).
//
// Text is normalized (lowercase, ASCII, single spaces, max MAX_TEXT chars) and
// written as 5-bit symbols:
//   0        END
//   1        space (word separator after a literal word)
//   2..27    a..z
//   28 + 4b  digit 0-9, or one of . , - / & '
//   29 + 8b  dictionary phrase (a space after it is implicit)
//   30 + 7b  any other printable ASCII character
//   31       reserved
// "ice cream" -> 18 bits, "dinner at goa" -> 44 bits, "abc" -> 20 bits.
//
// Both sides store the *normalized* text, so sender and receiver hold identical data.

import type { BitReader, BitWriter } from './bits.ts';
import { DICTIONARY_INDEX, DICTIONARY_MAX_WORDS, DICTIONARY_V1 } from './dictionary.ts';

export const MAX_TEXT = 40;

const SYM_END = 0;
const SYM_SPACE = 1;
const SYM_LETTER0 = 2;
const SYM_SMALL = 28;
const SYM_DICT = 29;
const SYM_RAW = 30;

const SMALL_SET = '0123456789.,-/&\'';

export function normalizeText(input: string): string {
  const ascii = input
    .replace(/₹\s*/g, 'rs ')
    .replace(/[‘’`]/g, "'")
    .replace(/[–—]/g, '-')
    .normalize('NFKD')
    .replace(/[̀-ͯ]/g, '')
    .toLowerCase();
  let out = '';
  for (const c of ascii) {
    const code = c.charCodeAt(0);
    if (code >= 0x21 && code <= 0x7e) out += c;
    else if (/\s/.test(c)) out += ' ';
  }
  out = out.replace(/\s+/g, ' ').trim();
  if (out.length > MAX_TEXT) out = out.slice(0, MAX_TEXT).trim();
  return out;
}

type Token = { dict: number } | { literal: string };

function tokenize(text: string): Token[] {
  const words = text === '' ? [] : text.split(' ');
  const tokens: Token[] = [];
  let i = 0;
  while (i < words.length) {
    let matched = false;
    for (let n = Math.min(DICTIONARY_MAX_WORDS, words.length - i); n >= 1; n--) {
      const idx = DICTIONARY_INDEX.get(words.slice(i, i + n).join(' '));
      if (idx !== undefined) {
        tokens.push({ dict: idx });
        i += n;
        matched = true;
        break;
      }
    }
    if (!matched) tokens.push({ literal: words[i++]! });
  }
  return tokens;
}

/** Writes normalized text. Returns the normalized string that the receiver will decode. */
export function writeText(w: BitWriter, input: string): string {
  const text = normalizeText(input);
  const tokens = tokenize(text);
  tokens.forEach((tok, j) => {
    const prev = tokens[j - 1];
    if (prev && 'literal' in prev) w.writeBits(SYM_SPACE, 5);
    if ('dict' in tok) {
      w.writeBits(SYM_DICT, 5);
      w.writeBits(tok.dict, 8);
      return;
    }
    for (const c of tok.literal) {
      if (c >= 'a' && c <= 'z') {
        w.writeBits(SYM_LETTER0 + c.charCodeAt(0) - 97, 5);
      } else if (SMALL_SET.includes(c)) {
        w.writeBits(SYM_SMALL, 5);
        w.writeBits(SMALL_SET.indexOf(c), 4);
      } else {
        w.writeBits(SYM_RAW, 5);
        w.writeBits(c.charCodeAt(0), 7);
      }
    }
  });
  w.writeBits(SYM_END, 5);
  return text;
}

export function readText(r: BitReader): string {
  let out = '';
  let afterDict = false;
  for (;;) {
    const sym = r.readBits(5);
    if (sym === SYM_END) return out;
    if (sym === SYM_SPACE) {
      out += ' ';
      afterDict = false;
      continue;
    }
    if (afterDict) out += ' ';
    afterDict = false;
    if (sym >= SYM_LETTER0 && sym < SYM_SMALL) {
      out += String.fromCharCode(97 + sym - SYM_LETTER0);
    } else if (sym === SYM_SMALL) {
      const c = SMALL_SET[r.readBits(4)];
      if (c === undefined) throw new RangeError('bad small symbol');
      out += c;
    } else if (sym === SYM_DICT) {
      const phrase = DICTIONARY_V1[r.readBits(8)];
      if (phrase === undefined) throw new RangeError('unknown dictionary index');
      out += phrase;
      afterDict = true;
    } else if (sym === SYM_RAW) {
      out += String.fromCharCode(r.readBits(7));
    } else {
      throw new RangeError('reserved text symbol');
    }
    if (out.length > MAX_TEXT + 20) throw new RangeError('text too long');
  }
}
