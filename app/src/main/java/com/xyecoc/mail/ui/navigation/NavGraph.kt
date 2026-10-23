package com.xyecoc.mail.ui.navigation

import android.net.Uri
import androidx.compose.runtime.*
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.xyecoc.mail.XyecocApp
import com.xyecoc.mail.ui.screens.auth.*
import com.xyecoc.mail.ui.screens.compose.ComposeScreen
import com.xyecoc.mail.ui.screens.inbox.InboxScreen
import com.xyecoc.mail.ui.screens.reader.ReaderScreen
import com.xyecoc.mail.ui.screens.settings.SettingsScreen
import com.xyecoc.mail.ui.screens.support.SupportScreen

object Screen {
    const val Login = "login"
    const val Register = "register"
    const val ForgotPassword = "forgot_password"
    const val TwoFactor = "two_factor"
    const val Inbox = "inbox"
    const val Reader = "reader/{mailId}"
    const val Compose =
        "compose?to={to}&subject={subject}&body={body}&replyTo={replyTo}&draftId={draftId}"
    const val Settings = "settings"
    const val Support = "support"

    fun createReader(mailId: Long) = "reader/$mailId"

    fun createCompose(
        to: String = "",
        subject: String = "",
        body: String = "",
        replyToMailId: Long? = null,
        draftId: Long? = null,
    ): String {
        val encodedTo = Uri.encode(to)
        val encodedSubject = Uri.encode(subject)
        val encodedBody = Uri.encode(body)
        val replyTo = replyToMailId?.toString().orEmpty()
        return "compose?to=$encodedTo&subject=$encodedSubject&body=$encodedBody&replyTo=$replyTo&draftId=${draftId?.toString().orEmpty()}"
    }
}

private fun NavController.navigateClearingBackStack(route: String) {
    navigate(route) {
        popUpTo(graph.id) { inclusive = true }
        launchSingleTop = true
    }
}

internal fun NavController.recoverMissingChallenge(entry: NavBackStackEntry) {
    // An outgoing 2FA destination can recompose during its exit transition after
    // success clears the credentials. It must never pop the newly opened inbox.
    if (currentBackStackEntry?.id != entry.id) return
    navigateClearingBackStack(Screen.Login)
}

class AuthChallengeViewModel : ViewModel() {
    var credentials by mutableStateOf<Pair<String, String>?>(null)
}

