package com.xyecoc.mail.util

import android.app.Application
import android.content.Intent
import android.net.Uri
import com.xyecoc.mail.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [24, 25, 35])
class MailIntentHandlerTest {
    @Test
    fun launcherCanLoadBothIcons() {
        val app = RuntimeEnvironment.getApplication()
        assertNotNull(app.getDrawable(R.mipmap.ic_launcher))
        assertNotNull(app.getDrawable(R.mipmap.ic_launcher_round))
    }

    @Test
    fun openingOpaqueLinkDeliversDecodedDraftOnce() {
        val link = Uri.parse(
            "mailto:user+tag%40example.org?Subject=%D0%94%D0%B0%20%26%20C++" +
                "&body=a%3Db%3Fc%0D%0A%2526%23ok#ignored",
        )
        MailIntentHandler.handleIntent(Intent(Intent.ACTION_VIEW, link), RuntimeEnvironment.getApplication())
        assertEquals(
            PendingComposeData("user+tag@example.org", "Да & C++", "a=b?c\r\n%26#ok"),
            MailIntentHandler.consumePending(),
        )
        assertNull(MailIntentHandler.consumePending())
    }

    @Test
    fun acceptsSlashesMultipleRecipientsAndRepeatedHeaders() {
        val link = Uri.parse(
            "mailto://a@example.org/?to=b%2Btag%40example.org&cc=c@example.org" +
                "&TO=a@example.org,d@example.org&subject=first&subject=second",
        )
        assertEquals(
            PendingComposeData("a@example.org, b+tag@example.org, c@example.org, d@example.org", "first"),
            MailIntentHandler.parseMailtoUri(link),
        )
    }

    @Test
    fun acceptsEmptyAddressAndSendToExtras() {
        assertEquals(PendingComposeData(), MailIntentHandler.parseMailtoUri(Uri.parse("mailto:")))
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("MAILTO:?body=from%20link"))
            .putExtra(Intent.EXTRA_EMAIL, arrayOf("mail@example.org"))
            .putExtra(Intent.EXTRA_SUBJECT, "Из приложения")
            .putExtra(Intent.EXTRA_TEXT, "ignored")
        assertEquals(
            PendingComposeData("mail@example.org", "Из приложения", "from link"),
            MailIntentHandler.parseIntent(intent, RuntimeEnvironment.getApplication()),
        )
    }

    @Test
    fun malformedParameterDoesNotPreventOpeningDraft() {
        val link = Uri.parse("mailto:a@example.org?broken&body=%xx&subject=ok")
        val draft = MailIntentHandler.parseMailtoUri(link)
        assertEquals("a@example.org", draft.to)
        assertEquals("ok", draft.subject)
    }
}
