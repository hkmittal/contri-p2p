# Contri P2P (from scratch)

## Try the Android dry run
Contri splits bills between friends **over plain SMS**. No server, no account, no internet permission: the data stays on each phone.

1. Download `contri-0.1.1-dryrun.apk` from the [releases page](../../releases) (newest at the top) on an Android phone (Android 8 or newer) and open it. Allow installing from your browser/files app when asked; Play Protect may warn because this is a test build.
2. Open Contri, enter your name and **this phone's own number** (with +91 or your country code), and allow the SMS permissions. If the SMS permission is greyed out on Android 13+, open Settings → Apps → Contri → ⋮ → *Allow restricted settings*, then try again.
3. **Both people need the app.** People → Add person (name and mobile number), then add an expense, or make a group (Home → New group). Each action sends a short SMS at your normal SMS rate. The app stops at 50 SMS a day.
4. Everything counts as soon as it arrives. Tap an entry to *Dispute* it; a disputed entry is not counted and the other person sees it.

After the first message or two with a friend, Contri switches to quiet delivery (data SMS), so their messaging app stops showing raw `#C1...` codes. Until then, if a friend's phone shows your message in Google Messages as a chat message instead of SMS, Contri cannot read it. Fix: in that chat open ⋮ → Details → *Only send SMS and MMS messages*, or copy the text and use Settings → *Paste a Contri message*.

Not done yet: groups of three or more, editing or deleting an entry, backup/restore (uninstalling loses your data), scanning bills. Please report anything odd as an issue.

**Start here:** [PLAN.md](PLAN.md) (phases and open decisions) · [docs/SMS-FORMAT-v1.md](docs/SMS-FORMAT-v1.md) (wire format) · `npm test` (19 tests) · `npm run report` (example SMS and sizes). Needs Node 24+, no dependencies.

Code:
- `src/`: TypeScript reference implementation of the SMS protocol; `test/` has its tests, including a lossy-network simulation.
- `test-vectors/v1.json`: exact expected outputs generated from the reference (`npm run vectors`). Any other implementation must reproduce them.
- `android/core`: Kotlin/JVM port of the protocol, used by the Android app. Run its tests with `cd android && ./gradlew :core:test` (JDK 17+; Android Studio's bundled JDK works: `export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"`).

Free-to-run, **offline-only** Splitwise alternative: SMS is the only transport and the app has no internet permission. Separate track from the SplitPro-based version in `../split-pro/`. Nothing here depends on that code.

## Goal
Zero running cost. Phones hold the data; the only shared piece is an optional dumb relay anyone can run for free.

## Decisions so far
> Superseded where it conflicts: since 2026-12-06 the app is offline-only (SMS transport, no relays, servers, ntfy/UnifiedPush or AI). See PLAN.md.

- Android first.
- Receipts: on-device OCR only; save extracted info (merchant, date, items, tax, tip, total). No images stored by us; users share original invoices themselves (e.g. WhatsApp).
- Data: append-only, signed event log per group (ExpenseCreated/Edited/Deleted, PaymentRecorded, MemberAdded...). Balances are always computed, never stored.
- Money: integer minor units (paise/cents), deterministic leftover-paise rule, exchange rate stored inside the expense event, deterministic debt simplification (stable tie-break by member id).
- Ordering: hybrid logical clock + device id.
- Identity: keypair per user; recovery phrase; invite = link/QR containing the group key; placeholder members can be claimed later.
- Sync transports (swappable): (1) QR/Bluetooth/Wi-Fi when together, (2) store-and-forward relay carrying only encrypted events.
- Relay candidates: public Nostr relays, Cloudflare Workers free tier, self-hosted (e.g. the `pop-hmm` box). Verify free-tier limits before relying on any.
- Notifications: ntfy/UnifiedPush or periodic relay polling (no FCM sender server).

## Known P2P issues to design around
Availability (nobody online together), NAT/no TURN, no push, invites without server, data loss/backup, multi-device identity, conflicting edits, member removal/key rotation, schema version skew, flaky public relays, hard-to-debug sync.

## First milestone
Two Android devices sync one group through a relay, with automated tests for the event log, balance math and conflict handling written before any UI.

## Proposed: approval model + SMS transport (2026-12-04)
- Every entry is created by one person and must be **accepted** by the other before it counts. Pending / accepted / rejected states; edits, deletes and repayments need acceptance too.
- Ledger is **pairwise** (A↔B). A group expense becomes one entry per participant; groups are a view. This keeps SMS count at 1 out + 1 back per person.
- Transport: **SMS**, store-and-forward by the carrier, so nobody needs to be online at the same time.
  - One SMS (≤160 GSM-7 chars): human-readable line + compact payload, e.g. `Contri: Harsh added Ice cream ₹120, you owe ₹60. Open app to accept. #C1:<base64>`.
  - Payload (~45 bytes before base64): version, type, event id, timestamp, amount (paise), share, short description, 8-byte HMAC with a pairwise key set up at first contact (QR or first link).
  - ASCII descriptions only in the payload (Unicode drops an SMS to 70 chars).
  - Idempotent event ids; acks; resend on timeout (SMS can be late, duplicated, out of order).
- Two delivery modes:
  1. **Full**: sideloaded APK (GitHub/F-Droid) with SEND_SMS + RECEIVE_SMS + READ_SMS. App sends silently, catches incoming SMS even when closed, rescans inbox on open.
  2. **Play-safe**: no SMS permissions. App opens the SMS app pre-filled (user taps Send); incoming SMS carries an https App Link (free static page) the user taps to import.
- Risks to verify: Google Play restricts SMS permissions to default SMS apps/approved exceptions; newer Android versions may add warnings for sideloaded apps requesting SMS permissions; ~100 SMS/day caps on many Indian plans; dual SIM / number changes; iOS cannot read SMS at all.

## Open questions
- Android only first, or Android + web?
- Tech stack (native Kotlin vs Flutter/React Native; Automerge vs own event log).
- Which relay to start with.
