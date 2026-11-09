package xyz.mdhv.clackpad

/** A gradient ramp: stop positions in design units (u) and ARGB colours. */
internal class Ramp(val pos: FloatArray, val argb: IntArray)

/**
 * GENERATED from the keypad's reference page (the CSS gradients of the round-key keypad, one 600u panel): every stop is
 * the page's own, `transparent` stops resolved to the neighbouring colour at alpha 0 (what CSS's premultiplied
 * interpolation gives). Radial ramps are radii from the centre; [CAP] is a vertical ramp down the 68.046u cap.
 */
internal object NumpadArt {
    val STAGE = Ramp(floatArrayOf(0.000f, 30.000f, 60.000f, 90.000f, 120.000f, 150.000f, 180.000f, 210.000f, 240.000f, 270.000f, 300.000f, 330.000f, 360.000f, 390.000f, 420.000f, 450.000f, 480.000f),
        intArrayOf(0xFF5C5C5C.toInt(), 0xFF5B5B5B.toInt(), 0xFF5A5A5A.toInt(), 0xFF575757.toInt(), 0xFF545454.toInt(), 0xFF505050.toInt(), 0xFF4C4C4C.toInt(), 0xFF474747.toInt(), 0xFF434343.toInt(), 0xFF3F3F3F.toInt(), 0xFF3B3B3B.toInt(), 0xFF383838.toInt(), 0xFF353535.toInt(), 0xFF333333.toInt(), 0xFF313131.toInt(), 0xFF303030.toInt(), 0xFF2F2F2F.toInt()))
    val KEY = Ramp(floatArrayOf(0.000f, 29.000f, 30.000f, 31.000f, 32.000f, 33.000f, 34.000f, 35.000f, 36.000f, 37.000f, 38.000f, 39.000f, 40.000f, 41.000f, 42.000f, 43.000f, 44.000f, 45.000f, 46.000f, 47.000f, 48.000f, 49.000f, 50.000f),
        intArrayOf(0x00191919.toInt(), 0x00191919.toInt(), 0xFF191919.toInt(), 0xFF0C0C0C.toInt(), 0xFF000000.toInt(), 0xFF000000.toInt(), 0xFF212121.toInt(), 0xFF181818.toInt(), 0xFF111111.toInt(), 0xFF141414.toInt(), 0xFF1E1E1E.toInt(), 0xFF272727.toInt(), 0xFF272727.toInt(), 0xFF2F2F2F.toInt(), 0xFF2E2E2E.toInt(), 0x98252525.toInt(), 0x72252525.toInt(), 0x5C252525.toInt(), 0x24252525.toInt(), 0x16252525.toInt(), 0x00252525.toInt(), 0x00252525.toInt(), 0x00252525.toInt()))
    val TD = Ramp(floatArrayOf(0.000f, 29.000f, 30.000f, 31.000f, 32.000f, 33.000f, 34.000f, 35.000f, 36.000f, 37.000f, 38.000f, 39.000f, 40.000f, 41.000f, 42.000f, 43.000f, 44.000f, 45.000f, 46.000f, 47.000f, 48.000f, 49.000f, 50.000f),
        intArrayOf(0x00000000.toInt(), 0x00000000.toInt(), 0x00000000.toInt(), 0x65000000.toInt(), 0xC4000000.toInt(), 0xFF000000.toInt(), 0xF1000000.toInt(), 0x9C000000.toInt(), 0x00000000.toInt(), 0x00000000.toInt(), 0x25000000.toInt(), 0x59000000.toInt(), 0x66000000.toInt(), 0x75000000.toInt(), 0x2F000000.toInt(), 0x00000000.toInt(), 0x00000000.toInt(), 0x00000000.toInt(), 0x00000000.toInt(), 0x00000000.toInt(), 0x00000000.toInt(), 0x01000000.toInt(), 0x00000000.toInt()))
    val TL = Ramp(floatArrayOf(0.000f, 29.000f, 30.000f, 31.000f, 32.000f, 33.000f, 34.000f, 35.000f, 36.000f, 37.000f, 38.000f, 39.000f, 40.000f, 41.000f, 42.000f, 43.000f, 44.000f, 45.000f, 46.000f, 47.000f, 48.000f, 49.000f, 50.000f),
        intArrayOf(0x00FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x34FFFFFF.toInt(), 0x1CFFFFFF.toInt(), 0x05FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x08FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x08FFFFFF.toInt(), 0x0AFFFFFF.toInt(), 0x06FFFFFF.toInt(), 0x03FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x00FFFFFF.toInt()))
    val BD = Ramp(floatArrayOf(0.000f, 29.000f, 30.000f, 31.000f, 32.000f, 33.000f, 34.000f, 35.000f, 36.000f, 37.000f, 38.000f, 39.000f, 40.000f, 41.000f, 42.000f, 43.000f, 44.000f, 45.000f, 46.000f, 47.000f, 48.000f, 49.000f, 50.000f),
        intArrayOf(0x00000000.toInt(), 0x00000000.toInt(), 0xD3000000.toInt(), 0xC7000000.toInt(), 0xBE000000.toInt(), 0x8C000000.toInt(), 0x00000000.toInt(), 0x00000000.toInt(), 0x23000000.toInt(), 0xB5000000.toInt(), 0xA2000000.toInt(), 0x6B000000.toInt(), 0x4B000000.toInt(), 0x54000000.toInt(), 0x1F000000.toInt(), 0x0F000000.toInt(), 0x0F000000.toInt(), 0x00000000.toInt(), 0x00000000.toInt(), 0x00000000.toInt(), 0x0F000000.toInt(), 0x00000000.toInt(), 0x00000000.toInt()))
    val BL = Ramp(floatArrayOf(0.000f, 39.000f, 40.000f, 41.000f, 42.000f, 43.000f, 44.000f, 45.000f, 46.000f, 47.000f, 48.000f, 49.000f, 50.000f, 51.000f, 52.000f),
        intArrayOf(0x00FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x34FFFFFF.toInt(), 0x30FFFFFF.toInt(), 0x1DFFFFFF.toInt(), 0x0BFFFFFF.toInt(), 0x04FFFFFF.toInt(), 0x01FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x00FFFFFF.toInt()))
    val CAP = Ramp(floatArrayOf(-1.977f, 1.023f, 4.023f, 7.023f, 10.023f, 13.023f, 16.023f, 19.023f, 23.023f, 28.023f, 34.023f, 40.023f, 44.023f, 48.023f, 52.023f, 56.023f, 60.023f, 64.023f, 67.023f, 70.023f),
        intArrayOf(0xFF0E0E0E.toInt(), 0xFF4A4A4A.toInt(), 0xFF2E2E2E.toInt(), 0xFF1E1E1E.toInt(), 0xFF2B2B2B.toInt(), 0xFF2A2A2A.toInt(), 0xFF2F2F2F.toInt(), 0xFF2E2E2E.toInt(), 0xFF353535.toInt(), 0xFF383838.toInt(), 0xFF393939.toInt(), 0xFF3B3B3B.toInt(), 0xFF3F3F3F.toInt(), 0xFF424242.toInt(), 0xFF464646.toInt(), 0xFF484848.toInt(), 0xFF4B4B4B.toInt(), 0xFF505050.toInt(), 0xFF3C3C3C.toInt(), 0xFF1E1E1E.toInt()))
    val RS = Ramp(floatArrayOf(0.000f, 22.000f, 24.000f, 26.000f, 28.000f, 30.000f, 32.000f, 34.000f, 34.500f),
        intArrayOf(0x00000000.toInt(), 0x00000000.toInt(), 0x00000000.toInt(), 0x09000000.toInt(), 0x1A000000.toInt(), 0x2C000000.toInt(), 0x5C000000.toInt(), 0x97000000.toInt(), 0x00000000.toInt()))
    val RH = Ramp(floatArrayOf(0.000f, 26.000f, 28.000f, 29.000f, 30.000f, 31.000f, 32.000f, 33.000f, 34.000f, 35.000f, 36.000f, 36.500f),
        intArrayOf(0x00FFFFFF.toInt(), 0x04FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x25FFFFFF.toInt(), 0x2CFFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x00FFFFFF.toInt(), 0x00FFFFFF.toInt()))
}
