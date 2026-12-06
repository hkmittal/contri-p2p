// Writes test-vectors/v1.json from the TypeScript reference implementation.
// Other implementations (Kotlin/Android) must reproduce every value exactly.
// Run: node scripts/vectors.ts

import { writeFileSync, mkdirSync } from 'node:fs';
import { BitWriter } from '../src/bits.ts';
import { dayNumber, decodeMessage, encodeMessage, resolveDay } from '../src/codec.ts';
import { deriveKeys, hash16, identityFromSeed, mac32, PUBLIC_MAC_KEY } from '../src/crypto.ts';
import { ContriNode, type Outgoing } from '../src/engine.ts';
import { CURRENCIES_V1, DICTIONARY_V1 } from '../src/dictionary.ts';
import { gsm7Length, toSafeText } from '../src/gsm7.ts';
import { normalizeText, writeText } from '../src/text.ts';
import { Kind, type WireRecord } from '../src/types.ts';

const hex = (b: Uint8Array) => Buffer.from(b).toString('hex');
const seed = (n: number) => new Uint8Array(32).fill(n);
const bits = (w: BitWriter) => w.toBits().join('');

/** JSON form of a record: byte arrays as hex. */
function recJson(r: WireRecord): Record<string, unknown> {
  if (r.t === 'pair') return { ...r, pub: hex(r.pub) };
  return { ...r };
}

// ---------- primitives ----------
const lenuint5 = [0, 1, 2, 3, 60, 120, 12000, 65535, 2 ** 31 - 1].map((v) => {
  const w = new BitWriter();
  w.writeLenUint(v, 5);
  return [v, bits(w)];
});
const varuint = ([[0, 2], [3, 2], [4, 2], [100, 2], [7, 3], [8, 3], [1000, 6], [300, 7]] as const).map(([v, k]) => {
  const w = new BitWriter();
  w.writeVarUint(v, k);
  return [v, k, bits(w)];
});
const text = [
  '', 'ice cream', 'Dinner at Goa', 'Uber to airport', 'abc', '2 coffees + 1 cake', 'Rent - Dec',
  "Rahul's b'day", 'pani puri and chaat', 'x'.repeat(60), 'Café   crème  brûlée', 'electricity bill',
  '50% off', 'zomato order #4411', '₹500 advance', 'HOTEL Booking (2 nights)', 'water', 'water bill paid',
].map((input) => {
  const w = new BitWriter();
  const normalized = writeText(w, input);
  return { input, normalized, bits: bits(w) };
});
const normalize = ['  Hello   World ', 'ÀÉÎõü', '“quoted” – dash', 'tab\there', 'a'.repeat(45) + ' tail'].map((s) => [s, normalizeText(s)]);
const safeText = ['₹120 for “ice cream” – Café', 'Hindi: नमस्ते ok', 'emoji 🍦 cone', 'a@b.com [x] {y} ~z|', 'line\nbreak'].map((s) => [
  s,
  toSafeText(s),
]);
const gsm7 = ['Rs120', '₹120', '[x]', '#C1abc+/', 'Hindi नमस्ते', '€5'].map((s) => [s, gsm7Length(s)]);
const resolve = [[337, 337], [336, 337], [338, 337], [0, 1023], [1023, 1024], [100, 1500], [476, 1500], [477, 1500]].map(
  ([mod, today]) => [mod, today, resolveDay(mod!, today!)],
);
const days = ['2026-01-01T00:00:00+05:30', '2026-01-01T23:59:59+05:30', '2026-12-04T10:00:00+05:30', '2026-12-04T23:00:00Z'].map(
  (iso) => [iso, dayNumber(new Date(iso))],
);

// ---------- crypto ----------
const A = identityFromSeed(seed(1));
const B = identityFromSeed(seed(2));
const ka = deriveKeys(A, B.pub);
const x25519 = [1, 2, 3, 42, 200].map((n) => ({ seed: hex(seed(n)), pub: hex(identityFromSeed(seed(n)).pub) }));
const macs = [
  { key: hex(PUBLIC_MAC_KEY), data: '' },
  { key: hex(ka.send), data: '3101020304' },
  { key: hex(ka.recv), data: 'deadbeef'.repeat(20) },
].map((m) => ({ ...m, mac: mac32(Buffer.from(m.key, 'hex'), Buffer.from(m.data, 'hex')) }));
const hashes = ['', 'A1+,B2-|INR:9500', 'contri'].map((s) => [s, hash16(s)]);

