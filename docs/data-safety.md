# Clackpad — Play Store Data Safety form

Reference for completing the Play Console **App content → Data safety** section.
Keep this in sync with the app's actual behaviour; every answer below must stay
true after each release (verify when changing the AI layer or adding any SDK).

## Data collection & sharing

Play counts what an app's **libraries** send as the app's own collection. Re-checked for 4.2.0 against the code, the merged
release manifest and Google's own disclosure for the ML Kit SDKs
(<https://developers.google.com/ml-kit/android-data-disclosure>, read 22 Dec 2026).

| Question | Answer |
|---|---|
| Does your app collect or share any of the required user data types? | **Yes**, through ML Kit (technical data only) |
| Data shared | **None** |

| Data type | Collected | By | Purpose | Optional? | Processed ephemerally? |
|---|---|---|---|---|---|
| App info and performance → **Diagnostics** | Yes | ML Kit: latency, input/output sizes, error codes, feature and app version, device model, OS version, configured languages | Analytics | No (the SDK has no switch) | No |
| **Device or other IDs** | Yes | ML Kit: per-installation identifiers (GenAI, and Firebase installations for Smart Reply and Translate) | Analytics | No | No |
| Everything else, typed text and contacts included | No | | | | |

An earlier version of this sheet answered "No" to everything. That was right about our own code and missed the libraries.
**Which answer to file is the account owner's decision**; the rows above follow Google's instructions to developers.
If ML Kit is ever removed, the answers go back to "No".

### Optional, user-initiated network features (all off until the user turns them on)

Checked against `scripts/audit_network_calls.sh` (its allowlist: `RemoteAi.kt`, `RemoteGif.kt`, `SettingsActivity.kt` model
download, `ExtensionHttp.kt`). Each is HTTPS only (`network_security_config.xml` refuses cleartext).

| Feature | What leaves the device | To whom | When |
|---|---|---|---|
| Bring your own AI (Settings → AI) | The text the user asked the AI to rewrite / complete / translate, plus the user's own API key | The endpoint the user typed | Only after the user switches it on, enters endpoint + key, and taps an AI action |
| Model download (Settings → AI) | Nothing but the GET | `huggingface.co` for the listed models, or the host of the URL the user pasted | Only when the user taps Download |
| Translation packs, handwriting model, Gemini Nano parts | Nothing typed | Google, through ML Kit / AICore | First use of that feature |
| Extension catalog / packages / pages | A plain GET; no text, no identifiers | The catalog source (default `raw.githubusercontent.com`), the package host, hosts an enabled extension declared | Only on a user tap |
| Voice typing | The sound, if the phone has no on-device recognizer | The phone's own speech service | While the user is dictating |

Online GIF search is switched off in the app: Google closed the Tenor API on 30 June 2026 (`RemoteGif.SERVICE_AVAILABLE`).

Bring your own AI sends the user's text to a service the user set up with their own account, on their own tap. Play exempts a
transfer "based on a specific user-initiated action, where the user reasonably expects the data to be shared"; keep the in-app
wording that it is the user's own endpoint.

### Backup and restore

Android Auto Backup / device transfer are on. Excluded (`backup_rules.xml`, `data_extraction_rules.xml`): the user's API keys and
the clipboard history (`clackpad_secrets.xml`), and Analytics & Trends (`analytics.db`, `clackpad_analytics.xml`). Included: settings,
snippets, learned words and notes, so a new phone starts where the old one left off. This is the platform's own backup of the user's
data to the user's own account; the developer receives nothing. See `docs/SECURITY.md` for the full table.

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

- **Is all user data encrypted in transit?** Yes. The only typed text that can leave the device is what the opt-in
  Bring-your-own-AI sends, over HTTPS (`network_security_config.xml` refuses cleartext), and Google says ML Kit's technical data
  is encrypted in transit.
- **Can users request that data be deleted?** No request form: we hold no data. Locally stored items (clipboard history, snippets,
  settings) are removed when the user clears them or uninstalls the app.
- **Committed to Play Families Policy?** Not targeted at children.

## Notes for the reviewer / future maintainer

- All typing, prediction, glide decoding, and AI (Gemini Nano via ML Kit GenAI +
  on-device Smart Reply) run **on-device**. No keyboard input is transmitted by default or by any on-device feature. The one
  exception is the opt-in **Bring your own AI** (off until the user enters their own endpoint and key): when the user taps an AI
  action, the text they chose to rewrite, complete or translate is sent, over HTTPS, to the endpoint they entered, and nowhere else.
- The app declares the `INTERNET` permission, but **input handling never uses it**: no keystroke, prediction, glide or
  on-device AI call sends text over the network. The only path that carries typed text is Bring your own AI.
- The ML Kit GenAI / Smart Reply SDKs may download their **models** from Google
  Play services on-device; this transfers model files, never user text. They also report the technical data in the table at the top.
  **This form describes the one build the repository produces today.**
  `docs/ARCHITECTURE_NOTES.md` §15 describes a `play`/`foss` flavor split
  (a `foss` build without Play Billing or ML Kit), but `app/build.gradle.kts`
  declares no `productFlavors`: there is currently a single variant per build
  type, and it includes Play Billing and ML Kit. If the flavors land, a `foss`
  build only removes things, so this form stays correct for it.
- **Nothing we collect changed when P8.1 (typed-content recovery)
  landed.** That feature does keep verbatim recently-typed text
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
- **Analytics & Trends adds nothing to declare.** It is an opt-in, off-by-default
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
