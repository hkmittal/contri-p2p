// Prints example SMS and capacity numbers for protocol v1.
// Run: node scripts/size-report.ts

import { encodeMessage } from '../src/codec.ts';
import { deriveKeys, identityFromSeed, PUBLIC_MAC_KEY } from '../src/crypto.ts';
import { ContriNode, humanLine } from '../src/engine.ts';
import { packRecords } from '../src/packer.ts';
import { Kind, type EntryRec, type WireRecord } from '../src/types.ts';

const DAY = 337;
const A = identityFromSeed(new Uint8Array(32).fill(1));
const B = identityFromSeed(new Uint8Array(32).fill(2));
const KEY = deriveKeys(A, B.pub).send;

function show(title: string, text: string): void {
  console.log(`\n${title}  [${text.length} chars]\n  ${text}`);
}

const ice: EntryRec = { t: 'entry', seq: 1, kind: Kind.THEY_OWE, dayDelta: 0, amount: 6000, desc: 'ice cream' };
const sync: WireRecord = { t: 'sync', sentCount: 1, recvContig: 0, hash: 0x1234, wantDecisions: false };

console.log('=== Example messages ===');
show(
  '1. First message to someone new (human line + PAIR key + entry + sync)',
  packRecords([{ t: 'pair', pub: A.pub, name: 'Harsh' }, { ...ice }, { ...sync }], {
    day: DAY, keyed: false, key: PUBLIC_MAC_KEY, human: humanLine('Harsh', ice),
  })[0]!,
);
show('2. Paired, app user: one entry + sync', encodeMessage({ keyed: true, day: DAY, records: [{ ...ice }, { ...sync }] }, KEY));
show('3. Paired: one entry, no sync', encodeMessage({ keyed: true, day: DAY, records: [{ ...ice }] }, KEY));
show('4. Accept one entry + sync', encodeMessage({ keyed: true, day: DAY, records: [{ t: 'ack', from: 1, count: 1 }, { ...sync }] }, KEY));
show('5. Accept 25 entries at once', encodeMessage({ keyed: true, day: DAY, records: [{ t: 'ack', from: 1, count: 25 }] }, KEY));
show('6. Sync only', encodeMessage({ keyed: true, day: DAY, records: [{ ...sync }] }, KEY));
show(
  '7. Group expense share with total and group label',
  encodeMessage({ keyed: true, day: DAY, records: [
    { t: 'group', id: 1, name: 'Goa trip' },
    { t: 'entry', seq: 4, kind: Kind.THEY_OWE, dayDelta: 1, amount: 60000, total: 240000, group: 1, desc: 'hotel' },
  ] }, KEY),
);

console.log('\n=== Capacity: entries per single SMS (paired, keyed, with trailing sync) ===');
const cases: [string, (i: number) => Omit<EntryRec, 't' | 'seq'>][] = [
  ['dictionary word, whole rupees (e.g. "dinner", Rs450)', (i) => ({ kind: 0, dayDelta: 0, amount: 45000 + i * 100, desc: 'dinner' })],
  ['2 dictionary words, paise (e.g. "movie tickets", Rs349.50)', () => ({ kind: 0, dayDelta: 0, amount: 34950, desc: 'movie tickets' })],
  ['free text 12 letters (e.g. "birthday gift for ankit")', () => ({ kind: 0, dayDelta: 2, amount: 150000, desc: 'birthday gift for ankit' })],
  ['no description, amount only', () => ({ kind: 0, dayDelta: 0, amount: 20000, desc: '' })],
];
for (const [label, make] of cases) {
  let n = 0;
  for (;;) {
    const recs: WireRecord[] = Array.from({ length: n + 1 }, (_, i) => ({ t: 'entry', seq: 10 + i, ...make(i) }) as EntryRec);
    recs.push({ ...sync });
    if (encodeMessage({ keyed: true, day: DAY, records: recs }, KEY).length > 160) break;
    n++;
  }
  console.log(`  ${String(n).padStart(2)} entries  ${label}`);
}

console.log('\n=== SMS cost of a realistic month (simulated) ===');
// 4 friends, 40 entries over the month, all accepted, perfect delivery, daily flush.
const people = ['+9101', '+9102', '+9103', '+9104'].map(
  (id, i) => new ContriNode({ id, name: `P${i}`, today: () => DAY, autoAccept: true, identity: identityFromSeed(new Uint8Array(32).fill(40 + i)) }),
);
const byId = new Map(people.map((p) => [p.id, p]));
let s = 7;
const rand = () => ((s = (s * 1103515245 + 12345) % 2 ** 31) / 2 ** 31);
let entries = 0;
for (let day = 0; day < 30; day++) {
  if (day % 3 !== 2) {
    for (let k = 0; k < 2; k++) {
      const a = people[Math.floor(rand() * 4)]!;
      const b = people.filter((p) => p !== a)[Math.floor(rand() * 3)]!;
      a.addEntry(b.id, { kind: 0, amount: Math.floor(rand() * 1000) * 100, desc: ['dinner', 'cab', 'groceries', 'snacks'][Math.floor(rand() * 4)]! });
      entries++;
    }
  }
  for (let pass = 0; pass < 2; pass++) for (const p of people) for (const m of p.flush()) byId.get(m.to)!.receive(p.id, m.text);
}
const sent = people.reduce((n, p) => n + p.stats.smsSent, 0);
console.log(`  ${entries} entries, ${sent} SMS in total (${(sent / entries).toFixed(2)} SMS per entry incl. accept)`);
console.log(`  busiest person: ${Math.max(...people.map((p) => p.stats.smsSent))} SMS in the month`);