// ---------- messages ----------
const DAY = 337;
const msgCases: { keyed: boolean; day: number; human?: string; records: WireRecord[] }[] = [
  { keyed: false, day: DAY, human: 'Harsh: you owe ₹60 for ice cream. Accept in Contri app', records: [
    { t: 'pair', pub: A.pub, name: 'Harsh' },
    { t: 'entry', seq: 1, kind: Kind.THEY_OWE, dayDelta: 0, amount: 6000, desc: 'Ice cream' },
    { t: 'sync', sentCount: 1, recvContig: 0, hash: 4660, wantDecisions: false },
  ] },
  { keyed: true, day: DAY, records: [
    { t: 'entry', seq: 2, kind: Kind.I_OWE, dayDelta: 3, amount: 12345, total: 49380, desc: 'cab', group: 3 },
    { t: 'entry', seq: 3, kind: Kind.I_PAID, dayDelta: 0, amount: 1999, currency: 'USD', desc: '' },
    { t: 'edit', seq: 4, targetBySender: true, targetSeq: 1, amount: 7000, desc: 'ice cream and cake' },
  ] },
  { keyed: true, day: 1500, records: [
    { t: 'edit', seq: 9, targetBySender: false, targetSeq: 4, kind: Kind.THEY_PAID, dayDelta: 1 },
    { t: 'delete', seq: 10, targetBySender: true, targetSeq: 2 },
    { t: 'ack', from: 1, count: 25 },
    { t: 'reject', seq: 6, reason: 4 },
    { t: 'resend', from: 3, count: 2 },
    { t: 'group', id: 3, name: 'Goa trip' },
  ] },
  { keyed: true, day: 0, records: [
    { t: 'ext', type: 13, bits: [1, 0, 1, 1, 0, 0, 1] },
    { t: 'sync', sentCount: 300, recvContig: 299, hash: 65535, wantDecisions: true },
  ] },
];
const messages = msgCases.map((c) => {
  const key = c.keyed ? ka.send : PUBLIC_MAC_KEY;
  const input = c.records.map(recJson);
  const sms = encodeMessage({ ...c, records: c.records.map((r) => ({ ...r })) }, key);
  const dec = decodeMessage(sms, c.day);
  if (!dec.ok) throw new Error('vector does not decode');
  return { keyed: c.keyed, day: c.day, key: hex(key), human: c.human ?? null, records: input, sms, decoded: dec.records.map(recJson) };
});

// ---------- engine scenario ----------
type Op = Record<string, unknown>;
const ops: Op[] = [];
const nodes = new Map<string, ContriNode>();
let last: Outgoing[] = [];
const run = (op: Op) => {
  const n = nodes.get(op.node as string)!;
  switch (op.op) {
    case 'node':
      nodes.set(op.node as string, new ContriNode({
        id: op.id as string, name: op.name as string, today: () => DAY,
        autoAccept: op.autoAccept as boolean, identity: identityFromSeed(seed(op.seed as number)),
      }));
      break;
    case 'addEntry':
      op.result = n.addEntry(nodes.get(op.peer as string)!.id, op.entry as never);
      break;
    case 'decide':
      n.decide(nodes.get(op.peer as string)!.id, op.seq as number, op.accept as boolean, (op.reason as number) ?? 0);
      break;
    case 'flush':
      last = n.flush({ forceSync: op.forceSync as boolean | undefined, budget: op.budget as number | undefined });
      op.expect = last.map((m) => ({ to: m.to, text: m.text }));
      break;
    case 'deliver': {
      // deliver the previous flush's messages, optionally dropping some by index
      const drop = new Set((op.drop as number[]) ?? []);
      const from = n;
      last.forEach((m, i) => {
        if (!drop.has(i)) [...nodes.values()].find((x) => x.id === m.to)!.receive(from.id, m.text);
      });
      break;
    }
    case 'check': {
      const peer = nodes.get(op.peer as string)!;
      const L = n.peer(peer.id).ledger;
      const st = L.state();
      op.expect = {
        hash: L.hash(),
        balanceINR: st.balances.get('INR') ?? 0,
        pendingINR: st.pending.get('INR') ?? 0,
        sentCount: L.sentCount(),
        recvContig: L.recvContig(),
      };
      break;
    }
  }
  ops.push(op);
};

