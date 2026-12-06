// Pairwise ledger between me and one other person.
//
// Each side numbers its own proposals 1, 2, 3... A proposal only counts once the
// other side accepts it. The derived state (entries, balances) is rebuilt by
// replaying accepted proposals in a canonical order, so both phones compute the
// same result from the same decisions, independent of the order SMS arrived in.
//
// "Canonical" sides: A is the party with the lower id, B the higher one. Hashes
// and balances are computed in A/B terms so both phones get identical values.

import { hash16 } from './crypto.ts';
import { Kind, type DeleteRec, type EditRec, type EntryRec, type Proposal } from './types.ts';

export type Side = 'me' | 'them';
export type Status = 'pending' | 'accepted' | 'rejected';

export interface StoredProposal {
  side: Side;
  seq: number;
  rec: Proposal;
  /** Absolute day of the message that carried it (entry day = day - dayDelta). */
  day: number;
  status: Status;
  reason?: number;
}

export interface LedgerEntry {
  creator: Side;
  seq: number;
  kind: Kind;
  amount: number;
  total?: number;
  currency: string;
  day: number;
  desc: string;
  group?: number;
  deleted: boolean;
  edited: boolean;
}

export interface LedgerState {
  entries: LedgerEntry[];
  /** Per currency, minor units. Positive: the other person owes me. */
  balances: Map<string, number>;
  /** Pending totals per currency, same sign convention. */
  pending: Map<string, number>;
}

export class PairLedger {
  readonly myId: string;
  readonly peerId: string;
  readonly mine = new Map<number, StoredProposal>();
  readonly theirs = new Map<number, StoredProposal>();

  constructor(myId: string, peerId: string) {
    if (myId === peerId) throw new Error('cannot pair with yourself');
    this.myId = myId;
    this.peerId = peerId;
  }

  private get iAmA(): boolean {
    return this.myId < this.peerId;
  }

  private canon(side: Side): 'A' | 'B' {
    return (side === 'me') === this.iAmA ? 'A' : 'B';
  }

  /** Creates my next proposal; assigns its seq. */
  propose(rec: Omit<EntryRec, 'seq'> | Omit<EditRec, 'seq'> | Omit<DeleteRec, 'seq'>, day: number): StoredProposal {
    const seq = this.mine.size + 1;
    const stored: StoredProposal = { side: 'me', seq, rec: { ...rec, seq } as Proposal, day, status: 'pending' };
    this.mine.set(seq, stored);
    return stored;
  }

  /** Stores a received proposal. Returns false if it was a duplicate. */
  receive(rec: Proposal, day: number): boolean {
    if (this.theirs.has(rec.seq)) return false;
    this.theirs.set(rec.seq, { side: 'them', seq: rec.seq, rec, day, status: 'pending' });
    return true;
  }

  get(side: Side, seq: number): StoredProposal | undefined {
    return (side === 'me' ? this.mine : this.theirs).get(seq);
  }

  /** Decide on one of their proposals (I accept/reject), or record their decision on mine. */
  setStatus(side: Side, seq: number, status: Exclude<Status, 'pending'>, reason?: number): boolean {
    const p = this.get(side, seq);
    if (!p || p.status === status) return false;
    p.status = status;
    p.reason = status === 'rejected' ? reason : undefined;
    return true;
  }

  sentCount(): number {
    return this.mine.size;
  }

  /** Highest n such that their proposals 1..n are all present. */
  recvContig(): number {
    let n = 0;
    while (this.theirs.has(n + 1)) n++;
    return n;
  }

  state(): LedgerState {
    const all = [...this.mine.values(), ...this.theirs.values()];
    const byKey = new Map<string, LedgerEntry>();
    const key = (creator: Side, seq: number) => `${this.canon(creator)}${seq}`;

    for (const p of all) {
      if (p.rec.t !== 'entry') continue;
      if (p.status !== 'accepted') continue;
      const r = p.rec;
      byKey.set(key(p.side, p.seq), {
        creator: p.side,
        seq: p.seq,
        kind: r.kind,
        amount: r.amount,
        total: r.total,
        currency: r.currency ?? 'INR',
        day: p.day - r.dayDelta,
        desc: r.desc,
        group: r.group,
        deleted: false,
        edited: false,
      });
    }

    const changes = all
      .filter((p) => p.status === 'accepted' && p.rec.t !== 'entry')
      .sort((a, b) => this.canon(a.side).localeCompare(this.canon(b.side)) || a.seq - b.seq);
    for (const p of changes) {
      const r = p.rec as EditRec | DeleteRec;
      const other: Side = p.side === 'me' ? 'them' : 'me';
      const target = byKey.get(key(r.targetBySender ? p.side : other, r.targetSeq));
      if (!target || target.deleted) continue;
      if (r.t === 'delete') {
        target.deleted = true;
        continue;
      }
      // An edit is expressed from its creator's point of view; convert the kind
      // when the editor is not the entry's creator.
      if (r.kind !== undefined) target.kind = target.creator === p.side ? r.kind : flipKind(r.kind);
      if (r.amount !== undefined) target.amount = r.amount;
      if (r.dayDelta !== undefined) target.day = p.day - r.dayDelta;
      if (r.desc !== undefined) target.desc = r.desc;
      target.edited = true;
    }

    const entries = [...byKey.values()];
    const balances = new Map<string, number>();
    for (const e of entries) {
      if (e.deleted) continue;
      balances.set(e.currency, (balances.get(e.currency) ?? 0) + signedForMe(e.creator, e.kind, e.amount));
    }

    const pending = new Map<string, number>();
    for (const p of all) {
      if (p.status !== 'pending' || p.rec.t !== 'entry') continue;
      const cur = p.rec.currency ?? 'INR';
      pending.set(cur, (pending.get(cur) ?? 0) + signedForMe(p.side, p.rec.kind, p.rec.amount));
    }
    return { entries, balances, pending };
  }

  /** 16-bit hash of all decisions and resulting balances, identical on both phones when in sync. */
  hash(): number {
    const decided = [...this.mine.values(), ...this.theirs.values()]
      .filter((p) => p.status !== 'pending')
      .map((p) => `${this.canon(p.side)}${p.seq}${p.status === 'accepted' ? '+' : '-'}`)
      .sort();
    const balances = [...this.state().balances.entries()]
      .filter(([, v]) => v !== 0)
      .map(([cur, v]) => `${cur}:${this.iAmA ? v : -v}`) // A's point of view
      .sort();
    return hash16(`${decided.join(',')}|${balances.join(',')}`);
  }
}

function flipKind(kind: Kind): Kind {
  switch (kind) {
    case Kind.THEY_OWE:
      return Kind.I_OWE;
    case Kind.I_OWE:
      return Kind.THEY_OWE;
    case Kind.I_PAID:
      return Kind.THEY_PAID;
    case Kind.THEY_PAID:
      return Kind.I_PAID;
  }
}

/** Positive = the other person owes me. */
function signedForMe(creator: Side, kind: Kind, amount: number): number {
  // From the creator's view, THEY_OWE and I_PAID move money in the creator's favour.
  const creatorFavoured = kind === Kind.THEY_OWE || kind === Kind.I_PAID;
  const favoursMe = creatorFavoured === (creator === 'me');
  return favoursMe ? amount : -amount;
}
