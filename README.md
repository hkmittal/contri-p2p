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

## Goal
Free to run, for good: no server, no account, no internet. Each phone keeps its own copy of the data, and SMS is the only way it moves between phones. The carrier stores and forwards each SMS, so nobody needs to be online at the same time.

## How it works
- **Pairwise ledgers.** Every entry is between two people. A group expense becomes one entry per person, tagged with the group; a group is a view over those entries.
- **No approvals.** An entry counts as soon as it arrives. The other person can *dispute* it, which takes it out of both balances and shows the dispute to both.
- **One SMS per message.** Each message fits in a single 160-character SMS: a compact bit-packed payload (`#C1...`), plus a human-readable line on first contact. Keys are agreed at first contact (X25519) and every message carries a MAC.
- **Self-healing sync.** Every SMS carries a small sync check. If one phone sees the other is missing something, it re-sends it automatically.
- **Quiet delivery.** Once a 1-byte check has worked both ways with a friend, messages to them go as data SMS, which messaging apps neither show nor store. Anyone else keeps getting normal SMS.
- **Money** is kept in paise. Equal splits give leftover paise out by a fixed rule, and the settle-up plan uses the fewest payments.
- **Offline-only, enforced.** The APK has no INTERNET permission, and the build fails if any library adds one. The app sends at most 50 SMS a day per phone.
- **Receipts (later):** on-device OCR only. Contri never stores or sends bill images.

## Known limits
- Android only: iOS apps cannot read SMS.
- Groups of three or more need the member list in the invite (not built yet). No editing or deleting entries yet, and no backup.
- Before quiet delivery starts with a friend, Google Messages may deliver a Contri SMS as an RCS chat message, which Contri cannot read (see the fix above).
- Google Play restricts SMS permissions, so the app is a sideloaded APK for now. See [PLAN.md](PLAN.md) for what is next.
