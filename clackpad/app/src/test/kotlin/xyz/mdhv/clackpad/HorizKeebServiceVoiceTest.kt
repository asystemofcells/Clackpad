package xyz.mdhv.clackpad

import android.content.Intent
import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * R5 items 7/8 — "Speech-to-text not working" / "tapping the mic should open
 * the permission screen". Pins the permission-gate fix in
 * [HorizKeebService.beginVoice]: an [android.inputmethodservice.
 * InputMethodService] cannot call `requestPermissions()` itself, so the fix
 * launches [VoicePermissionActivity] instead of the old dead-end Toast. Also
 * pins [HorizKeebService.voiceErrorToast]'s error-code mapping (the
 * secondary "onError silently drops with zero explanation" gap).
 *
 * NOT verifiable here (say so): the real OS permission dialog appearing, a
 * grant flowing back into a live [SpeechRecognizer] session, and actual
 * on-device/network recognition — those need a physical device or emulator
 * with a mic and Play services, which Robolectric/JVM cannot provide. This
 * only asserts the static shape of the launched Intent and the pure
 * error-code→message mapping.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HorizKeebServiceVoiceTest {

    private fun newService(): HorizKeebService =
        Robolectric.buildService(HorizKeebService::class.java).create().get()

    private fun toolsHostOf(service: HorizKeebService): ToolsHost {
        val field = HorizKeebService::class.java.getDeclaredField("toolsHost")
        field.isAccessible = true
        return field.get(service) as ToolsHost
    }

    @Test
    fun `tapping the mic without RECORD_AUDIO launches the permission trampoline`() {
        val service = newService()
        shadowOf(service).denyPermissions(android.Manifest.permission.RECORD_AUDIO)
        val host = toolsHostOf(service)

        host.startVoice() // the real tap-to-talk entry point (routes through beginVoice())
        ShadowLooper.idleMainLooper() // post() defers to the main Handler

        val started = shadowOf(service).nextStartedActivity
        assertNotNull("beginVoice() must launch VoicePermissionActivity instead of just a dead-end Toast", started)
        assertEquals(VoicePermissionActivity::class.java.name, started!!.component?.className)
        assertTrue(
            "starting an Activity from a Service context requires FLAG_ACTIVITY_NEW_TASK",
            started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0,
        )
    }

    @Test
    fun `holding the mic without RECORD_AUDIO also launches the trampoline (shared beginVoice path)`() {
        val service = newService()
        shadowOf(service).denyPermissions(android.Manifest.permission.RECORD_AUDIO)
        val host = toolsHostOf(service)

        host.holdVoiceStart()
        ShadowLooper.idleMainLooper()

        val started = shadowOf(service).nextStartedActivity
        assertNotNull("hold-to-talk shares beginVoice() with tap-to-talk, so it must also open the permission screen", started)
        assertEquals(VoicePermissionActivity::class.java.name, started!!.component?.className)
    }

    @Test
    fun `voiceErrorToast stays silent for no-speech-heard codes but maps real failures to a message`() {
        val service = newService()
        assertNull("no match is not a failure — should stay silent", service.voiceErrorToast(SpeechRecognizer.ERROR_NO_MATCH))
        assertNull("a plain timeout is not a failure — should stay silent", service.voiceErrorToast(SpeechRecognizer.ERROR_SPEECH_TIMEOUT))
        assertNotNull(service.voiceErrorToast(SpeechRecognizer.ERROR_NETWORK))
        assertNotNull(service.voiceErrorToast(SpeechRecognizer.ERROR_NETWORK_TIMEOUT))
        assertNotNull(service.voiceErrorToast(SpeechRecognizer.ERROR_RECOGNIZER_BUSY))
        assertNotNull(service.voiceErrorToast(SpeechRecognizer.ERROR_AUDIO))
        assertNotNull(service.voiceErrorToast(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS))
    }
}
