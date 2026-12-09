# Ubuntu Touch keyboard: delivery routes, investigated 2026-11-17

Question: how can Clackpad be the on-screen keyboard on Ubuntu Touch, as native as possible?
Owner request 2026-11-17 overrides the plan's "no-port" proposal for scope. Native-only ruling
still binds: no Waydroid, no web substitute presented as the keyboard.

## What was established from real artifacts (BUILT-HERE)

- `maliit-framework-dev` 2.3.0 (Ubuntu 24.04 apt) headers: a Maliit plugin is a Qt plugin
  implementing `Maliit::Plugins::InputMethodPlugin` (IID `org.maliit.plugins.InputMethodPlugin/1.1`)
  returning an `MAbstractInputMethod`. `ubuntu-touch/src` compiles, links and `QPluginLoader`-loads
  against those headers. `pkg-config --variable=pluginsdir maliit-plugins` gives
  `/usr/lib/<triplet>/maliit/plugins`, a **system** directory.
- The stock `maliit-keyboard` 2.3.1 package (downloaded and unpacked, not installed) is the
  upstream of Lomiri's keyboard. A layout there is a QML file `keyboard2/languages/<lang>/Keyboard_<lang>.qml`
  (`import MaliitKeyboard 2.0`, `KeyPad { ... CharKey { label; shifted; extended } }`) plus a per-language
  Qt plugin (`lib<lang>plugin.so`) and a word database, all under `/usr/lib/<triplet>/maliit/keyboard2/languages/`.
  Also a system directory. (Lomiri's own fork, `lomiri-keyboard`, was not obtainable from apt here; its
  layout is assumed, not verified, to follow the same shape.)

## What is NOT established

That Lomiri's `maliit-server` loads a plugin delivered by a click, or that a `maliit` click hook exists.
The earlier branch's manifest used one; no source for it was found. Click packages install under a
confined per-app prefix, not into `/usr/lib/<triplet>/maliit/plugins`. Treat the click route as false
until a device shows otherwise.

## Routes, most native first

| # | Route | What it is | Delivery | State |
|---|---|---|---|---|
| A | Standalone Maliit plugin (this repo, `ubuntu-touch/`) | Our own keyboard with our own typing core | Copy `libclackpad-maliit-plugin.so` into the Maliit plugin dir, QML/data into `/usr/share/clackpad`, on a device with a **writable rootfs** (`clickable writable-image` / remount rw). Developer sideload, not store-installable. Then pick it as the active Maliit plugin (mechanism on Lomiri unverified) | Compiles here. Never loaded by a real maliit-server |
| B | Upstream-style layout contribution | A `Keyboard_xx.qml` layout for lomiri-keyboard, merged upstream | Merge request to UBports; ships in the system image | Not written: needs the Lomiri tree and MaliitKeyboard QML types to lint; and a layout cannot carry Clackpad's autocorrect (that lives in the language plugin's C++ engine). Would be a layout contribution, not Clackpad |
| C | Fcitx5 addon via OpenStore | Fcitx5 front end with our typing engine | Privileged/unconfined click; plan notes it as a beta route | Not investigated beyond the plan's note; nothing written |

Recommendation: A is the only route with working code today and is useful for a developer-mode owner;
it must be described as "developer sideload" everywhere. B is the route that would reach ordinary
users but is a different, smaller thing. C needs a spike on a device first.

## Why not a webapp/companion click here

The plan's Studio/dictionary companions need the K0 host contract and a web build, and the native-only
ruling excludes presenting them as the keyboard. They are out of scope for this stage and would be
labelled "companion, not a port" if built.
