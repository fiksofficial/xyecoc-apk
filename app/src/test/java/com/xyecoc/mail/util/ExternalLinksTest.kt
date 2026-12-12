package com.xyecoc.mail.util

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [24])
class ExternalLinksTest {
    @Test
    fun supportOpensTelegramDirectlyAndFallsBackToTheSameHttpsLink() {
        val attempts = mutableListOf<Intent>()
        var telegramInstalled = true
        val context: Context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun startActivity(intent: Intent) {
                attempts.add(intent)
                if (!telegramInstalled && intent.`package` != null) throw ActivityNotFoundException()
            }
        }
        ExternalLinks.openSupport(context)
        assertEquals("org.telegram.messenger", attempts.single().`package`)
        telegramInstalled = false
        ExternalLinks.openSupport(context)
        assertEquals(3, attempts.size)
        assertEquals("org.telegram.messenger", attempts[1].`package`)
        assertNull(attempts.last().`package`)
        attempts.forEach {
            assertEquals(Intent.ACTION_VIEW, it.action)
            assertEquals("https://t.me/m/cvuQusUtYzZk", it.dataString)
        }
    }
}
