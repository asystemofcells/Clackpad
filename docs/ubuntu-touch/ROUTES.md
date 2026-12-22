# Ubuntu Touch: how Clackpad can reach a phone

## Established

- A Maliit keyboard is a Qt plugin implementing `Maliit::Plugins::InputMethodPlugin`. `maliit-server` looks for plugins in
  one **system** folder (`pkg-config --variable=pluginsdir maliit-plugins` gives `/usr/lib/<triplet>/maliit/plugins`).
- A click installs into its own confined folder and cannot write there. No click hook for keyboards was found, in the
  click tools or elsewhere; the one an earlier version of this repository declared did not exist.
- The stock keyboard's layouts are QML files with a per-language C++ plugin, also in a system folder.

## Routes

| # | Route | Reaches | State |
|---|---|---|---|
| A | **The Clackpad app** (click): the board with its own page, and Copy | Anyone, through OpenStore or a sideloaded click | Built by CI for arm64. Not run on a device |
| B | **The Maliit plugin** on a writable system image | A developer who accepts that a system update removes it | Built by CI for arm64 and packed as an archive. Tested against a pretend server only |
| C | A layout contributed to the stock Lomiri keyboard | Everyone, in the system image | Not written. It could carry Clackpad's key arrangement but not its engine, and needs UBports to accept it |
| D | An Fcitx5 front end in an unconfined click | Unclear | Not looked into |

A is what an ordinary user can have. B is the real keyboard, for the owner's own phone. C is a different, smaller thing.

## Open questions only a device can answer

- Whether Lomiri's `maliit-server` accepts route B's plugin, and how it is chosen as the active keyboard.
- Whether Lomiri places the plugin's window from `registerWindow` alone.
- Whether apps report the text around the caret. Without it corrections still work, but Clackpad cannot tell that the
  caret was moved.
- Ubuntu Touch 24.04 images move to Qt 6. Both routes are built for the 20.04 framework (Qt 5) and would need a port.
