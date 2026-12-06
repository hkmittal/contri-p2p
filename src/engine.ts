// ContriNode: one phone. Holds a PairLedger per contact, turns local actions into
// queued records, packs them into SMS on flush(), and applies incoming SMS.
//
// Reliability without a server:
// - every flush that sends anything ends with a SYNC record (~7 characters);
// - SYNC carries "how many proposals I made", "how many of yours I have", and a
//   16-bit hash of all decisions; the receiver uses it to ask for missing
//   proposals (RESEND), resend its own, or re-exchange decisions on a hash mismatch;
// - everything is idempotent, so lost, duplicated or reordered SMS are harmless.

import { decodeMessage } from './codec.ts';
import { deriveKeys, generateIdentity, PUBLIC_MAC_KEY, type DirectionalKeys, type Identity } from './crypto.ts';
import { PairLedger, type Side } from './ledger.ts';
import { packRecords } from './packer.ts';
import { normalizeText } from './text.ts';
import { Kind, type EntryRec, type WireRecord } from './types.ts';

export interface NodeOptions {
  /** Phone number (or any stable id). Used to order the two sides of a pair. */
  id: string;
  name: string;
  identity?: Identity;
  today: () => number;
  /** Accept every incoming proposal automatically (simulations and tests). */
  autoAccept?: boolean;
}

export interface PeerState {
  ledger: PairLedger;
  peerPub?: Uint8Array;
  peerName?: string;
  keys?: DirectionalKeys;
  /** They sent me a keyed message, so they have my public key: stop sending PAIR. */
  peerKnowsMe: boolean;
  /** They sent me any valid Contri message: they have the app, skip the human line. */
  appConfirmed: boolean;
  outProposals: Set<number>;
  outAccept: Set<number>;
  outReject: Map<number, number>;
  outResend?: { from: number; count: number };
  resendAllDecisions: boolean;
  wantDecisionsFromPeer: boolean;
}

export interface Outgoing {
  to: string;
  text: string;
}

export interface FlushOptions {
  /** Send a SYNC to every known contact even if nothing else is queued. */
  forceSync?: boolean;
  /** Max SMS to send now; contacts that do not fit keep their queue for later. */
  budget?: number;
}

export interface NewEntry {
  kind: Kind;
  amount: number;
  desc: string;
  dayDelta?: number;
  total?: number;
  currency?: string;
  group?: number;
}

export class ContriNode {
  readonly id: string;
  readonly name: string;
  readonly identity: Identity;
  readonly peers = new Map<string, PeerState>();
  readonly stats = { smsSent: 0, smsReceived: 0, smsRejected: 0 };
  private readonly today: () => number;
  autoAccept: boolean;

  constructor(opts: NodeOptions) {
    this.id = opts.id;
    this.name = opts.name;
    this.identity = opts.identity ?? generateIdentity();
    this.today = opts.today;
    this.autoAccept = opts.autoAccept ?? false;
  }

  peer(id: string): PeerState {
    let ps = this.peers.get(id);
    if (!ps) {
      ps = {
        ledger: new PairLedger(this.id, id),
        peerKnowsMe: false,
        appConfirmed: false,
        outProposals: new Set(),
        outAccept: new Set(),
        outReject: new Map(),
        resendAllDecisions: false,
        wantDecisionsFromPeer: false,
      };
      this.peers.set(id, ps);
    }
    return ps;
  }

  // ---------- local actions ----------

  addEntry(peerId: string, e: NewEntry): number {
    const ps = this.peer(peerId);
    const p = ps.ledger.propose(
      {
        t: 'entry',
        kind: e.kind,
        amount: e.amount,
        dayDelta: e.dayDelta ?? 0,
        desc: normalizeText(e.desc),
        ...(e.total !== undefined ? { total: e.total } : {}),
        ...(e.currency && e.currency !== 'INR' ? { currency: e.currency } : {}),
        ...(e.group !== undefined ? { group: e.group } : {}),
      },
      this.today(),
    );
    ps.outProposals.add(p.seq);
    return p.seq;
  }

