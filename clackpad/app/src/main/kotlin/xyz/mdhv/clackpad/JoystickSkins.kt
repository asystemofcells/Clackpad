package xyz.mdhv.clackpad

/**
 * item9 — the six selectable `joy_style` skins (SettingsActivity's
 * `joyStyleScroller`: metal_amber/reactor/analog/halo/metal_green/chrome),
 * ported from keyboard.html's `.cpjoy.js-*` CSS (~2586-2674). ANDROID-FREE
 * (same discipline as [SkinTokens]) — [NativeJoystick] is the only consumer.
 *
 * Each skin here is reduced to what a single generic zone/[rings]/nub/
 * chevron Canvas layout needs: the zone's own radial-gradient hi/mid/lo
 * stops, 0+ concentric [JoystickRing] layers between the zone and the nub
 * (metal's dark "funnel", reactor's warm "well", halo's black+magenta rings
 * — CSS's own `.funnel`/`.well`/`.ring-k`/`.ring-m`), the nub's own hi/mid/lo
 * stops and its size AS A FRACTION OF THE ZONE (each skin's nub/zone ratio
 * varies a lot — chrome's nub is ~68% of its zone, metal's is ~39%), and the
 * chevron accent/rest colours. This still is NOT each skin's exact art
 * (metal's four dot rivets, reactor's textured "well" highlight, halo's own
 * ring-w/ring-ki bands folded into just [rings]' two dominant ones, chrome's
 * conic-gradient knurling) — see [NativeJoystick]'s own class doc for why
 * that finer detail is a deliberate, reported scope cut rather than an
 * oversight; the ring/nub-ratio pass below closes the far bigger gap the
 * first cut of this file had (missing structural LAYERS entirely, not just
 * their fine texture — see the item9 SBS re-run for the before/after).
 */
data class JoystickRing(val radiusRatio: Float, val hi: Int, val mid: Int, val lo: Int)

data class JoystickSkin(
    val id: String,
    /** `.js-zone`'s own radial-gradient stops (outer bowl). */
    val zoneHi: Int, val zoneMid: Int, val zoneLo: Int,
    /** Concentric layers between the zone and the nub, OUTER to INNER —
     *  `.funnel`/`.well`/`.ring-k`+`.ring-m` — empty for skins with none
     *  (analog, chrome: CSS's own `inner` markup is just the nub, no
     *  wrapping div at all). */
    val rings: List<JoystickRing>,
    /** `.js-nub`'s own radial-gradient stops (the deflectable stick head). */
    val nubHi: Int, val nubMid: Int, val nubLo: Int,
    /** nub diameter ÷ zone diameter — CSS's own per-skin ratio (not a
     *  uniform fraction: metal ~0.39, analog ~0.475, chrome ~0.68). */
    val nubRatio: Float,
    /** `.chev.active` colour (`--accent`/hardcoded per skin) — past the
     *  [NativeJoystick] 0.16 deflection threshold. */
    val accent: Int,
    /** `--chev-rest` — the chevron's undeflected/inactive colour. */
    val chevRest: Int,
    /** round6 item2 — the innermost ring's own SECOND, off-centre
     *  radial-gradient layer (`.js-reactor .well`'s bottom-lit warm glow,
     *  `radial-gradient(62% 64% at 50% 96%, rgba(255,248,236,.95)…)`), null
     *  for every skin whose ring(s) are a single centred gradient. This is
     *  the one thing [NativeJoystick]'s generic per-ring 3-stop model can't
     *  express on its own — see that class's own doc. */
    val wellGlow: Int? = null,
    /** item9 audit follow-up — `.js-reactor .well`'s own
     *  `repeating-linear-gradient(90deg,…0px,…2px,…4px,…6px)` grille (vertical
     *  hairlines every 6 kit-px across the well), true for reactor only. */
    val grille: Boolean = false,
    /** item9 audit follow-up — `.js-metal .dot.d-t/.d-b/.d-l/.d-r`, the four
     *  small rivet dots on the metal skins' nub (top/bottom/left/right at
     *  27%/73% of the nub box), true for metal_amber/metal_green only. */
    val rivets: Boolean = false,
)

object JoystickSkins {
    private fun c(s: String) = SkinTokens.hex(s)

    /** `.js-metal-amber` (~2587-2608): light brushed-silver zone, a dark
     *  "funnel" ring (~2592, 128÷158 of the zone), near-white nub, amber accent. */
    val METAL_AMBER = JoystickSkin(
        "metal_amber",
        zoneHi = c("#eaecee"), zoneMid = c("#d6dade"), zoneLo = c("#c4c9ce"),
        rings = listOf(JoystickRing(128f / 158f, c("#5a5e64"), c("#2b2e33"), c("#0b0e11"))),
        nubHi = c("#ffffff"), nubMid = c("#f0f2f4"), nubLo = c("#c6c9cd"),
        nubRatio = 62f / 158f,
        accent = c("#f6a53c"), chevRest = c("#b0b4b8"),
        rivets = true,
    )

