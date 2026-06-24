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
- If analytics, crash reporting, or any networked SDK is ever added, this form
  and `docs/privacy.md` MUST be revisited before release.

## Listing fields

- **Privacy policy URL:** `https://mdhv.xyz/clackpad/privacy`
  (source: `docs/privacy.md`; also linked in-app under Settings → About).