@Composable
fun AppNavGraph() {
    val navController = rememberNavController()
    val challenge: AuthChallengeViewModel = viewModel()
    val token by XyecocApp.instance.securePrefs.tokenFlow.collectAsStateWithLifecycle()
    val hasToken = !token.isNullOrBlank()
    val startDestination = remember { if (hasToken) Screen.Inbox else Screen.Login }

    val entry by navController.currentBackStackEntryAsState()
    val authenticatedRoute =
        entry?.destination?.route in
            setOf(Screen.Inbox, Screen.Reader, Screen.Compose, Screen.Settings, Screen.Support)

    val pendingCompose by
        com.xyecoc.mail.util.MailIntentHandler.pendingCompose.collectAsStateWithLifecycle()
    val pendingMailId by
        com.xyecoc.mail.util.MailIntentHandler.pendingMailId.collectAsStateWithLifecycle()

    androidx.compose.runtime.LaunchedEffect(pendingCompose, hasToken, authenticatedRoute) {
        if (pendingCompose != null && hasToken && authenticatedRoute) {
            navController.navigate(Screen.createCompose())
        }
    }

    androidx.compose.runtime.LaunchedEffect(pendingMailId, hasToken, authenticatedRoute) {
        if (pendingMailId != null && hasToken && authenticatedRoute) {
            val mailId = com.xyecoc.mail.util.MailIntentHandler.consumePendingMailId()
            if (mailId != null && mailId > 0) {
                navController.navigate(Screen.createReader(mailId))
            }
        }
    }

    androidx.compose.runtime.LaunchedEffect(hasToken) {
        if (!hasToken && navController.currentDestination?.route != Screen.Login) {
            navController.navigateClearingBackStack(Screen.Login)
        }
    }

    NavHost(
        navController = navController,
        startDestination = startDestination,
    ) {
        composable(Screen.Login) {
            LoginScreen(
                onNavigateToRegister = { navController.navigate(Screen.Register) },
                onNavigateToForgotPassword = { navController.navigate(Screen.ForgotPassword) },
                onNavigateToTwoFactor = { email, pass ->
                    challenge.credentials = email to pass
                    navController.navigate(Screen.TwoFactor) { launchSingleTop = true }
                },
                onLoginSuccess = {
                    navController.navigate(Screen.Inbox) {
                        popUpTo(Screen.Login) { inclusive = true }
                    }
                },
            )
        }

        composable(Screen.Register) {
            RegisterScreen(
                onNavigateBack = { navController.popBackStack() },
                onRegisterSuccess = {
                    navController.navigate(Screen.Inbox) {
                        popUpTo(Screen.Login) { inclusive = true }
                    }
                },
            )
        }

        composable(Screen.ForgotPassword) {
            ForgotPasswordScreen(
                onNavigateBack = { navController.popBackStack() },
            )
        }

        composable(Screen.TwoFactor) { backStackEntry ->
            androidx.activity.compose.BackHandler {
                challenge.credentials = null
                navController.popBackStack()
            }
            val credentials = challenge.credentials
            if (credentials == null) {
                LaunchedEffect(backStackEntry) {
                    navController.recoverMissingChallenge(backStackEntry)
                }
            } else {
                TwoFactorScreen(
                    email = credentials.first,
                    pass = credentials.second,
                    onSuccess = {
                        challenge.credentials = null
                        navController.navigate(Screen.Inbox) {
                            popUpTo(Screen.Login) { inclusive = true }
                            launchSingleTop = true
                        }
                    },
                    onNavigateBack = {
                        challenge.credentials = null
                        navController.popBackStack()
                    },
                )
            }
        }

        composable(Screen.Inbox) {
            val inboxModel: com.xyecoc.mail.ui.viewmodel.InboxViewModel = viewModel()
            InboxScreen(
                onMailClick = { mailId ->
                    navController.navigate(
                        if (inboxModel.currentFolder.value == "draft")
                            Screen.createCompose(draftId = mailId)
                        else Screen.createReader(mailId),
                    )
                },
                viewModel = inboxModel,
                onComposeClick = { navController.navigate(Screen.createCompose()) },
                onSettingsClick = { navController.navigate(Screen.Settings) },
                onSupportClick = { navController.navigate(Screen.Support) },
            )
        }

        composable(
            route = Screen.Reader,
            arguments = listOf(navArgument("mailId") { type = NavType.LongType }),
        ) { backStackEntry ->
            val mailId = backStackEntry.arguments?.getLong("mailId") ?: 0L
            ReaderScreen(
                mailId = mailId,
                onNavigateBack = { navController.popBackStack() },
                onReplyClick = { to, subject, quotedBody ->
                    navController.navigate(
                        Screen.createCompose(
                            to = to,
                            subject = subject,
                            body = quotedBody,
                            replyToMailId = mailId,
                        ),
                    )
                },
            )
        }

        composable(
            route = Screen.Compose,
            arguments =
                listOf(
                    navArgument("to") {
                        type = NavType.StringType
                        defaultValue = ""
                    },
                    navArgument("subject") {
                        type = NavType.StringType
                        defaultValue = ""
                    },
                    navArgument("body") {
                        type = NavType.StringType
                        defaultValue = ""
                    },
                    navArgument("draftId") {
                        type = NavType.StringType
                        defaultValue = ""
                    },
                    navArgument("replyTo") {
                        type = NavType.StringType
                        defaultValue = ""
                    },
                ),
        ) { backStackEntry ->
            val to = backStackEntry.arguments?.getString("to") ?: ""
            val subject = backStackEntry.arguments?.getString("subject") ?: ""
            val body = backStackEntry.arguments?.getString("body") ?: ""
            val replyToMailId = backStackEntry.arguments?.getString("replyTo")?.toLongOrNull()

            ComposeScreen(
                initialTo = to,
                initialSubject = subject,
                initialBody = body,
                replyToMailId = replyToMailId,
                draftId = backStackEntry.arguments?.getString("draftId")?.toLongOrNull(),
                onNavigateBack = { navController.popBackStack() },
            )
        }

        composable(Screen.Support) {
            SupportScreen(onNavigateBack = { navController.popBackStack() })
        }

        composable(Screen.Settings) {
            SettingsScreen(
                onNavigateBack = { navController.popBackStack() },
                onLoggedOut = {
                    navController.navigateClearingBackStack(Screen.Login)
                },
            )
        }
    }
}
