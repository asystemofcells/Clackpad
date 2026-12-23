# Ubuntu Touch: how Clackpad can reach a phone

## Established

- A Maliit keyboard is a Qt plugin implementing `Maliit::Plugins::InputMethodPlugin`. `maliit-server` looks for plugins in
  one **system** folder (`pkg-config --variable=pluginsdir maliit-plugins` gives `/usr/lib/<triplet>/maliit/plugins`).
- A click installs into its own confined folder and cannot write there. No click hook for keyboards was found, in the
  click tools or elsewhere; the one an earlier version of this repository declared did not exist.
- The stock keyboard's layouts are QML files with a per-language C++ plugin, also in a system folder.

What a confined click may do, read in the sources of UBports (December 2026):

- **Clipboard.** `lomiri-content-hub` hands out the clipboard only to the surface that has the focus
  (`Service::verifiedSurfaceIsFocused`). So the app's clipboard history holds what is copied in Clackpad and the last thing
  copied elsewhere before coming back to it, never everything. An unconfined program is let through when it names no
  surface; whether that covers the plugin is open.
- **Vibration.** `apparmor-easyprof-ubuntu` lets every app call `com.lomiri.hfd.Vibrator`. Whether the phone buzzes is
  only known from the answer, so the switch goes back when the call is refused.
- **Sharing.** Handing a text or a file to another app needs the policy group `content_exchange_source` beside
  `content_exchange`. Both are common groups that the OpenStore accepts without a manual review.

## Routes

| # | Route | Reaches | State |
|---|---|---|---|
| A | **The Clackpad app** (click): notes with the Clackpad board, Copy and Share | Anyone, through OpenStore or a sideloaded click | Built by CI for arm64. Not run on a device |
| B | **The Maliit plugin** on a writable system image | A developer who accepts that a system update removes it | Built by CI for arm64 and packed as an archive. Tested against a pretend server only |
| C | A layout contributed to the stock Lomiri keyboard | Everyone, in the system image | Not written. It could carry Clackpad's key arrangement but not its engine, and needs UBports to accept it |
| D | An Fcitx5 front end in an unconfined click | Unclear | Not looked into |

A is what an ordinary user can have. B is the real keyboard, for the owner's own phone. C is a different, smaller thing.
B uses the settings, learned words and snippets of A, from `~/.config/clackpad.mdhv/`; snippets are made in A.

## Open questions only a device can answer

- Whether Lomiri's `maliit-server` accepts route B's plugin, and how it is chosen as the active keyboard.
- Whether Lomiri places the plugin's window from `registerWindow` alone.
- Whether apps report the text around the caret. Without it corrections still work, but Clackpad cannot tell that the
  caret was moved.
- Whether `maliit-server` may read the app's folder and the clipboard.
- Ubuntu Touch 24.04 images move to Qt 6. Both routes are built for the 20.04 framework (Qt 5) and would need a port.
