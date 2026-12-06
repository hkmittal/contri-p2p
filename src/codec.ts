// Contri SMS wire format, version 1.
//
//   [human-readable text ' ']  '#C'  '1'  BASE64( MAC:32 | HEADER | RECORDS... | zero pad )
//
// - The version character sits OUTSIDE the base64 blob, so a later version can
//   change everything after it (alphabet, header, records) without ambiguity.
// - HEADER: keyed:1, day mod 1024:10, record count: varuint(3).
// - MAC: HMAC-SHA256 truncated to 32 bits over version char + padded content bits.
// - The whole SMS must stay within 160 GSM-7 characters (see gsm7.ts).

import { b64ToBits, bitsToB64, padToChar } from './base64.ts';
import { BitReader, BitWriter, bitsToBytes } from './bits.ts';
import { MAC_BITS, mac32 } from './crypto.ts';
import { CURRENCIES_V1, CURRENCY_INDEX } from './dictionary.ts';
import { gsm7Length, toSafeText } from './gsm7.ts';
import { readText, writeText } from './text.ts';
import { RecordType, type Kind, type WireRecord } from './types.ts';

export const MARKER = '#C';
export const VERSION_CHAR = '1';
const DAY_BITS = 10;
const DAY_WINDOW = 2 ** DAY_BITS; // 1024 days: about 2.8 years
const MESSAGE_RE = /#C([0-9A-Za-z])([A-Za-z0-9+/]+)\s*$/;

const DAY_EPOCH_UTC = Date.UTC(2026, 0, 1);

/** Day number since 2026-01-01 in the given timezone (default IST). */
export function dayNumber(date: Date, tzOffsetMinutes = 330): number {
  return Math.floor((date.getTime() + tzOffsetMinutes * 60_000 - DAY_EPOCH_UTC) / 86_400_000);
}

/** Recover the full day number from its low 10 bits: the latest day <= today+1 with that remainder. */
export function resolveDay(dayMod: number, today: number): number {
  const upper = today + 1;
  return upper - ((((upper - dayMod) % DAY_WINDOW) + DAY_WINDOW) % DAY_WINDOW);
}

export interface Message {
  /** true when the MAC uses the pairwise key, false for the public (pre-pairing) key. */
  keyed: boolean;
  /** Absolute day number (dayNumber()) of sending. */
  day: number;
  records: WireRecord[];
  /** Optional human-readable prefix; sanitized to GSM-7-safe ASCII. */
  human?: string;
}

// ---------- record writers ----------

interface SeqContext {
  last?: number;
}

function writeSeq(w: BitWriter, seq: number, ctx: SeqContext): void {
  if (ctx.last !== undefined && seq === ctx.last + 1) {
    w.writeBool(true);
  } else {
    w.writeBool(false);
    w.writeLenUint(seq, 5);
  }
  ctx.last = seq;
}

function readSeq(r: BitReader, ctx: SeqContext): number {
  let seq: number;
  if (r.readBool()) {
    if (ctx.last === undefined) throw new RangeError('implicit seq without a previous proposal');
    seq = ctx.last + 1;
  } else {
    seq = r.readLenUint(5);
  }
  ctx.last = seq;
  return seq;
}

/** Amounts in minor units. Multiples of 100 (whole rupees) are sent divided by 100. */
function writeAmount(w: BitWriter, minor: number): void {
  const whole = minor > 0 && minor % 100 === 0;
  w.writeBool(whole);
  w.writeLenUint(whole ? minor / 100 : minor, 5);
}

function readAmount(r: BitReader): number {
  const whole = r.readBool();
  const v = r.readLenUint(5);
  return whole ? v * 100 : v;
}