  editEntry(
    peerId: string,
    target: { creator: Side; seq: number },
    changes: { kind?: Kind; amount?: number; desc?: string; dayDelta?: number },
  ): number {
    const ps = this.peer(peerId);
    const p = ps.ledger.propose(
      {
        t: 'edit',
        targetBySender: target.creator === 'me',
        targetSeq: target.seq,
        ...changes,
        ...(changes.desc !== undefined ? { desc: normalizeText(changes.desc) } : {}),
      },
      this.today(),
    );
    ps.outProposals.add(p.seq);
    return p.seq;
  }

  deleteEntry(peerId: string, target: { creator: Side; seq: number }): number {
    const ps = this.peer(peerId);
    const p = ps.ledger.propose({ t: 'delete', targetBySender: target.creator === 'me', targetSeq: target.seq }, this.today());
    ps.outProposals.add(p.seq);
    return p.seq;
  }

  /** Accept or reject one of the other person's proposals. */
  decide(peerId: string, seq: number, accept: boolean, reason = 0): void {
    const ps = this.peer(peerId);
    if (!ps.ledger.setStatus('them', seq, accept ? 'accepted' : 'rejected', reason)) return;
    if (accept) {
      ps.outAccept.add(seq);
      ps.outReject.delete(seq);
    } else {
      ps.outReject.set(seq, reason);
      ps.outAccept.delete(seq);
    }
  }

  // ---------- incoming ----------

  /** Apply one received SMS. Returns false if it was not a valid Contri message. */
  receive(fromId: string, text: string): boolean {
    const res = decodeMessage(text, this.today());
    if (!res.ok) return false;
    const ps = this.peer(fromId);
    const pair = res.records.find((r) => r.t === 'pair');

    let key: Uint8Array | undefined;
    let pairKeys: DirectionalKeys | undefined;
    if (pair) pairKeys = deriveKeys(this.identity, pair.pub);
    if (res.keyed) key = pairKeys?.recv ?? ps.keys?.recv;
    else key = PUBLIC_MAC_KEY;
    if (!key || !res.verify(key)) {
      this.stats.smsRejected++;
      return false;
    }
    this.stats.smsReceived++;

    if (pair) {
      ps.peerPub = pair.pub;
      ps.peerName = pair.name;
      ps.keys = pairKeys;
    }
    if (res.keyed) ps.peerKnowsMe = true;
    ps.appConfirmed = true;

    for (const rec of res.records) this.apply(ps, rec, res.day);
    return true;
  }

  private apply(ps: PeerState, rec: WireRecord, day: number): void {
    const L = ps.ledger;
    switch (rec.t) {
      case 'entry':
      case 'edit':
      case 'delete':
        if (L.receive(rec, day) && this.autoAccept) this.decide(L.peerId, rec.seq, true);
        return;
      case 'ack':
        for (let s = rec.from; s < rec.from + rec.count; s++) L.setStatus('me', s, 'accepted');
        return;
      case 'reject':
        L.setStatus('me', rec.seq, 'rejected', rec.reason);
        return;
      case 'resend':
        for (let s = rec.from; s < rec.from + rec.count && s <= L.sentCount(); s++) ps.outProposals.add(s);
        return;
      case 'sync': {
        const contig = L.recvContig();
        if (rec.sentCount > contig) {
          ps.outResend = { from: contig + 1, count: rec.sentCount - contig };
        }
        for (let s = rec.recvContig + 1; s <= L.sentCount(); s++) ps.outProposals.add(s);
        if (rec.wantDecisions) ps.resendAllDecisions = true;
        const aligned = rec.sentCount === contig && rec.recvContig === L.sentCount();
        const nothingQueued = ps.outAccept.size === 0 && ps.outReject.size === 0;
        if (aligned && nothingQueued && rec.hash !== L.hash()) {
          ps.resendAllDecisions = true;
          ps.wantDecisionsFromPeer = true;
        }
        return;
      }
      case 'pair':
      case 'group':
      case 'ext':
        return;
    }
  }

  // ---------- outgoing ----------

