# host-contract

The JS-callable surface that `keyboard.html` expects from its host, written down once so
every non-Android host (the iOS keyboard extension, Linux desktop, Ubuntu Touch companions)
can implement and test against the same list. Node only, no dependencies, no network, no
listener. Its own `package.json`, so the root `npm test` is unchanged.

- `inventory.mjs` parses the `@JavascriptInterface` methods of `HorizKeebService.kt` (the
  real bridge) and `PreviewBridge.kt` (the Settings preview) and the method rows of
  `docs/BRIDGE.md`. `npm run inventory` prints the counts.
- `host-contract.json` has one row per method: arguments and result (cross-checked against
  the Kotlin), class (command, hot-path read, panel-time read, action-with-result),
  capability name, and a privacy block. Classes, capabilities and privacy flags are authored;
  the test keeps the rest honest.
- `test/contract.test.js` fails when an annotated method is missing from the contract or
  from `docs/BRIDGE.md`, when a contract row is stale, or when the signatures drift.

Run: `cd host-contract && npm test`.

Scope: K0.1 and K0.2 of `docs/PORTING_PLAN.md` only. The adapter, asset base and capability
flags in `keyboard.html` (K0.4 to K0.6), the virtual-host harness (K0.3) and the egress and
privacy matrices (K0.8, K0.9) are not built. `GameActivity.kt` has a separate four-method
bridge for the game page; it is reported by the inventory and is not part of this contract.

The measured count is 88 methods on the real bridge (the earlier "64" in `docs/BRIDGE.md`
was a narrative tally that missed 22), and 89 on the preview bridge (main grew it from 49 to mirror the real one), 93 distinct names in all.

## OWNER_STEPS (Apple work, later)

Nothing here needs an Apple account, and nothing in this repo builds for Apple yet. When you
decide to proceed with the iOS keyboard (OQ-6, plan section 8 Q8) the owner-only steps are:

1. Add the bundle id row to `NAMES.md` in Personal-Tracker, then enrol in the Apple Developer
   Program and pick the delivery route (OQ-2).
2. Get a Mac with Xcode, and run spikes IOS.1 (extension memory) and IOS.2 on the iPad Pro M4.
3. Add a `LICENSE` and a privacy statement before any store listing.
4. Provide signing identities and App Store Connect access; no signing secrets belong in this repo.
