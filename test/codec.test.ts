import assert from 'node:assert/strict';
import { test } from 'node:test';

import { b64ToBits, bitsToB64 } from '../src/base64.ts';
import { BitReader, BitWriter } from '../src/bits.ts';
import { dayNumber, decodeMessage, encodeMessage, resolveDay } from '../src/codec.ts';
import { deriveKeys, identityFromSeed, PUBLIC_MAC_KEY } from '../src/crypto.ts';
import { CURRENCIES_V1, DICTIONARY_V1 } from '../src/dictionary.ts';
import { gsm7Length, isSafeSms, toSafeText } from '../src/gsm7.ts';
import { normalizeText, readText, writeText } from '../src/text.ts';
import { Kind, type WireRecord } from '../src/types.ts';

const TODAY = 337; // 2026-12-04

function rng(seed: number) {
  let s = seed >>> 0;
  return () => {
    s = (s * 1664525 + 1013904223) >>> 0;
    return s / 2 ** 32;
  };
}

test('varuint and lenuint round-trip', () => {
  const rand = rng(1);
  const values = [0, 1, 2, 3, 7, 8, 63, 64, 100, 12000, 2 ** 20, 2 ** 31 - 1];
  for (let i = 0; i < 200; i++) values.push(Math.floor(rand() * 2 ** 31));
  for (const v of values) {
    for (const chunk of [2, 3, 7]) {
      const w = new BitWriter();
      w.writeVarUint(v, chunk);
      assert.equal(new BitReader(w.toBits()).readVarUint(chunk), v);
    }
    const w = new BitWriter();
    w.writeLenUint(v, 5);
    assert.equal(new BitReader(w.toBits()).readLenUint(5), v);
  }
});

test('lenuint sizes are what the spec says', () => {
  const size = (v: number) => {
    const w = new BitWriter();
    w.writeLenUint(v, 5);
    return w.length;
  };
  assert.equal(size(0), 5);
  assert.equal(size(1), 5);
  assert.equal(size(60), 10);
  assert.equal(size(120), 11);
  assert.equal(size(12000), 18);
});

test('bit-level base64 round-trip', () => {
  const rand = rng(2);
  for (let n = 0; n < 100; n++) {
    const bits = Array.from({ length: n * 6 }, () => (rand() < 0.5 ? 0 : 1));
    assert.deepEqual(b64ToBits(bitsToB64(bits)), bits);
  }
});

test('GSM-7: rupee sign and smart quotes are made safe', () => {
  assert.equal(toSafeText('₹120 for “ice cream” – Café'), 'Rs120 for "ice cream" - Cafe');
  assert.equal(gsm7Length('Rs120'), 5);
  assert.equal(gsm7Length('₹120'), null);
  assert.equal(gsm7Length('[x]'), 5); // extension chars cost 2
  assert.equal(isSafeSms('a'.repeat(160)), true);
  assert.equal(isSafeSms('a'.repeat(161)), false);
});

test('dictionary and currency tables are well-formed', () => {
  assert.ok(DICTIONARY_V1.length <= 256, `dictionary has ${DICTIONARY_V1.length} entries`);
  assert.equal(new Set(DICTIONARY_V1).size, DICTIONARY_V1.length, 'dictionary has duplicates');
  for (const w of DICTIONARY_V1) assert.equal(normalizeText(w), w, `not normalized: ${w}`);
  assert.ok(CURRENCIES_V1.length <= 256);
  assert.equal(CURRENCIES_V1[0], 'INR');
  assert.equal(new Set(CURRENCIES_V1).size, CURRENCIES_V1.length);
});

test('text codec round-trips and uses the dictionary', () => {
  const samples = [
    '', 'ice cream', 'Dinner at Goa', 'Uber to airport', 'abc', '2 coffees + 1 cake',
    'Rent - Dec', "Rahul's b'day", 'pani puri and chaat', 'x'.repeat(60), 'Café   crème  brûlée',
    'electricity bill', '50% off', 'zomato order #4411',
  ];
  for (const s of samples) {
    const w = new BitWriter();
    const norm = writeText(w, s);
    assert.equal(norm, normalizeText(s));
    assert.equal(readText(new BitReader(w.toBits())), norm, `round-trip of ${JSON.stringify(s)}`);
  }
  const bitsOf = (s: string) => {
    const w = new BitWriter();
    writeText(w, s);
    return w.length;
  };
  assert.equal(bitsOf('ice cream'), 18);
  assert.equal(bitsOf(''), 5);
  assert.ok(bitsOf('dinner at goa') < 5 * 'dinner at goa'.length);
});

test('day numbers wrap safely', () => {
  assert.equal(dayNumber(new Date('2026-01-01T00:00:00+05:30')), 0);
  assert.equal(dayNumber(new Date('2026-12-04T10:00:00+05:30')), TODAY);
  for (const today of [0, 5, 1023, 1024, 1500, 5000]) {
    for (const back of [0, 1, 30, 400, 1022]) {
      const day = today - back;
      assert.equal(resolveDay(((day % 1024) + 1024) % 1024, today), day);
    }
    // a sender up to one day ahead (timezones, clocks) still resolves
    assert.equal(resolveDay((today + 1) % 1024, today), today + 1);
  }
});

const ALICE = identityFromSeed(new Uint8Array(32).fill(1));
const BOB = identityFromSeed(new Uint8Array(32).fill(2));

