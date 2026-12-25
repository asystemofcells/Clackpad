# Device checks for 4.2.0 (versionCode 173)

Nothing below has been tried on a phone. Do them on your Android phone with the release build from Play's internal or closed
track, over the version you have now. The iPhone list is `docs/IOS_DEVICE_CHECKLIST.md`; the long one is
`docs/MANUAL_TEST_CHECKLIST.md`.

1. **Update over the current Play version.** Settings, learned words, notes, clipboard and API keys are all still there, and the
   keyboard is still selected.
2. **Open Clackpad > Setup.** No "display over other apps" row. In Android's app settings for Clackpad that permission is gone.
3. **Type a few sentences in WhatsApp and in a browser.** Correction, suggestions and glide behave as before.
4. **Turn the phone sideways and type.** The board sits at the bottom, whole, and typing works.
5. **Sideways, tap the two small arrows beside the suggestions.** Left opens GIFs, right opens Emoji; Back returns to typing.
6. **Settings > Keys > Key Height, drag to 0.6, then 2.0.** Upright and sideways: every key stays reachable and the board never
   fills the screen. Then set your usual height.
7. **Settings > Appearance > Chin height, drag to 24, then 200.** The rows stay clear of the navigation bar.
8. **Settings > Advanced > Clackpad Pro.** The button shows Google Play's price in rupees, or "Try Google Play again" if the
   product isn't on sale. It never shows a dollar price. Nothing says "coming soon".
9. **Tap Restore purchase.** A message says what was found.
10. **Settings > GIFs and Stickers.** Your GIFs and stickers are there; the online search and Tenor key are gone.
11. **A password field (any login page).** No suggestions, no AI tab, and nothing you typed appears later in suggestions.
    Then copy a password in your password manager: Clackpad's Clipboard tab does not list it.
12. **Extensions > Browse.** The two extensions list, with icons, and one installs.
