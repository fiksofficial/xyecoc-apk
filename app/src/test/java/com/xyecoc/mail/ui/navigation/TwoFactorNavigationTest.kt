package com.xyecoc.mail.ui.navigation

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class TwoFactorNavigationTest {
    private fun controller(start: String = Screen.Login): NavHostController {
        val context = ApplicationProvider.getApplicationContext<Application>()
        return NavHostController(context).apply {
            setViewModelStore(ViewModelStore())
            navigatorProvider.addNavigator(ComposeNavigator())
            graph =
                createGraph(startDestination = start) {
                    composable(Screen.Login) {}
                    composable(Screen.TwoFactor) {}
                    composable(Screen.Inbox) {}
                }
        }
    }

    @Test
    fun outgoingTwoFactorCannotPopInboxAfterSuccessfulLogin() {
        val nav = controller()
        nav.navigate(Screen.TwoFactor)
        val challengeEntry = nav.currentBackStackEntry!!
        nav.navigate(Screen.Inbox) { popUpTo(Screen.Login) { inclusive = true } }

        // The outgoing destination recomposes after its credentials are cleared.
        nav.recoverMissingChallenge(challengeEntry)

        assertEquals(Screen.Inbox, nav.currentDestination?.route)
    }

    @Test
    fun missingChallengeReturnsToLoginWithoutLeavingAnEmptyStack() {
        val nav = controller(Screen.TwoFactor)

        nav.recoverMissingChallenge(nav.currentBackStackEntry!!)

        assertEquals(Screen.Login, nav.currentDestination?.route)
    }
}
