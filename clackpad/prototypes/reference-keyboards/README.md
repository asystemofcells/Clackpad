# Reference Keyboard Concepts

A responsive Android prototype containing all three supplied visual systems: black deck, white slab, and diamond lattice. Each adapts to portrait and landscape bounds.

Open the folder in Android Studio, let Gradle sync, and run the `app` configuration. The keyboards are custom Kotlin `View` implementations: they draw and hit-test the same rectangular or diamond paths, so the visible cells and touch targets stay aligned at every screen size.

The layouts deliberately preserve the reference geometry:

- Black deck: a ten-column aligned key grid, trackpad, and all four round controls.
- White slab: a strict, unstaggered ten-column matrix with top-left red alternates, bottom-right boxy primary glyphs, and a two-column spacebar below `T/G` and `Y/H`.
- Diamond lattice: true squares rotated 45 degrees, with interleaved alphabet and alternate-symbol rows.

`preview/index.html` is the browser comparison surface for all three styles in both orientations.

This is currently an in-app keyboard demo, not a system-wide IME. The custom views are isolated so they can be moved into an `InputMethodService` after the visual layouts are approved.
