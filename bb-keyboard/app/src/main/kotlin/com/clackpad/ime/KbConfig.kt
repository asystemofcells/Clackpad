package com.clackpad.ime

import android.content.SharedPreferences

/**
 * Builds the config JSON consumed by keyboard.html's applyConfig(). Shared by the
 * Settings live preview and the home-screen showcase preview so they always
 * render identically to the real IME (minus the runtime inputMode the service
 * sets per field). The service builds its own variant since it also carries the
 * live inputMode and AI-availability flags.
 */
object KbConfig {
    fun buildPreviewJson(p: SharedPreferences, aiAvailable: Boolean = false): String {
        val cw           = (p.getString("colorway", "black") ?: "black")
        val fretCw       = (p.getString("fret_colorway", "silver") ?: "silver")
        val rails        = p.getBoolean("rails_on", false)
        val fretH        = p.getInt("fret_h", 28)
        val keyH         = p.getFloat("key_h", 1.0f)
        val chinOn       = p.getBoolean("chin_on", false)
        val chinH        = p.getInt("chin_h", 64)
        val chinText     = (p.getString("chin_text", "") ?: "").replace("\\", "\\\\").replace("\"", "\\\"")
        val padOn        = p.getBoolean("toolbar_pad", false)
        val autocap      = p.getBoolean("autocap_on", true)
        val dblspace     = p.getBoolean("dblspace_on", true)
        val longpress    = p.getInt("longpress_ms", 300)
        val puncRow      = p.getBoolean("punc_row", false)
        val symRow       = p.getBoolean("sym_row", false)
        val popup        = p.getBoolean("popup_on", true)
        val vibrate      = p.getBoolean("vibrate_on", true)
        val trackpadMode = (p.getString("trackpad_mode", "optical") ?: "optical")
        val tbColor      = (p.getString("trackball_color", "#8E7BFF") ?: "#8E7BFF").replace("\"", "")
        val tpadCw       = (p.getString("trackpad_colorway", "dark") ?: "dark")
        val tbChrome     = (p.getString("trackball_chrome", "silver") ?: "silver")
        val os7Sym       = p.getBoolean("os7_sym", false)
        val aiPredict    = p.getBoolean("ai_predict", true)
        val aiComplete   = p.getBoolean("ai_complete", false)
        val lang2        = (p.getString("lang2", "off") ?: "off")
        return """{"colorway":"$cw","fretColorway":"$fretCw","rails":$rails,"fretH":$fretH,"keyH":$keyH,""" +
            """"chin":$chinOn,"chinText":"$chinText","chinH":$chinH,"toolbarPad":$padOn,""" +
            """"autocap":$autocap,"dblspace":$dblspace,"longpressMs":$longpress,""" +
            """"puncRow":$puncRow,"symRow":$symRow,"popup":$popup,"vibrate":$vibrate,""" +
            """"trackpadMode":"$trackpadMode","trackballColor":"$tbColor",""" +
            """"trackpadColorway":"$tpadCw","trackballChrome":"$tbChrome","os7Sym":$os7Sym,""" +
            """"aiAvailable":$aiAvailable,"aiPredict":$aiPredict,"aiComplete":$aiComplete,""" +
            """"lang2":"$lang2",""" +
            """"inputMode":"letters"}"""
    }
}
