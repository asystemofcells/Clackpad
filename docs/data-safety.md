# Clackpad — Play Store Data Safety form

Reference for completing the Play Console **App content → Data safety** section.
Keep this in sync with the app's actual behaviour; every answer below must stay
true after each release (verify when changing the AI layer or adding any SDK).

## Data collection & sharing

| Question | Answer |
|---|---|
| Does your app collect or share any of the required user data types? | **No** |
| Data collected | **None** |
| Data shared | **None** |

Because nothing is collected or shared, most of the form collapses to "No".

### Extensions (Settings → Extensions)

User-initiated network requests only: the public extension catalog (`index.json`),
extension packages the user chose to install, a link the user pasted, and
host-allowlisted fetches by an extension page the user enabled. These are plain GET
requests carrying no user data, no identifiers and no typed text, so the answers
above are unchanged. Extensions never run inside the keyboard process, install
switched off, and receive typed text only on a user tap with an explicit permission
and never in password / incognito / never-learn fields. The client is the single
class `ExtensionHttp.kt`, on the `scripts/audit_network_calls.sh` allowlist with
its justification.

## Security practices

- **Is all user data encrypted in transit?** N/A — no data is transmitted.
- **Can users request that data be deleted?** N/A — no data is collected or
  stored off-device. Locally stored items (clipboard history, snippets,
  settings) are removed when the user clears them or uninstalls the app.
- **Committed to Play Families Policy?** Not targeted at children, but collects
  no data regardless.

## Notes for the reviewer / future maintainer

- All typing, prediction, glide decoding, and AI (Gemini Nano via ML Kit GenAI +
  on-device Smart Reply) run **on-device**. No keyboard input is transmitted.
- The app declares **no INTERNET permission for input handling** and performs no
  network calls with user text.
- The ML Kit GenAI / Smart Reply SDKs may download their **models** from Google
  Play services on-device; this transfers model files, never user text.
  **This form describes the `play` store flavor.** The `foss` flavor (for
  F-Droid/non-Play stores) ships without Play Billing or any ML Kit SDK at
  all — see `docs/ARCHITECTURE_NOTES.md` §15 — so for that build the only
  possible model download is the pre-existing, user-initiated MediaPipe
  `.task` download, already covered by the sentence above about no data
  being collected or shared.
- **"Data collected: None" was re-verified when P8.1 (typed-content recovery)
  landed, and still holds.** That feature does keep verbatim recently-typed text
  — so it is worth stating explicitly why it does not change this form rather
  than leaving the next auditor to re-derive it. It is **off by default**;
  everything it holds lives in the IME process's **memory only** (never
  SharedPreferences, never a file, never `localStorage`), so it is not even
  included in the app's own settings export, let alone transmitted; it is
  capped at 5 entries with a 1- or 5-minute expiry (enforced by a scheduled
  sweep, not only lazily on the next use, so the expiry is real wall-clock
  retention rather than an upper bound on visibility) and is erased on IME
  restart; it is scoped to the app it was typed in, so it is not readable from
  any other app; and it is never populated at all while a password, incognito,
  or user-marked-incognito field is focused. Nothing leaves the device and nothing
  is persisted, so there is no "collected" or "shared" data type to declare.
  See `docs/ARCHITECTURE_NOTES.md` §11.7 and `docs/privacy.md`.
- **"Data collected: None" was re-checked when Analytics & Trends landed, and still holds.** It is an opt-in, off-by-default
  screen that keeps aggregated counts (and, behind a second switch, counts per word per day) in a private on-device database
  (`analytics.db`) that is excluded from Auto Backup and device transfer, never read by any SDK, never transmitted, and never
  recorded in password / incognito / no-suggestions fields or never-learn / force-incognito apps. The user can export it or
  delete it; the export is a file the user saves or shares by their own action. Nothing leaves the device without that action,
  so there is no "collected" or "shared" data type to declare. The manifest gained **no permission** (only a `<queries>`
  entry for launcher apps, to show app names; not `QUERY_ALL_PACKAGES`, not usage access). See `docs/ANALYTICS.md`.
- If analytics that LEAVE the device, crash reporting, or any networked SDK is ever added, this form
  and `docs/privacy.md` MUST be revisited before release.

## Listing fields

- **Privacy policy URL:** `https://asystemofcells.com/privacy`
  (source: `docs/privacy.md`; also linked in-app under Settings → About).
