import assert from 'node:assert/strict';
import { test } from 'node:test';

import { identityFromSeed } from '../src/crypto.ts';
import { ContriNode, toRanges, type Outgoing } from '../src/engine.ts';
import { isSafeSms } from '../src/gsm7.ts';
import { PairLedger } from '../src/ledger.ts';
import { Kind } from '../src/types.ts';

const TODAY = 337;
const today = () => TODAY;

function node(id: string, name: string, seed: number, autoAccept = false): ContriNode {
  return new ContriNode({ id, name, today, autoAccept, identity: identityFromSeed(new Uint8Array(32).fill(seed)) });
}

function deliver(msgs: Outgoing[], from: ContriNode, nodes: Map<string, ContriNode>): void {
  for (const m of msgs) {
    assert.ok(isSafeSms(m.text), `not a single GSM-7 SMS: ${m.text}`);
    nodes.get(m.to)!.receive(from.id, m.text);
  }
}

function inr(n: ContriNode, peer: string): number {
  return n.peer(peer).ledger.state().balances.get('INR') ?? 0;
}

test('ledger: kinds, balances and symmetric hashes', () => {
  const a = new PairLedger('+911111', '+912222');
  const b = new PairLedger('+912222', '+911111');
  // a: "you owe me 60" ; b: "I owe you 25" ; a: "I paid you 10"
  const p1 = a.propose({ t: 'entry', kind: Kind.THEY_OWE, dayDelta: 0, amount: 6000, desc: 'ice cream' }, TODAY);
  const p2 = b.propose({ t: 'entry', kind: Kind.I_OWE, dayDelta: 0, amount: 2500, desc: 'chai' }, TODAY);
  const p3 = a.propose({ t: 'entry', kind: Kind.I_PAID, dayDelta: 0, amount: 1000, desc: '' }, TODAY);
  b.receive(p1.rec, TODAY);
  b.receive(p3.rec, TODAY);
  a.receive(p2.rec, TODAY);
  b.setStatus('them', p1.seq, 'accepted');
  b.setStatus('them', p3.seq, 'accepted');
  a.setStatus('me', p1.seq, 'accepted');
  a.setStatus('me', p3.seq, 'accepted');
  a.setStatus('them', p2.seq, 'accepted');
  b.setStatus('me', p2.seq, 'accepted');
  // a is owed 60 + 25 + 10 = 95
  assert.equal(a.state().balances.get('INR'), 9500);
  assert.equal(b.state().balances.get('INR'), -9500);
  assert.equal(a.hash(), b.hash());

  // edit by the other side, then delete
  const e = b.propose({ t: 'edit', targetBySender: false, targetSeq: 1, amount: 7000 }, TODAY);
  a.receive(e.rec, TODAY);
  a.setStatus('them', e.seq, 'accepted');
  b.setStatus('me', e.seq, 'accepted');
  assert.equal(a.state().balances.get('INR'), 10500);
  assert.equal(a.hash(), b.hash());
  const d = a.propose({ t: 'delete', targetBySender: true, targetSeq: p3.seq }, TODAY);
  b.receive(d.rec, TODAY);
  b.setStatus('them', d.seq, 'accepted');
  a.setStatus('me', d.seq, 'accepted');
  assert.equal(a.state().balances.get('INR'), 9500);
  assert.equal(b.state().balances.get('INR'), -9500);
  assert.equal(a.hash(), b.hash());
});

test('ranges', () => {
  assert.deepEqual(toRanges([5, 1, 2, 3, 3, 9, 10]), [[1, 3], [5, 1], [9, 2]]);
});

