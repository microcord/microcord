package com.discord.widgets.status

import android.graphics.Color
import com.discord.api.channel.Channel
import com.discord.widgets.tabs.WidgetTabsHost
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetGlobalStatusIndicatorTest {
    private val channel = Gson().fromJson("""{"id":1,"type":2,"name":"General"}""", Channel::class.java)

    @Test
    fun ongoingVoiceCallUsesCustomBackgroundAndStageFollowsSpeakingState() {
        val call = WidgetGlobalStatusIndicatorViewModel.ViewState.CallOngoing(
            selectedVoiceChannel = channel,
            selectedTextChannel = null,
            isRtcConnected = true,
            guild = null,
            participants = 2,
            hasVideo = false,
        )
        val stageSpeaking = WidgetGlobalStatusIndicatorViewModel.ViewState.StageChannelOngoing(
            selectedVoiceChannel = channel,
            isRtcConnected = true,
            guild = null,
            isSpeaking = true,
            stageInstance = null,
        )
        val stageListening = stageSpeaking.copy(isSpeaking = false)

        assertTrue(call.isSpeakingInOngoingCall)
        assertTrue(stageSpeaking.isSpeakingInOngoingCall)
        assertFalse(stageListening.isSpeakingInOngoingCall)
    }

    @Test
    fun visibleBannerMakesStatusBarTransparentAndKeepsWhiteIconsOverCallBanner() {
        val darkThemeBg = 0xFF1E1F22.toInt()
        val lightThemeBg = 0xFFF2F3F5.toInt()

        assertEquals(Color.TRANSPARENT, WidgetTabsHost.statusBarColorFor(bannerVisible = true, darkThemeBg))
        assertEquals(darkThemeBg, WidgetTabsHost.statusBarColorFor(bannerVisible = false, darkThemeBg))
        assertFalse(WidgetTabsHost.useDarkStatusBarIcons(darkThemeBg, customBackground = false))
        assertFalse(WidgetTabsHost.useDarkStatusBarIcons(lightThemeBg, customBackground = true))
        assertTrue(WidgetTabsHost.useDarkStatusBarIcons(lightThemeBg, customBackground = false))
    }
}
