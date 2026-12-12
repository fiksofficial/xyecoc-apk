package com.xyecoc.mail.util

import org.junit.Assert.*
import org.junit.Test

class AccountAvatarTest {
    @Test
    fun respectProviderChangesAndNeverRequestAnImageForLocalOrBlankAccounts() {
        val email = "me@example.org"
        assertTrue(GravatarUtils.getUrl(email, "local").isEmpty())
        assertTrue(GravatarUtils.getUrl("  ", "gravatar").isEmpty())
        assertTrue(GravatarUtils.getUrl(email, "gravatar").endsWith("?d=404"))
        assertTrue(GravatarUtils.getUrl(email, "robohash").startsWith("https://robohash.org/"))
        assertTrue(GravatarUtils.getUrl(email, "local").isEmpty())
    }
}
