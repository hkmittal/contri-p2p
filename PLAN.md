# Contri P2P: plan

Free, serverless bill splitting between trusted friends. Data lives on phones. Transactions travel by **SMS** and **count as soon as they're added**; the other person can **dispute** one, which takes it out of both balances.

**No approvals, disputes instead (decided 2026-12-06):** an entry counts as soon as it's created (on the creator's phone right away, on the other phone when the SMS arrives). Entries only need to be synced. Tapping any entry shows a **Dispute** button; a disputed entry stops counting for both people, and the creator sees "X disputes this · not counted". "Undo dispute" counts it again. Groups: join once, then you get everything; any member can dispute an expense. Wire format unchanged: auto-ACK on receipt, a dispute is a REJECT, undo is an ACK. Tested on both phones 03:34–03:35 (₹100 test entry: added on Samsung, auto-counted on Pixel, disputed on Pixel, shown as disputed on Samsung within 2 s).

**Offline-only (decided 2026-12-06):** the app never uses the internet. SMS is the only transport; no servers, relays, cloud, analytics or AI services. The APK has no INTERNET permission, and the build fails if one appears (`app/build.gradle.kts`). Anything that would need a network is out of scope.

Status key: [x] done · [ ] to do · [?] needs a decision

## Phase 0: Protocol v1 reference (done)
- [x] Wire format: 160-character single SMS, bit-packed, base64, version character outside the blob (`docs/SMS-FORMAT-v1.md`)
- [x] Records: PAIR, ENTRY, EDIT, DELETE, ACK (ranges), REJECT (+reason), SYNC, RESEND, GROUP, extension slots
- [x] Text codec: 5-bit symbols + 204-phrase frozen dictionary
- [x] GSM-7 safety: every outgoing SMS checked; ₹ → Rs; no characters that force UCS-2
- [x] Pairing: X25519 + HKDF directional keys, 32-bit MAC
- [x] Pairwise ledger with approval states, canonical replay, edit/delete, 16-bit state hash
- [x] Engine: queues, batching, piggybacked SYNC, loss repair, daily SMS budget
- [x] Tests: 19 passing, including a lossy/duplicating/reordering 4-person simulation
- [x] Size report: 24 characters per entry when paired; up to 18 entries per SMS