  flush(opts: FlushOptions = {}): Outgoing[] {
    const out: Outgoing[] = [];
    let budget = opts.budget ?? Infinity;
    // Contacts waiting on my decisions go first: they unblock the other side.
    const order = [...this.peers.entries()].sort(
      ([, a], [, b]) => b.outAccept.size + b.outReject.size - (a.outAccept.size + a.outReject.size),
    );
    for (const [peerId, ps] of order) {
      const msgs = this.buildFor(ps, opts.forceSync ?? false);
      if (msgs.length === 0) continue;
      if (msgs.length > budget) continue; // keep the queue for tomorrow
      budget -= msgs.length;
      this.clearQueues(ps);
      for (const text of msgs) out.push({ to: peerId, text });
    }
    this.stats.smsSent += out.length;
    return out;
  }

  private buildFor(ps: PeerState, forceSync: boolean): string[] {
    const L = ps.ledger;
    const records: WireRecord[] = [];

    let accepted: number[];
    let rejected: [number, number][];
    if (ps.resendAllDecisions) {
      accepted = [...L.theirs.values()].filter((p) => p.status === 'accepted').map((p) => p.seq);
      rejected = [...L.theirs.values()].filter((p) => p.status === 'rejected').map((p) => [p.seq, p.reason ?? 0]);
    } else {
      accepted = [...ps.outAccept];
      rejected = [...ps.outReject.entries()];
    }
    for (const [from, count] of toRanges(accepted)) records.push({ t: 'ack', from, count });
    for (const [seq, reason] of rejected.sort((a, b) => a[0] - b[0])) records.push({ t: 'reject', seq, reason });
    if (ps.outResend) records.push({ t: 'resend', ...ps.outResend });
    for (const seq of [...ps.outProposals].sort((a, b) => a - b)) {
      const p = L.get('me', seq);
      if (p) records.push({ ...p.rec });
    }

    if (records.length === 0 && !forceSync && !ps.wantDecisionsFromPeer) return [];

    records.push({
      t: 'sync',
      sentCount: L.sentCount(),
      recvContig: L.recvContig(),
      hash: L.hash(),
      wantDecisions: ps.wantDecisionsFromPeer,
    });
    if (!ps.peerKnowsMe) records.unshift({ t: 'pair', pub: this.identity.pub, name: this.name });

    const firstEntry = records.find((r): r is EntryRec => r.t === 'entry');
    const human = !ps.appConfirmed && firstEntry ? humanLine(this.name, firstEntry) : undefined;
    const keyed = ps.keys !== undefined;
    return packRecords(records, { day: this.today(), keyed, key: keyed ? ps.keys!.send : PUBLIC_MAC_KEY, human });
  }

  private clearQueues(ps: PeerState): void {
    ps.outProposals.clear();
    ps.outAccept.clear();
    ps.outReject.clear();
    ps.outResend = undefined;
    ps.resendAllDecisions = false;
    ps.wantDecisionsFromPeer = false;
  }
}

/** Sorted, deduplicated [from, count] runs. */
export function toRanges(seqs: number[]): [number, number][] {
  const sorted = [...new Set(seqs)].sort((a, b) => a - b);
  const out: [number, number][] = [];
  for (const s of sorted) {
    const last = out[out.length - 1];
    if (last && last[0] + last[1] === s) last[1]++;
    else out.push([s, 1]);
  }
  return out;
}

export function formatAmount(minor: number, currency = 'INR'): string {
  const units = minor % 100 === 0 ? String(minor / 100) : (minor / 100).toFixed(2);
  return currency === 'INR' ? `Rs${units}` : `${currency} ${units}`;
}

/** Readable line for people who may not have the app yet. GSM-7 safe ASCII only. */
export function humanLine(senderName: string, e: EntryRec): string {
  const amt = formatAmount(e.amount, e.currency);
  const what = e.desc ? ` for ${e.desc}` : '';
  switch (e.kind) {
    case Kind.THEY_OWE:
      return `${senderName}: you owe ${amt}${what}. Accept in Contri app`;
    case Kind.I_OWE:
      return `${senderName}: I owe you ${amt}${what}. Contri app`;
    case Kind.I_PAID:
      return `${senderName}: I paid you ${amt}. Confirm in Contri app`;
    case Kind.THEY_PAID:
      return `${senderName}: you paid me ${amt}. Contri app`;
  }
}