function writeRecord(w: BitWriter, rec: WireRecord, ctx: SeqContext): void {
  switch (rec.t) {
    case 'pair':
      if (rec.pub.length !== 32) throw new RangeError('pair key must be 32 bytes');
      w.writeBits(RecordType.PAIR, 4);
      w.writeBytes(rec.pub);
      rec.name = writeText(w, rec.name);
      return;
    case 'entry': {
      w.writeBits(RecordType.ENTRY, 4);
      writeSeq(w, rec.seq, ctx);
      w.writeBits(rec.kind, 2);
      w.writeVarUint(rec.dayDelta, 2);
      writeAmount(w, rec.amount);
      const currency = rec.currency && rec.currency !== 'INR' ? rec.currency : undefined;
      w.writeBool(rec.total !== undefined);
      w.writeBool(currency !== undefined);
      w.writeBool(rec.group !== undefined);
      if (rec.total !== undefined) writeAmount(w, rec.total);
      if (currency !== undefined) {
        const idx = CURRENCY_INDEX.get(currency);
        if (idx === undefined) throw new RangeError(`currency ${currency} not in v1 table`);
        w.writeBits(idx, 8);
      }
      if (rec.group !== undefined) w.writeLenUint(rec.group, 5);
      rec.desc = writeText(w, rec.desc);
      return;
    }
    case 'edit':
      w.writeBits(RecordType.EDIT, 4);
      writeSeq(w, rec.seq, ctx);
      w.writeBool(rec.targetBySender);
      w.writeLenUint(rec.targetSeq, 5);
      w.writeBool(rec.kind !== undefined);
      w.writeBool(rec.dayDelta !== undefined);
      w.writeBool(rec.amount !== undefined);
      w.writeBool(rec.desc !== undefined);
      if (rec.kind !== undefined) w.writeBits(rec.kind, 2);
      if (rec.dayDelta !== undefined) w.writeVarUint(rec.dayDelta, 2);
      if (rec.amount !== undefined) writeAmount(w, rec.amount);
      if (rec.desc !== undefined) rec.desc = writeText(w, rec.desc);
      return;
    case 'delete':
      w.writeBits(RecordType.DELETE, 4);
      writeSeq(w, rec.seq, ctx);
      w.writeBool(rec.targetBySender);
      w.writeLenUint(rec.targetSeq, 5);
      return;
    case 'ack':
      if (rec.count < 1) throw new RangeError('ack count must be >= 1');
      w.writeBits(RecordType.ACK, 4);
      w.writeLenUint(rec.from, 5);
      w.writeLenUint(rec.count - 1, 5);
      return;
    case 'reject':
      w.writeBits(RecordType.REJECT, 4);
      w.writeLenUint(rec.seq, 5);
      w.writeBits(rec.reason, 3);
      return;
    case 'sync':
      w.writeBits(RecordType.SYNC, 4);
      w.writeLenUint(rec.sentCount, 5);
      w.writeLenUint(rec.recvContig, 5);
      w.writeBits(rec.hash, 16);
      w.writeBool(rec.wantDecisions);
      return;
    case 'resend':
      if (rec.count < 1) throw new RangeError('resend count must be >= 1');
      w.writeBits(RecordType.RESEND, 4);
      w.writeLenUint(rec.from, 5);
      w.writeLenUint(rec.count - 1, 5);
      return;
    case 'group':
      w.writeBits(RecordType.GROUP, 4);
      w.writeLenUint(rec.id, 5);
      rec.name = writeText(w, rec.name);
      return;
    case 'ext':
      if (rec.type < 12 || rec.type > 15) throw new RangeError('extension type must be 12..15');
      w.writeBits(rec.type, 4);
      w.writeVarUint(rec.bits.length, 6);
      w.writeAll(rec.bits);
      return;
  }
}

function readRecord(r: BitReader, ctx: SeqContext): WireRecord | null {
  const type = r.readBits(4);
  switch (type) {
    case RecordType.PAIR: {
      const pub = r.readBytes(32);
      return { t: 'pair', pub, name: readText(r) };
    }
    case RecordType.ENTRY: {
      const seq = readSeq(r, ctx);
      const kind = r.readBits(2) as Kind;
      const dayDelta = r.readVarUint(2);
      const amount = readAmount(r);
      const hasTotal = r.readBool();
      const hasCurrency = r.readBool();
      const hasGroup = r.readBool();
      const rec: WireRecord = { t: 'entry', seq, kind, dayDelta, amount, desc: '' };
      if (hasTotal) rec.total = readAmount(r);
      if (hasCurrency) {
        const c = CURRENCIES_V1[r.readBits(8)];
        if (c === undefined) throw new RangeError('unknown currency index');
        rec.currency = c;
      }
      if (hasGroup) rec.group = r.readLenUint(5);
      rec.desc = readText(r);
      return rec;
    }
    case RecordType.EDIT: {
      const seq = readSeq(r, ctx);
      const targetBySender = r.readBool();
      const targetSeq = r.readLenUint(5);
      const [hasKind, hasDay, hasAmount, hasDesc] = [r.readBool(), r.readBool(), r.readBool(), r.readBool()];
      const rec: WireRecord = { t: 'edit', seq, targetBySender, targetSeq };
      if (hasKind) rec.kind = r.readBits(2) as Kind;
      if (hasDay) rec.dayDelta = r.readVarUint(2);
      if (hasAmount) rec.amount = readAmount(r);
      if (hasDesc) rec.desc = readText(r);
      return rec;
    }
    case RecordType.DELETE: {
      const seq = readSeq(r, ctx);
      return { t: 'delete', seq, targetBySender: r.readBool(), targetSeq: r.readLenUint(5) };
    }
    case RecordType.ACK:
      return { t: 'ack', from: r.readLenUint(5), count: r.readLenUint(5) + 1 };
    case RecordType.REJECT:
      return { t: 'reject', seq: r.readLenUint(5), reason: r.readBits(3) };
    case RecordType.SYNC:
      return {
        t: 'sync',
        sentCount: r.readLenUint(5),
        recvContig: r.readLenUint(5),
        hash: r.readBits(16),
        wantDecisions: r.readBool(),
      };
    case RecordType.RESEND:
      return { t: 'resend', from: r.readLenUint(5), count: r.readLenUint(5) + 1 };
    case RecordType.GROUP: {
      const id = r.readLenUint(5);
      return { t: 'group', id, name: readText(r) };
    }
    default:
      if (type >= 12) {
        const len = r.readVarUint(6);
        return { t: 'ext', type, bits: r.slice(len) };
      }
      throw new RangeError(`reserved record type ${type}`);
  }
}