run({ op: 'node', node: 'harsh', id: '+919000000001', name: 'Harsh', seed: 1, autoAccept: false });
run({ op: 'node', node: 'riya', id: '+919000000002', name: 'Riya', seed: 2, autoAccept: false });
run({ op: 'node', node: 'kabir', id: '+919000000003', name: 'Kabir', seed: 3, autoAccept: true });
run({ op: 'addEntry', node: 'harsh', peer: 'riya', entry: { kind: 0, amount: 6000, desc: 'Ice cream', total: 12000 } });
run({ op: 'flush', node: 'harsh' });
run({ op: 'deliver', node: 'harsh' });
run({ op: 'check', node: 'riya', peer: 'harsh' });
run({ op: 'decide', node: 'riya', peer: 'harsh', seq: 1, accept: true });
run({ op: 'addEntry', node: 'riya', peer: 'harsh', entry: { kind: 1, amount: 2550, desc: 'chai and snacks', dayDelta: 1 } });
run({ op: 'flush', node: 'riya' });
run({ op: 'deliver', node: 'riya' });
run({ op: 'decide', node: 'harsh', peer: 'riya', seq: 1, accept: false, reason: 1 });
for (const [i, desc] of ['dinner', 'cab', 'movie tickets', 'petrol', 'goa hotel booking'].entries()) {
  run({ op: 'addEntry', node: 'harsh', peer: 'riya', entry: { kind: i % 4, amount: (i + 1) * 15050, desc } });
}
run({ op: 'addEntry', node: 'harsh', peer: 'kabir', entry: { kind: 0, amount: 99900, desc: 'Manali trip', currency: 'INR', group: 1 } });
run({ op: 'flush', node: 'harsh' });
run({ op: 'deliver', node: 'harsh', drop: [0] }); // lose the SMS to Riya
run({ op: 'flush', node: 'kabir' });
run({ op: 'deliver', node: 'kabir' });
run({ op: 'flush', node: 'riya', forceSync: true }); // Riya's sync reveals the gap
run({ op: 'deliver', node: 'riya' });
run({ op: 'flush', node: 'harsh' });
run({ op: 'deliver', node: 'harsh' });
for (const seq of [2, 3, 4, 5, 6]) run({ op: 'decide', node: 'riya', peer: 'harsh', seq, accept: seq !== 4, reason: 2 });
run({ op: 'flush', node: 'riya' });
run({ op: 'deliver', node: 'riya' });
run({ op: 'flush', node: 'harsh', forceSync: true });
run({ op: 'deliver', node: 'harsh' });
run({ op: 'flush', node: 'riya', budget: 0 });
run({ op: 'check', node: 'harsh', peer: 'riya' });
run({ op: 'check', node: 'riya', peer: 'harsh' });
run({ op: 'check', node: 'harsh', peer: 'kabir' });
run({ op: 'check', node: 'kabir', peer: 'harsh' });

const out = {
  version: 1,
  note: 'Generated by scripts/vectors.ts from the TypeScript reference. Bits are MSB-first strings.',
  lenuint5, varuint, text, normalize, safeText, gsm7, resolveDay: resolve, dayNumber: days,
  x25519, keys: { aSeed: hex(seed(1)), bSeed: hex(seed(2)), aSend: hex(ka.send), aRecv: hex(ka.recv) },
  mac32: macs, hash16: hashes, messages, engine: ops,
  dictionary: DICTIONARY_V1, currencies: CURRENCIES_V1,
};
mkdirSync(new URL('../test-vectors/', import.meta.url), { recursive: true });
writeFileSync(new URL('../test-vectors/v1.json', import.meta.url), JSON.stringify(out, null, 1) + '\n');
console.log(`wrote test-vectors/v1.json: ${messages.length} messages, ${ops.length} engine ops`);
