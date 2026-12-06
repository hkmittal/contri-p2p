// Packs a list of records into as few 160-character SMS as possible.
//
// Greedy and order-preserving (consecutive proposals then cost 1 bit for their seq).
// A human-readable line goes on the first SMS only, and only when the receiver may
// not have the app yet; once they have replied from the app, messages are payload-only.

import { encodeMessage } from './codec.ts';
import { isSafeSms, SMS_LIMIT } from './gsm7.ts';
import type { WireRecord } from './types.ts';

export interface PackOptions {
  day: number;
  keyed: boolean;
  key: Uint8Array;
  /** Human-readable text for the first SMS. Dropped if even one record cannot fit next to it. */
  human?: string;
  limit?: number;
}

function encode(records: WireRecord[], opts: PackOptions, human: string | undefined): string {
  // encodeMessage normalizes records in place; copy so trial encodes have no side effects
  const copy = records.map((r) => ({ ...r }));
  return encodeMessage({ keyed: opts.keyed, day: opts.day, records: copy, human }, opts.key);
}

export function packRecords(records: WireRecord[], opts: PackOptions): string[] {
  const limit = opts.limit ?? SMS_LIMIT;
  const fits = (recs: WireRecord[], human: string | undefined) => isSafeSms(encode(recs, opts, human), limit);

  let human = opts.human;
  if (human !== undefined && records.length > 0 && !fits([records[0]!], human)) human = undefined;

  const out: string[] = [];
  let current: WireRecord[] = [];
  for (const rec of records) {
    const trial = [...current, rec];
    if (fits(trial, human)) {
      current = trial;
      continue;
    }
    if (current.length === 0) throw new RangeError(`record does not fit in one SMS: ${rec.t}`);
    out.push(encode(current, opts, human));
    human = undefined;
    current = [rec];
    if (!fits(current, undefined)) throw new RangeError(`record does not fit in one SMS: ${rec.t}`);
  }
  if (current.length > 0) out.push(encode(current, opts, human));
  return out;
}
