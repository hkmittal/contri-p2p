// Wire records of protocol v1. All seqs are per-pair, per-creator counters starting at 1.
// "Proposals" (entry, edit, delete) each take the creator's next seq and need the
// other person's accept/reject before they count.

/** Who owes whom, from the point of view of the person who created the entry. */
export const Kind = {
  /** The other person owes me (I paid for something of theirs). */
  THEY_OWE: 0,
  /** I owe the other person (they paid for something of mine). */
  I_OWE: 1,
  /** I paid the other person back (settle-up). */
  I_PAID: 2,
  /** The other person paid me back (settle-up). */
  THEY_PAID: 3,
} as const;
export type Kind = (typeof Kind)[keyof typeof Kind];

export const RejectReason = {
  OTHER: 0,
  WRONG_AMOUNT: 1,
  NOT_MINE: 2,
  DUPLICATE: 3,
  ALREADY_SETTLED: 4,
} as const;

export const RecordType = {
  PAIR: 0,
  ENTRY: 1,
  EDIT: 2,
  DELETE: 3,
  ACK: 4,
  REJECT: 5,
  SYNC: 6,
  RESEND: 7,
  GROUP: 8,
  // 9..11 reserved: a v1 decoder rejects the message.
  // 12..15 extension records: length-prefixed, a decoder that does not know them skips them.
} as const;

export interface PairRec {
  t: 'pair';
  /** X25519 public key, 32 bytes. */
  pub: Uint8Array;
  name: string;
}

export interface EntryRec {
  t: 'entry';
  seq: number;
  kind: Kind;
  /** Days before the message's day (0 = same day). */
  dayDelta: number;
  /** What the other side of this pair owes / is owed, in minor units (paise). */
  amount: number;
  /** Optional full bill amount, for context ("your share of 2400"). */
  total?: number;
  /** ISO code; absent = INR. */
  currency?: string;
  /** Sender-local group id, labelled by a GROUP record. */
  group?: number;
  desc: string;
}

export interface EditRec {
  t: 'edit';
  seq: number;
  /** true: the target entry was created by the sender of this edit. */
  targetBySender: boolean;
  targetSeq: number;
  kind?: Kind;
  dayDelta?: number;
  amount?: number;
  desc?: string;
}

export interface DeleteRec {
  t: 'delete';
  seq: number;
  targetBySender: boolean;
  targetSeq: number;
}

/** Accepts the receiver's proposals from..from+count-1. */
export interface AckRec {
  t: 'ack';
  from: number;
  count: number;
}

/** Rejects one of the receiver's proposals. */
export interface RejectRec {
  t: 'reject';
  seq: number;
  reason: number;
}

/** State summary, piggybacked on messages. Lets both sides detect loss cheaply. */
export interface SyncRec {
  t: 'sync';
  /** How many proposals I have created (my seqs 1..sentCount exist). */
  sentCount: number;
  /** I have received all of your proposals 1..recvContig. */
  recvContig: number;
  /** 16-bit hash of the decided state; equal on both sides when in sync. */
  hash: number;
  /** Please resend all your accept/reject decisions. */
  wantDecisions: boolean;
}

/** Please resend your proposals from..from+count-1. */
export interface ResendRec {
  t: 'resend';
  from: number;
  count: number;
}

export interface GroupRec {
  t: 'group';
  id: number;
  name: string;
}

/** Extension record (types 12..15). Unknown ones are skipped by older decoders. */
export interface ExtRec {
  t: 'ext';
  type: number;
  bits: number[];
}

export type Proposal = EntryRec | EditRec | DeleteRec;
export type WireRecord = PairRec | EntryRec | EditRec | DeleteRec | AckRec | RejectRec | SyncRec | ResendRec | GroupRec | ExtRec;

export function isProposal(r: WireRecord): r is Proposal {
  return r.t === 'entry' || r.t === 'edit' || r.t === 'delete';
}