// ---------- message level ----------

function contentBits(msg: Message): number[] {
  const w = new BitWriter();
  w.writeBool(msg.keyed);
  w.writeBits(((msg.day % DAY_WINDOW) + DAY_WINDOW) % DAY_WINDOW, DAY_BITS);
  w.writeVarUint(msg.records.length, 3);
  const ctx: SeqContext = {};
  for (const rec of msg.records) writeRecord(w, rec, ctx);
  // pad so that MAC + content is a whole number of base64 characters
  const bits = w.toBits();
  while ((MAC_BITS + bits.length) % 6 !== 0) bits.push(0);
  return bits;
}

function macInput(versionChar: string, content: readonly number[]): Uint8Array {
  const body = bitsToBytes(content);
  const out = new Uint8Array(body.length + 3);
  out[0] = versionChar.charCodeAt(0);
  out.set(body, 1);
  out[body.length + 1] = content.length >> 8;
  out[body.length + 2] = content.length & 0xff;
  return out;
}

/** Encodes a message. Records are normalized in place (descriptions, names). */
export function encodeMessage(msg: Message, key: Uint8Array): string {
  const content = contentBits(msg);
  const w = new BitWriter();
  w.writeBits(mac32(key, macInput(VERSION_CHAR, content)), MAC_BITS);
  w.writeAll(content);
  const payload = MARKER + VERSION_CHAR + bitsToB64(padToChar(w.toBits()));
  const human = msg.human ? toSafeText(msg.human) : '';
  return human ? `${human} ${payload}` : payload;
}

/** Length of just the '#C1...' part, for planning. */
export function payloadLength(msg: Omit<Message, 'human'>): number {
  return MARKER.length + VERSION_CHAR.length + Math.ceil((MAC_BITS + contentBits(msg as Message).length) / 6);
}

export type DecodeResult =
  | {
      ok: true;
      keyed: boolean;
      day: number;
      records: WireRecord[];
      human: string;
      /** Check the MAC with the chosen key (pairwise or PUBLIC_MAC_KEY). */
      verify: (key: Uint8Array) => boolean;
    }
  | { ok: false; reason: 'not-contri' | 'unsupported-version' | 'malformed'; detail?: string };

export function decodeMessage(text: string, today: number): DecodeResult {
  const m = MESSAGE_RE.exec(text);
  if (!m) return { ok: false, reason: 'not-contri' };
  const [, versionChar, blob] = m as unknown as [string, string, string];
  if (versionChar !== VERSION_CHAR) return { ok: false, reason: 'unsupported-version', detail: versionChar };
  try {
    const bits = b64ToBits(blob);
    const r = new BitReader(bits);
    const mac = r.readBits(MAC_BITS);
    const content = bits.slice(MAC_BITS);
    const cr = new BitReader(content);
    const keyed = cr.readBool();
    const day = resolveDay(cr.readBits(DAY_BITS), today);
    const count = cr.readVarUint(3);
    const ctx: SeqContext = {};
    const records: WireRecord[] = [];
    for (let i = 0; i < count; i++) {
      const rec = readRecord(cr, ctx);
      if (rec) records.push(rec);
    }
    if (cr.remaining >= 6) throw new RangeError('trailing data');
    const human = text.slice(0, m.index).trim();
    return {
      ok: true,
      keyed,
      day,
      records,
      human,
      verify: (key) => mac32(key, macInput(versionChar, content)) === mac,
    };
  } catch (err) {
    return { ok: false, reason: 'malformed', detail: (err as Error).message };
  }
}

/** GSM-7 length of a full encoded SMS (null if it would not be GSM-7). */
export function smsLength(text: string): number | null {
  return gsm7Length(text);
}
