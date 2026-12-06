# Contri SMS format, version 1

Reference implementation: `src/codec.ts`, `src/text.ts`, `src/engine.ts`. Tests: `test/`.
Numbers below come from `node scripts/size-report.ts`.

## Goals
- One SMS = at most **160 GSM-7 characters**. Never multi-part: every part counts against the ~100 SMS/day plan limit, and multi-part headers eat 7 characters per part.
- Spend as few characters as possible per transaction so many transactions share one SMS.
- Be able to change the format later without breaking phones that have not updated.

## Layout

```
[human-readable line ' ']  #C  1  BASE64( MAC:32 | HEADER | RECORD... | zero pad )
```

| Part | Size | Notes |
|---|---|---|
| Human line | optional | Only on the first SMS to someone who may not have the app. GSM-7-safe ASCII: `₹` becomes `Rs`. |
| `#C` | 2 chars | Marker. The payload is found with `#C(.)([A-Za-z0-9+/]+)\s*$`. |
| Version | 1 char | `1`. Outside the blob, so v2 can change *everything* after it (alphabet, header, records). |
| MAC | 32 bits | HMAC-SHA256 truncated, over version char + content bits + content length. |
| Header | 15+ bits | `keyed:1`, `day mod 1024:10`, `record count: varuint(3)` |
| Records | see below | One bit stream, no byte alignment anywhere. |
| Pad | 0-5 bits | Zeros up to a whole base64 character. |

**Base64 alphabet:** standard `A-Z a-z 0-9 + /`, no `=`. Base64url's `-`/`_` was rejected because `_` sits at a different code point in GSM-7 than in ASCII, which risks transcoding errors. `+` and `/` are identical in both.

**Why one bit stream:** byte-aligned fields waste up to 7 bits each. Here a record ends at any bit.

## Number encodings
| Name | Encoding | Examples |
|---|---|---|
| `lenuint(5)` | 5-bit length, then the value without its leading 1 | 0→5 bits, 1→5, 60→10, 120→11, 12000→18, max 2³¹−1 |
| `varuint(k)` | groups of k data bits + continuation bit | dayDelta uses k=2: 0-3 days cost 3 bits |
| amount | `whole:1` + `lenuint(5)`; if whole, value is amount/100 | ₹60 → 11 bits, ₹349.50 → 22 bits |
| seq | `next:1`; if 0, `lenuint(5)` | consecutive proposals in one SMS cost 1 bit for their seq |
| day | 10 bits = day mod 1024 (days since 2026-01-01, IST) | receiver picks the latest day ≤ today+1 with that remainder; 2.8-year window |

## Records (4-bit type)

| Type | Record | Fields | Typical size |
|---|---|---|---|
| 0 | PAIR | X25519 public key (256 bits), name (text) | ~290 bits, first contact only |
| 1 | ENTRY | seq, kind:2, dayDelta, amount, hasTotal, hasCurrency, hasGroup, [total], [currency:8], [group lenuint], desc (text) | 40-60 bits with a dictionary word |
| 2 | EDIT | seq, targetBySender:1, targetSeq, 4 has-flags, [kind] [dayDelta] [amount] [desc] | 30-50 bits |
| 3 | DELETE | seq, targetBySender:1, targetSeq | ~20 bits |
| 4 | ACK | from lenuint, count−1 lenuint: accepts a *range* of the receiver's proposals | ~20 bits for any range |
| 5 | REJECT | seq, reason:3 (other, wrong amount, not mine, duplicate, already settled) | ~15 bits |
| 6 | SYNC | sentCount, recvContig, hash:16, wantDecisions:1 | ~40 bits |
| 7 | RESEND | from, count−1: "send me your proposals in this range again" | ~20 bits |
| 8 | GROUP | group id, name (text): labels the sender's group ids | ~40 bits |
| 9-11 | reserved | a v1 decoder rejects the message | |
| 12-15 | extension | `varuint(6)` bit length + payload: a v1 decoder **skips** unknown ones | |

**Kinds** (from the creator's view): 0 they owe me, 1 I owe them, 2 I paid them back, 3 they paid me back.

## Text (descriptions, names)
Normalized to lowercase ASCII, single spaces, max 40 characters. Both phones store the normalized text, so their data matches exactly. Symbols are 5 bits:

| Symbol | Meaning |
|---|---|
| 0 | end |
| 1 | space after a literal word |
| 2-27 | a-z |
| 28 + 4 bits | digit, or one of `. , - / & '` |
| 29 + 8 bits | dictionary phrase (204 frozen entries: "dinner", "ice cream", "uber", "rent", "goa"...). The space after it is implicit. |
| 30 + 7 bits | any other printable ASCII |
| 31 | reserved |

"ice cream" costs 18 bits (3 characters). The same text spelled out costs 50 bits.

## Security
- Each phone has an X25519 key. PAIR carries it. One key per direction is derived with HKDF, so a message cannot be reflected back to its sender.
- `keyed=0`: MAC with a fixed public key. This only detects corruption; it is used before pairing and is acceptable under the trusted-group assumption.
- `keyed=1`: MAC with the pairwise key. A 32-bit tag; forging one needs about 2³¹ tries, and each try costs an SMS.
- Every SMS is plaintext to the carrier. That is accepted for v1.

## Reliability (no server)
- Proposals are numbered per pair and per creator (1, 2, 3...). Everything is idempotent, so lost, duplicated and reordered SMS are harmless.
- Every flush that sends anything ends with SYNC (about 6 extra characters):
  - if `sentCount` is greater than what I have → I send RESEND for the gap;
  - if `recvContig` is less than what I sent → I resend the missing proposals;
  - if the counts match but the 16-bit decision hashes differ → both sides resend all their accept/reject decisions as ranges.
- Balances are rebuilt from accepted proposals in a canonical order, so both phones agree. Simulation: 4 people, 30% loss, 10% duplicates and random reordering all converge to identical hashes (`test/engine.test.ts`).

## Measured sizes (paired app users)
| Message | Characters |
|---|---|
| First message to a new person (human line + key + entry + sync) | 129 |
| One entry + sync | 24 |
| One entry alone | 19 |
| Accept 1 entry + sync | 19 |
| Accept 25 entries | 14 |
| Sync only | 16 |
| Group share with total and group label | 30 |

Entries per SMS (with sync):

| Entry type | Entries |
|---|---|
| Dictionary word, whole rupees | 18 |
| Two dictionary words, paise | 13 |
| Free text ("birthday gift for ankit"), 2 days ago | 8 |
| Amount only | 27 |

Simulated month: 4 friends, 40 entries, sending immediately. That used 75 SMS in total, about 1.9 per entry including the accept. The busiest person sent 23 SMS in the month, far below 100 a day.

## v1 limits
- Amounts up to 2³¹−1 minor units (₹2.1 crore in paise; larger amounts must be whole rupees).
- Seqs up to 2³¹−1 per pair.
- Descriptions up to 40 characters.
- The 1024-day window for dates.
- 46 currencies.

## How to evolve the format
1. **Small additions:** a new extension record (12-15). Old phones skip it.
2. **Anything bigger:** a new version character (`#C2...`). Old phones see `unsupported-version`, show "update the app", and keep the SMS for later. New phones keep decoding v1 forever.
3. Dictionary and currency tables are frozen per version. New words go into the next version's table.
4. Ideas for v2 are in `../PLAN.md` under "Protocol v2".