    /** `.js-metal-green` (~2589-2609/2594): same brushed-silver family, but
     *  the funnel ring is LIGHT (not dark like amber's — CSS line 2594),
     *  lime accent. */
    val METAL_GREEN = JoystickSkin(
        "metal_green",
        zoneHi = c("#f6f6f6"), zoneMid = c("#e6e6e6"), zoneLo = c("#d6d6d6"),
        rings = listOf(JoystickRing(128f / 158f, c("#c6c6c6"), c("#8f8f8f"), c("#3a3a3a"))),
        nubHi = c("#ffffff"), nubMid = c("#f7f7f7"), nubLo = c("#d7d7d7"),
        nubRatio = 62f / 158f,
        accent = c("#a3cf2f"), chevRest = c("#bfbfbf"),
        rivets = true,
    )

    /** `.js-reactor` (~2611-2621): dark gunmetal zone, a warm dark "well"
     *  ring (~2615, 126÷160) with its own bottom-lit `rgba(255,248,236,.95)`
     *  glow ([wellGlow] — round6 item2, this skin's single most recognisable
     *  feature and the biggest gap in the old flat-ring render), gunmetal
     *  nub, warm amber-glow accent. */
    val REACTOR = JoystickSkin(
        "reactor",
        zoneHi = c("#33363f"), zoneMid = c("#2a2d36"), zoneLo = c("#191c24"),
        rings = listOf(JoystickRing(126f / 160f, c("#3a2818"), c("#1c130a"), c("#0c0805"))),
        nubHi = c("#4b4e58"), nubMid = c("#33363f"), nubLo = c("#14161b"),
        nubRatio = 70f / 160f,
        accent = c("#f2c463"), chevRest = c("#9c7f3e"),
        wellGlow = c("#fff8ec"),
        grille = true,
    )

    /** `.js-analog` (~2623-2635) — the DEFAULT (`joy_style`'s own fallback):
     *  dark slate zone, NO middle ring (the nub sits straight in the zone,
     *  same as the CSS's own `inner` markup for this style), white-glow accent. */
    val ANALOG = JoystickSkin(
        "analog",
        zoneHi = c("#2c353d"), zoneMid = c("#222a31"), zoneLo = c("#0d1115"),
        rings = emptyList(),
        nubHi = c("#3d474f"), nubMid = c("#2d363e"), nubLo = c("#0f1418"),
        nubRatio = 76f / 160f,
        accent = c("#ffffff"), chevRest = c("#c6cfd5"),
    )

    /** `.js-halo` (~2637-2654): light dimple zone with two of its four
     *  concentric rings kept (ring-k's near-black band and ring-m's magenta
     *  band — the two that actually read at a glance; ring-w/ring-ki are
     *  close enough in tone to the zone/nub they sit beside to fold into
     *  them without changing the silhouette much), teal accent. */
    val HALO = JoystickSkin(
        "halo",
        zoneHi = c("#e0e2e4"), zoneMid = c("#d3d5d7"), zoneLo = c("#c6c8ca"),
        rings = listOf(
            JoystickRing(104f / 152f, c("#141416"), c("#0d0d0f"), c("#050506")),
            JoystickRing(92f / 152f, c("#f8a0d0"), c("#e0208c"), c("#96206e")),
        ),
        nubHi = c("#ffffff"), nubMid = c("#e7e9eb"), nubLo = c("#d5d7d9"),
        nubRatio = 66f / 152f,
        accent = c("#3ecabd"), chevRest = c("#a2aca6"),
    )

    /** `.js-chrome` (~2656-2674): polished chrome zone (conic knurling
     *  approximated here as a flat metallic gradient) with NO middle ring —
     *  its nub is unusually LARGE relative to its zone (~68%, vs ~39-48%
     *  everywhere else), which is most of what makes it visually distinct
     *  from analog at this generic-layout level of detail. Sets no
     *  `--chev-rest` override, so it inherits the base `.chev`'s own
     *  `var(--chev-rest,#a9adb3)` default. */
    val CHROME = JoystickSkin(
        "chrome",
        zoneHi = c("#c8c8c8"), zoneMid = c("#b4b4b4"), zoneLo = c("#a0a0a0"),
        rings = emptyList(),
        nubHi = c("#6a6a6a"), nubMid = c("#2a2a2a"), nubLo = c("#141414"),
        nubRatio = 118f / 174f,
        accent = c("#05fed6"), chevRest = c("#a9adb3"),
    )

    private val BY_ID = listOf(METAL_AMBER, METAL_GREEN, REACTOR, ANALOG, HALO, CHROME).associateBy { it.id }

    /** Resolves a `joy_style` pref value; unknown/blank falls back to
     *  "analog" — the SAME default [KbConfig]'s own JSON builder uses. */
    fun byId(id: String?): JoystickSkin = BY_ID[id] ?: ANALOG
}