## Phase 1: Prove SMS works for real (next, about 1 week)
- [x] Generate test vectors (`test-vectors/v1.json`, `npm run vectors`) from the reference; the Kotlin port is checked against them
- [ ] Fuzz the decoder (random and garbled SMS must never crash it)
- [ ] **Field test with real SIMs** (Jio, Airtel, Vi; needs the user's phones): check that `+`, `/` and `#` arrive unchanged, measure delivery time, check what dual-SIM phones do
- [ ] Check the current Indian SMS caps per plan (100/day?) and whether operator spam filters flag repeated base64-looking SMS
- [ ] Check Android's current rules for sideloaded apps asking for SMS permissions (restricted settings)
- [?] Decide distribution: sideloaded APK first (full automatic SMS) vs Play-safe manual mode

## Field finding: RCS swallows SMS (2026-12-06)
- [x] On the Samsung (Android 17, Google Messages with RCS on), SMS that Contri sent with `SmsManager` reached the other phone **as RCS chat messages**, which only Google Messages can read. Fix for a pair: Google Messages → chat details → "Only send SMS and MMS messages". Fallback built: "Paste a Contri message" (copy the #C1… text, paste, verified like an SMS)
- [ ] Onboarding must explain this and check it: send a test SMS to each new contact and confirm it arrived as SMS (an ACK comes back), else guide the user to the switch
- [ ] Try `SmsManager.sendDataMessage` (binary SMS to an app port): chat apps can't turn it into RCS and it never clutters the inbox. Needs a field test on Jio, Airtel, Vi
- [ ] Ask for delivery reports and show "delivered as SMS" vs "no report" per message

## Phase 2: Android core (about 3-4 weeks)
- [x] Stack: native Kotlin (chosen 2026-12-05); UI toolkit for the app module still open (Jetpack Compose recommended)
- [x] Kotlin port of `src/` in `android/core` (codec, text, crypto with pure-Kotlin X25519, ledger, packer, engine). 12 JUnit tests: byte-identical to the TypeScript reference on all shared vectors (including a 40-step engine scenario), RFC 7748 vectors, lossy-network simulation
- [ ] Android app module (`android/app`) depending on `:core`. The local Gradle cache only holds Kotlin 1.9.22 and AGP 8.3/8.11, so moving to Kotlin 2.x will need a one-time online dependency download
- [ ] Storage: Room/SQLite tables for contacts, proposals and decisions; balances rebuilt from them
- [ ] Identity: key pair in Android Keystore-backed storage; name; phone number entered once
- [ ] Sending: `SmsManager.sendTextMessage`, single part only; SIM picker on dual-SIM phones; delivery reports
- [ ] Receiving: an `SMS_RECEIVED` receiver works while the app is closed; rescan the inbox for `#C1` on every app open (catches anything missed)
- [ ] Notification on an incoming proposal: "Riya: you owe Rs60 for ice cream" with Accept/Reject buttons
- [ ] Contacts: pick from the phone book; numbers normalized to +91 form

## Phase 3: App screens (about 2-3 weeks)
- [ ] Home: balance per person (confirmed, plus pending shown separately)
- [ ] Add entry: amount, description, who owes whom, date, optional total/split
- [ ] Group expense: pick people and split equally/exact/percent. The app creates one pairwise entry per person (one SMS each, batched)
- [ ] Pending inbox: accept / reject with reason; accept all
- [ ] Person detail: history, edits, deletes, settle up ("I paid you back")
- [ ] Outbox status: queued / sent / accepted; "last synced with Riya: 2 days ago"
- [ ] Hindi and other scripts: show them in the app, but send transliterated ASCII (v1 text is ASCII only)

## Phase 3b: Groups (decided 2026-12-06)
Rule: **you accept once, when you join a group.** Expenses inside a group count straight away, with no per-entry Accept. One-to-one entries outside groups still need approval.
- [x] UI with sample data (`android/app`, Groups.kt): group-first dashboard, invite card (Join / Decline), group page (your balance, fewest payments to settle, expenses with "not on X's phone yet", members), add group expense (paid by, split equally between, per-person shares, SMS count against today's budget)
- [x] Group page opens on **who you pay / who pays you** (Mark paid / Got it); every expense, the fewest-payments plan and member balances sit behind "See all N expenses and balances"
- [x] Add expense is one persistent button, centred at the bottom (dashboard, people, group pages)
- [x] Invite reads "Kabir created a group and added you" + “Group name” + members; Join group / Decline
- [x] Group picture: 40 built-in emoji tiles (no image files, nothing downloaded); default comes from the group id so every phone shows the same one; tap to change. Not yet sent to members (needs a protocol field)
- [x] Group stats on the group page, kept after everyone settles: this month / this year / all time; total spent, paid back (settlements in the period), still owed now, your share vs what you paid, spend per month, and highlights only (paid the most, spent the most or "everyone about the same", busiest pair), not a per-person table. Whole rupees
- [x] Year for stats: April–March financial year by default, January–December in Settings
- [ ] Settlements must be recorded as their own records (a pay-back inside a group) so stats can tell "spent" from "paid back"; the wire format has I_PAID/THEY_PAID kinds to carry them
- [x] Two card styles, switch in Settings: "Counts" (expenses · unsynced · people) and "Just names". No generated or AI text (decided 2026-12-06)
- [x] Real groups (first cut, 2026-12-06): "New group" picks a name and members; each member gets the existing GROUP record (random id 1–4095 + name) with the next SMS; the receiver sees "X created a group and added you" with Join / Decline (join is local, no SMS). Entries carry the group id; a group expense is one pairwise entry per person (payer: each other member owes their share; otherwise I owe the payer my share). "Mark paid" / "Got it" record pay-backs in the group. Tested: "Bada Bubu Chota Bubu" created on the Pixel, invite on the Samsung in 4 s, joined
- [ ] GROUP records don't carry the member list yet, so a receiver only knows the inviter; needed for 3+ person groups
- [ ] Group names travel in lowercase (text codec); the app title-cases all-lowercase names for display
- [ ] Protocol: group entries carry the group id (ENTRY already has an optional group field); receivers auto-accept them only if they joined that group and the sender is a member
- [ ] Safety valve: since nothing is approved per entry, add "Dispute" on a group expense (sends a REJECT with a reason) and show who added what
- [ ] Group sync: "unsynced" = an entry not yet acked by a member; reuse ACK ranges per pair
- [ ] Create group, add/remove member (removal needs everyone settled with that person first)
- [ ] SMS cost: an expense paid by you splits into one entry per other member (N−1 SMS, batched per person). Warn before it would exceed the daily cap

## Phase 4: Receipts (about 1-2 weeks)
- [ ] On-device OCR that works with no network: ML Kit's *bundled* text-recognition model (shipped inside the APK, adds a few MB), not the Play-services variant that downloads its model. Prefill amount, merchant and line items
- [ ] Itemized split: assign lines to people. Each person still gets one pairwise entry
- [ ] Share the original invoice through WhatsApp via the Android share sheet. Nothing is stored by us

## Phase 5: Reliability and SMS budget (about 2 weeks)
- [ ] Daily SMS counter; keep a reserve for the user's own SMS (for example the app uses at most 60/day; user setting)
- [ ] Batching window: hold outgoing records for a few minutes, or until the app closes, so entries to the same person share one SMS
- [ ] Priority when over budget: accepts/rejects first, then new entries, then SYNC; the rest waits for tomorrow
- [ ] Periodic SYNC (WorkManager, for example daily) only while something is unconfirmed
- [ ] Rate-limit repair traffic: re-exchange decisions only if a hash mismatch persists across 2 syncs
- [ ] Handle number change, SIM swap and reinstall (see Phase 6)

## Phase 6: Backup and restore (about 1 week)
- [ ] Encrypted export file (to the user's own Drive/WhatsApp/storage); import on a new phone
- [ ] Restore from peers: after reinstall, each friend's phone can resend the whole pair history (RESEND 1..n plus decisions)
- [ ] Recovery phrase for the identity key; re-PAIR flow if the key is lost

## Phase 7: Release (about 1 week)
- [ ] Signed APK on GitHub Releases; F-Droid listing
- [ ] Onboarding: explain SMS permissions and costs honestly
- [ ] Open-source repo hygiene: README, LICENSE (MIT), CONTRIBUTING, protocol spec

## Later: scaling and Protocol v2
The v1 format is deliberately simple. Ideas, roughly by payoff:
- [ ] **Per-pair learned dictionary:** reference a description already used with this person by a short index ("dinner" again → ~6 bits)
- [ ] **Shared fields:** several entries with the same day/kind/description in one SMS send them once
- [ ] **Denser alphabet:** an 81-character GSM-7-safe set instead of base64 (+5.6% capacity), after the field test proves those characters survive
- [ ] **Amount presets / rounding hints** for common values
- [ ] **Three-party debt simplification:** a record that A, B and C must all accept ("A pays C instead of A→B→C")
- [ ] **Groups over 100 people / heavy days:** spread sends across days by priority; let a second SIM share the load; fall back to a QR code shown in person carrying the same payload (the codec is transport-independent)
- [ ] **Other offline transports with the same bytes:** QR code in person, direct Bluetooth/Wi-Fi between phones (only if it needs no internet permission)
- [ ] Encrypt the payload (not just MAC) if the "trusted group" assumption ever changes

## Open decisions
1. [?] Sideloaded APK with automatic SMS (recommended first) vs Play Store manual mode
2. [?] Native Kotlin (recommended) vs cross-platform
3. [?] Daily SMS budget default for the app (proposal: 60, keeping 40 for personal use)
4. [?] Should the human-readable line be sent until the other person replies (current) or always?

## Quiet delivery (data SMS), 2026-12-06
Problem: Google Messages shows its own notification with the raw `#C1...` code for every Contri SMS.
Fix: after a normal SMS to someone who already uses the app, ask once a day with a 1-byte data SMS (probe) to port 5871; if they answer (probe answer), later messages to them go as data SMS, which messaging apps neither show nor store (and RCS cannot carry). Message = kind byte + version char + character count + the base64 characters repacked as 6-bit groups (about 25% smaller, always under 140 bytes, exact round trip). Anyone who does not answer keeps getting normal SMS, so a carrier that blocks data SMS cannot cause silent loss. Settings → "Quiet delivery" turns it off. First-contact messages (with the human-readable line) stay normal SMS.
Tested 6 Dec: conversion round trip on real messages; probe Airtel → Jio and answer Jio → Airtel (about 3 s); quiet messages Airtel → Jio (4 s) and Jio → Airtel (under 1 s). Neither phone got an inbox row or a Google Messages notification for the quiet messages.
