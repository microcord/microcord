package com.discord.utilities.voice

import com.discord.R
import com.discord.overlay.OverlayVoiceBubble
import com.discord.rtcconnection.RtcConnection
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscordOverlayServiceTest {
    @Test
    fun `non reconnecting disconnect selects voice and every other state opens overlay`() {
        assertEquals(
            DiscordOverlayService.ACTION_SELECTOR,
            DiscordOverlayService.actionForConnectionState(change(RtcConnection.State.Disconnected(false))),
        )
        assertEquals(
            DiscordOverlayService.ACTION_OPEN,
            DiscordOverlayService.actionForConnectionState(change(RtcConnection.State.Disconnected(true))),
        )
        assertEquals(
            DiscordOverlayService.ACTION_OPEN,
            DiscordOverlayService.actionForConnectionState(change(RtcConnection.State.RtcConnected)),
        )
    }

    @Test
    fun `bubble keeps oval transparent background and primes local default avatar`() {
        val bubble = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File("src/main/res/layout/overlay_voice_bubble.xml")).documentElement
        assertEquals("@drawable/drawable_circle_transparent", bubble.getAttributeNS(ANDROID_NS, "background"))
        assertEquals("@style/Avatar.Large", bubble.getAttribute("style"))
        assertEquals(R.drawable.asset_default_avatar_64dp, OverlayVoiceBubble.DEFAULT_AVATAR_RES)
    }

    @Test
    fun `manifest registers concrete private special use service`() {
        val document = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val service = (0 until document.getElementsByTagName("service").length)
            .map(document.getElementsByTagName("service")::item)
            .single { it.attributes.getNamedItemNS(ANDROID_NS, "name")?.nodeValue == SERVICE_NAME }

        assertEquals("false", service.attributes.getNamedItemNS(ANDROID_NS, "exported").nodeValue)
        assertEquals("specialUse", service.attributes.getNamedItemNS(ANDROID_NS, "foregroundServiceType").nodeValue)
        val specialUseProperty = (0 until service.childNodes.length)
            .map(service.childNodes::item)
            .singleOrNull {
                it.nodeName == "property" &&
                    it.attributes.getNamedItemNS(ANDROID_NS, "name")?.nodeValue == SPECIAL_USE_PROPERTY
            }
        assertNotNull(specialUseProperty)
        assertEquals(
            "Displays user-enabled voice call controls over other apps",
            specialUseProperty?.attributes?.getNamedItemNS(ANDROID_NS, "value")?.nodeValue,
        )
    }

    @Test
    fun closeWaitsForBothPromotionsEvenWhenVoiceWasAlreadyVisible() {
        val starts = DiscordOverlayService.OverlayStarts()
        starts.voiceVisible = true
        assertFalse(starts.needsVoice)
        starts.accepted(DiscordOverlayService.ACTION_SELECTOR)
        starts.accepted(DiscordOverlayService.ACTION_OPEN)

        assertFalse(starts.close())
        assertFalse(starts.close()) // A notification close isn't another foreground start.
        assertTrue(starts.consumeCancelledStart())
        assertTrue(starts.hasPending)
        assertTrue(starts.consumeCancelledStart())
        assertFalse(starts.hasPending)
        assertTrue(starts.needsVoice)
    }

    @Test
    fun rejoinWhileClosingKeepsOnlyTheNewVoiceRequest() {
        val starts = DiscordOverlayService.OverlayStarts()
        starts.accepted(DiscordOverlayService.ACTION_VOICE)
        assertFalse(starts.needsVoice)
        assertFalse(starts.close())
        assertTrue(starts.needsVoice)
        starts.accepted(DiscordOverlayService.ACTION_VOICE)

        assertTrue(starts.consumeCancelledStart())
        assertTrue(starts.hasPending)
        assertFalse(starts.needsVoice)
        assertFalse(starts.consumeCancelledStart())
        starts.voiceVisible = true
        assertFalse(starts.needsVoice)
        assertTrue(starts.close())
        assertTrue(starts.needsVoice)
    }

    @Test
    fun selectorAloneDoesNotSuppressVoice() {
        val starts = DiscordOverlayService.OverlayStarts()
        starts.accepted(DiscordOverlayService.ACTION_SELECTOR)
        assertTrue(starts.needsVoice)
        assertFalse(starts.consumeCancelledStart())
        assertTrue(starts.needsVoice)
    }

    private fun change(state: RtcConnection.State) = RtcConnection.StateChange(state, null)

    private companion object {
        const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
        const val SERVICE_NAME = "com.discord.utilities.voice.DiscordOverlayService"
        const val SPECIAL_USE_PROPERTY = "android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
    }
}
