package com.xyecoc.mail.ui.screens

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewModelScope
import com.xyecoc.mail.data.model.ApiResponse
import com.xyecoc.mail.data.repository.AuthRepository
import com.xyecoc.mail.ui.components.LocalPermissionAccess
import com.xyecoc.mail.ui.components.PermissionAccess
import com.xyecoc.mail.ui.screens.auth.LoginScreen
import com.xyecoc.mail.ui.viewmodel.AuthViewModel
import io.mockk.*
import kotlinx.coroutines.cancel
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class LoginScreenTest {
    @get:Rule val compose = createComposeRule()
    private val granted = mutableStateOf(false)
    private lateinit var repo: AuthRepository
    private lateinit var model: AuthViewModel

    @Before
    fun setUp() {
        repo = mockk()
        coEvery { repo.login(any(), any()) } returns ApiResponse(status = 0, message = "Retry")
        model = AuthViewModel(repo)
    }

    @After
    fun tearDown() {
        model.viewModelScope.cancel()
    }

    private fun show(
        onSuccess: () -> Unit = {},
        onTwoFactor: (String, String) -> Unit = { _, _ -> },
    ) {
        compose.setContent {
            CompositionLocalProvider(
                LocalPermissionAccess provides PermissionAccess(granted.value),
            ) {
                MaterialTheme {
                    LoginScreen({}, {}, onTwoFactor, onSuccess, model)
                }
            }
        }
    }

    private fun enterCredentials() {
        compose.onNodeWithText("Логин или email").performTextInput("  manual@xyecoc.com  ")
        compose.onNodeWithText("Пароль").performTextInput("ManualPass8")
    }

    @Test
    fun manualLoginWaitsForPermissionsAndExplicitSubmission() {
        show()
        compose.onNodeWithText("Логин или email").assertIsNotEnabled()
        compose.onNodeWithText("Пароль").assertIsNotEnabled()
        compose.onNodeWithText("Войти в почту").assertIsNotEnabled()

        compose.runOnIdle { granted.value = true }
        enterCredentials()
        coVerify(exactly = 0) { repo.login(any(), any()) }

        compose.onNodeWithText("Войти в почту").performScrollTo().performClick()
        compose.waitForIdle()

        coVerify(exactly = 1) { repo.login("manual@xyecoc.com", "ManualPass8") }
    }

    @Test
    fun manualSuccessfulLoginNavigatesToMail() {
        granted.value = true
        coEvery { repo.login(any(), any()) } returns ApiResponse(status = 1, token = "test-session")
        var navigations = 0
        show(onSuccess = { navigations++ })
        enterCredentials()

        compose.onNodeWithText("Войти в почту").performScrollTo().performClick()
        compose.waitForIdle()

        Assert.assertEquals(1, navigations)
    }

    @Test
    fun twoFactorChallengeReceivesManuallyEnteredCredentials() {
        granted.value = true
        coEvery { repo.login(any(), any()) } returns ApiResponse(status = 2)
        var challenge: Pair<String, String>? = null
        var navigated = false
        show(
            onSuccess = { navigated = true },
            onTwoFactor = { email, pass -> challenge = email to pass },
        )
        enterCredentials()

        compose.onNodeWithText("Войти в почту").performScrollTo().performClick()
        compose.waitForIdle()

        Assert.assertEquals("manual@xyecoc.com" to "ManualPass8", challenge)
        Assert.assertFalse(navigated)
    }
}
