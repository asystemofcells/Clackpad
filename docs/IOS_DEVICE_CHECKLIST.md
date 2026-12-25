# iOS device checklist (owner-only; nothing here has been run)

Everything below is NEEDS-DEVICE-VALIDATION. Devices on record: iPhone 12 mini, iPad Pro M4.
Record results in this file with the iOS version and date.

1. Build: run `.github/workflows/ios.yml` (or Xcode on a Mac). Note any compile error verbatim.
2. Install on device (needs an Apple Developer account; the unsigned archive must be signed first).
3. Settings > General > Keyboard > Keyboards > Add New Keyboard > Clackpad. Type once without "Allow Full Access", then turn it on.
4. Type in Notes and Messages: letters, shift, symbols pages, numeric pad in a phone-number field, backspace, return.
5. Autocorrect: "teh " becomes "the ", "cant " becomes "can’t ", "actaully " becomes "actually "; "lol " is left alone; "hello. w" capitalises.
6. Double space becomes ". ". Suggestions strip shows prefix matches; tapping one inserts it.
7. Glide typing: draw a word; check it commits a sensible word and does not crash.
8. Move the caret mid-word by tapping elsewhere; confirm no "wI'll"-style corruption (selectionDidChange reset).
9. Memory: with Xcode Instruments or the memory gauge, watch the extension while the 119k-word dictionary loads; it must not be jetsammed (the ceiling is unverified).
10. Globe key switches keyboards. Upright: the portrait board; sideways: the landscape console; iPad too, also in split view. (The orientation test was changed without a device.)
11. Haptics, clipboard history, GIF and sticker copying start working with Full Access. When you copy text in another app, note whether iOS asks "Allow Paste" each time the keyboard sees it.
12. Secure fields (passwords) fall back to the system keyboard, as iOS requires.
13. Dark mode, Dynamic Type, and VoiceOver on keys.