test('first contact: unkeyed with human line, then keyed and payload-only', () => {
  const harsh = node('+919000000001', 'Harsh', 1);
  const riya = node('+919000000002', 'Riya', 2);
  const nodes = new Map([[harsh.id, harsh], [riya.id, riya]]);

  harsh.addEntry(riya.id, { kind: Kind.THEY_OWE, amount: 6000, desc: 'Ice cream', total: 12000 });
  const first = harsh.flush();
  assert.equal(first.length, 1);
  assert.match(first[0]!.text, /^Harsh: you owe Rs60 for ice cream\. Accept in Contri app #C1/);
  deliver(first, harsh, nodes);

  // Riya sees it pending: nothing counts until she accepts
  assert.equal(inr(riya, harsh.id), 0);
  assert.equal(riya.peer(harsh.id).ledger.state().pending.get('INR'), -6000);
  riya.decide(harsh.id, 1, true);
  const reply = riya.flush();
  assert.equal(reply.length, 1);
  assert.ok(!reply[0]!.text.includes(':'), 'reply should be payload-only (Harsh has the app)');
  deliver(reply, riya, nodes);

  assert.equal(inr(harsh, riya.id), 6000);
  assert.equal(inr(riya, harsh.id), -6000);
  assert.equal(harsh.peer(riya.id).ledger.hash(), riya.peer(harsh.id).ledger.hash());

  // Harsh now knows Riya has the app and her key: next message is keyed, no PAIR, no human line
  harsh.addEntry(riya.id, { kind: Kind.I_OWE, amount: 2500, desc: 'chai' });
  const next = harsh.flush();
  assert.equal(next.length, 1);
  assert.ok(next[0]!.text.startsWith('#C1'));
  assert.ok(next[0]!.text.length < 40, `expected a short SMS, got ${next[0]!.text.length}: ${next[0]!.text}`);
});

test('rejection with a reason', () => {
  const a = node('+911', 'A', 3);
  const b = node('+912', 'B', 4);
  const nodes = new Map([[a.id, a], [b.id, b]]);
  a.addEntry(b.id, { kind: Kind.THEY_OWE, amount: 50000, desc: 'rent' });
  deliver(a.flush(), a, nodes);
  b.decide(a.id, 1, false, 1);
  deliver(b.flush(), b, nodes);
  const p = a.peer(b.id).ledger.get('me', 1)!;
  assert.equal(p.status, 'rejected');
  assert.equal(p.reason, 1);
  assert.equal(inr(a, b.id), 0);
});

test('batching: many entries share one SMS', () => {
  const a = node('+911', 'A', 5);
  const b = node('+912', 'B', 6, true);
  const nodes = new Map([[a.id, a], [b.id, b]]);
  a.addEntry(b.id, { kind: Kind.THEY_OWE, amount: 100, desc: 'x' });
  deliver(a.flush(), a, nodes);
  deliver(b.flush(), b, nodes); // pairing done both ways

  const descs = ['dinner', 'cab', 'movie tickets', 'snacks', 'petrol', 'coffee', 'beer', 'toll', 'parking', 'lunch'];
  descs.forEach((desc, i) => a.addEntry(b.id, { kind: Kind.THEY_OWE, amount: (i + 1) * 10000, desc }));
  const msgs = a.flush();
  assert.ok(msgs.length <= 2, `10 entries took ${msgs.length} SMS`);
  deliver(msgs, a, nodes);
  const acks = b.flush();
  assert.equal(acks.length, 1, 'all 10 accepts fit one SMS');
  deliver(acks, b, nodes);
  assert.equal(inr(a, b.id), 100 + 55 * 10000);
  assert.equal(a.peer(b.id).ledger.hash(), b.peer(a.id).ledger.hash());
});

test('budget: contacts that do not fit wait for the next flush', () => {
  const a = node('+910', 'A', 7);
  for (let i = 1; i <= 5; i++) a.addEntry(`+91${i}`, { kind: Kind.THEY_OWE, amount: 100, desc: 'tea' });
  const first = a.flush({ budget: 3 });
  assert.equal(first.length, 3);
  const rest = a.flush({ budget: 100 });
  assert.equal(rest.length, 2);
  assert.equal(new Set([...first, ...rest].map((m) => m.to)).size, 5);
});

test('simulation: lossy, duplicating, reordering SMS still converge', () => {
  for (const seed of [11, 22, 33, 44, 55]) {
    let s = seed;
    const rand = () => {
      s = (s * 1103515245 + 12345) % 2 ** 31;
      return s / 2 ** 31;
    };
    const people = ['+9101', '+9102', '+9103', '+9104'].map((id, i) => node(id, `P${i}`, 20 + i, true));
    const nodes = new Map(people.map((p) => [p.id, p]));
    let inFlight: { from: ContriNode; msg: Outgoing }[] = [];
    let created = 0;

    for (let round = 0; round < 60; round++) {
      if (round < 30) {
        for (let k = 0; k < 2; k++) {
          const a = people[Math.floor(rand() * 4)]!;
          const b = people.filter((p) => p !== a)[Math.floor(rand() * 3)]!;
          a.addEntry(b.id, {
            kind: Math.floor(rand() * 4) as Kind,
            amount: Math.floor(rand() * 500000) + 1,
            desc: ['dinner', 'cab', 'rent', 'snacks at goa', ''][Math.floor(rand() * 5)]!,
          });
          created++;
        }
      }
      for (const p of people) {
        for (const msg of p.flush({ forceSync: round % 5 === 4 })) {
          if (rand() < 0.3) continue; // lost
          inFlight.push({ from: p, msg });
          if (rand() < 0.1) inFlight.push({ from: p, msg }); // duplicated
        }
      }
      inFlight.sort(() => rand() - 0.5); // reordered
      const now = inFlight.filter(() => rand() < 0.7); // some arrive later
      inFlight = inFlight.filter((m) => !now.includes(m));
      for (const { from, msg } of now) deliver([msg], from, nodes);
    }
    // quiet period: no new entries, no loss, periodic syncs
    for (let round = 0; round < 12; round++) {
      for (const { from, msg } of inFlight) deliver([msg], from, nodes);
      inFlight = [];
      for (const p of people) deliver(p.flush({ forceSync: true }), p, nodes);
    }

    let total = 0;
    for (const a of people) {
      for (const b of people) {
        if (a === b || !a.peers.has(b.id)) continue;
        const la = a.peer(b.id).ledger;
        const lb = b.peer(a.id).ledger;
        assert.equal(la.hash(), lb.hash(), `seed ${seed}: ${a.id}-${b.id} hashes differ`);
        assert.equal(inr(a, b.id), -inr(b, a.id), `seed ${seed}: balances not mirrored`);
        for (const p of la.mine.values()) assert.equal(p.status, 'accepted', `seed ${seed}: ${a.id} seq ${p.seq} still ${p.status}`);
        total += la.sentCount();
      }
    }
    assert.equal(total, created);
  }
});