test('pairwise keys agree and differ per direction', () => {
  const a = deriveKeys(ALICE, BOB.pub);
  const b = deriveKeys(BOB, ALICE.pub);
  assert.deepEqual(a.send, b.recv);
  assert.deepEqual(a.recv, b.send);
  assert.notDeepEqual(a.send, a.recv);
});

function allRecordKinds(): WireRecord[] {
  return [
    { t: 'pair', pub: ALICE.pub, name: 'Harsh' },
    { t: 'group', id: 3, name: 'Goa trip' },
    { t: 'entry', seq: 1, kind: Kind.THEY_OWE, dayDelta: 0, amount: 6000, desc: 'ice cream' },
    { t: 'entry', seq: 2, kind: Kind.I_OWE, dayDelta: 3, amount: 12345, total: 49380, desc: 'cab', group: 3 },
    { t: 'entry', seq: 7, kind: Kind.I_PAID, dayDelta: 0, amount: 1999, currency: 'USD', desc: '' },
    { t: 'edit', seq: 8, targetBySender: true, targetSeq: 1, amount: 7000, desc: 'ice cream and cake' },
    { t: 'edit', seq: 9, targetBySender: false, targetSeq: 4, kind: Kind.THEY_PAID, dayDelta: 1 },
    { t: 'delete', seq: 10, targetBySender: true, targetSeq: 2 },
    { t: 'ack', from: 1, count: 5 },
    { t: 'reject', seq: 6, reason: 1 },
    { t: 'resend', from: 3, count: 2 },
    { t: 'sync', sentCount: 10, recvContig: 6, hash: 0xbeef, wantDecisions: true },
  ];
}

test('every record type round-trips, keyed and unkeyed', () => {
  const keys = deriveKeys(ALICE, BOB.pub);
  const records = allRecordKinds();
  for (const [keyed, key] of [[true, keys.send], [false, PUBLIC_MAC_KEY]] as const) {
    // split so each message fits 160 characters
    for (const chunk of [records.slice(0, 3), records.slice(3, 6), records.slice(6, 9), records.slice(9)]) {
      const text = encodeMessage({ keyed, day: TODAY, records: chunk.map((r) => ({ ...r })) }, key);
      assert.ok(isSafeSms(text), `too long (${text.length}): ${text}`);
      const res = decodeMessage(text, TODAY);
      assert.ok(res.ok, JSON.stringify(res));
      assert.equal(res.keyed, keyed);
      assert.equal(res.day, TODAY);
      assert.ok(res.verify(keyed ? deriveKeys(BOB, ALICE.pub).recv : PUBLIC_MAC_KEY));
      assert.deepEqual(
        res.records,
        chunk.map((r) => ('desc' in r && r.desc !== undefined ? { ...r, desc: normalizeText(r.desc) } : r)).map((r) =>
          'name' in r ? { ...r, name: normalizeText(r.name) } : r,
        ),
      );
    }
  }
});

test('tampering, wrong keys and other versions are detected', () => {
  const keys = deriveKeys(ALICE, BOB.pub);
  const text = encodeMessage(
    { keyed: true, day: TODAY, records: [{ t: 'entry', seq: 1, kind: 0, dayDelta: 0, amount: 6000, desc: 'ice cream' }] },
    keys.send,
  );
  const ok = decodeMessage(text, TODAY);
  assert.ok(ok.ok && ok.verify(keys.send));
  assert.ok(ok.ok && !ok.verify(keys.recv), 'reflected message must not verify');
  assert.ok(ok.ok && !ok.verify(PUBLIC_MAC_KEY));

  // flip each payload character in turn: never a valid message with the same key
  const start = text.indexOf('#C1') + 3;
  for (let i = start; i < text.length; i++) {
    const c = text[i] === 'A' ? 'B' : 'A';
    const bad = text.slice(0, i) + c + text.slice(i + 1);
    const res = decodeMessage(bad, TODAY);
    assert.ok(!res.ok || !res.verify(keys.send), `undetected change at ${i}`);
  }

  assert.deepEqual(decodeMessage('hello there', TODAY), { ok: false, reason: 'not-contri' });
  assert.equal((decodeMessage('#C2AAAA', TODAY) as { reason: string }).reason, 'unsupported-version');
});

test('unknown extension records are skipped, known ones survive', () => {
  const ext: WireRecord = { t: 'ext', type: 13, bits: [1, 0, 1, 1, 0, 0, 1] };
  const text = encodeMessage(
    { keyed: false, day: TODAY, records: [ext, { t: 'ack', from: 2, count: 1 }] },
    PUBLIC_MAC_KEY,
  );
  const res = decodeMessage(text, TODAY);
  assert.ok(res.ok);
  assert.deepEqual(res.records, [ext, { t: 'ack', from: 2, count: 1 }]);
});

test('human-readable prefix is preserved and payload still parses', () => {
  const text = encodeMessage(
    {
      keyed: false,
      day: TODAY,
      human: 'Harsh: you owe ₹60 for ice cream. Accept in Contri app',
      records: [{ t: 'entry', seq: 1, kind: 0, dayDelta: 0, amount: 6000, desc: 'ice cream' }],
    },
    PUBLIC_MAC_KEY,
  );
  assert.ok(text.startsWith('Harsh: you owe Rs60 for ice cream.'));
  assert.ok(isSafeSms(text));
  const res = decodeMessage(text, TODAY);
  assert.ok(res.ok && res.verify(PUBLIC_MAC_KEY));
  assert.equal(res.human, 'Harsh: you owe Rs60 for ice cream. Accept in Contri app');
});
