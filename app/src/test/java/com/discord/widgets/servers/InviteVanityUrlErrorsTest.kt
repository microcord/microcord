package com.discord.widgets.servers

import com.discord.R
import org.junit.Assert.assertEquals
import org.junit.Test

/** RN `getErrorMessageFromErrorCode`: each API rejection of a vanity code has its own line. */
class InviteVanityUrlErrorsTest {
    @Test
    fun everyKnownRejectionMapsToItsOwnLineAndTheRestToTheGenericOne() {
        assertEquals(R.string.set_vanity_url_error_message_unknown_channel, WidgetServerSettingsVanityUrl.errorMessageFor(10003))
        assertEquals(R.string.set_vanity_url_error_message_invalid_permissions, WidgetServerSettingsVanityUrl.errorMessageFor(50013))
        assertEquals(R.string.set_vanity_url_error_message_invalid_access, WidgetServerSettingsVanityUrl.errorMessageFor(50001))
        assertEquals(R.string.set_vanity_url_error_message_requirements_not_met, WidgetServerSettingsVanityUrl.errorMessageFor(20045))
        assertEquals(R.string.change_vanity_url_error, WidgetServerSettingsVanityUrl.errorMessageFor(50020))
    }
}
