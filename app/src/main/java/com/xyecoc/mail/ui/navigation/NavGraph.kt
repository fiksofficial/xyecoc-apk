package com.xyecoc.mail.ui.navigation

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.NavType
import androidx.navigation.NavController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.xyecoc.mail.XyecocApp
import com.xyecoc.mail.ui.screens.auth.*
import com.xyecoc.mail.ui.screens.compose.ComposeScreen
import com.xyecoc.mail.ui.screens.inbox.InboxScreen
import com.xyecoc.mail.ui.screens.reader.ReaderScreen
import com.xyecoc.mail.ui.screens.settings.SettingsScreen

object Screen {
    const val Login = "login"
    const val Register = "register"
    const val ForgotPassword = "forgot_password"
    const val TwoFactor = "two_factor/{email}/{pass}"
    const val Inbox = "inbox"
    const val Reader = "reader/{mailId}"
    const val Compose = "compose?to={to}&subject={subject}&body={body}&replyTo={replyTo}"
    const val Settings = "settings"
    const val Support = "support"

    fun createTwoFactor(email: String, pass: String) = "two_factor/$email/$pass"
    fun createReader(mailId: Long) = "reader/$mailId"
    fun createCompose(to: String = "", subject: String = "", body: String = "", replyToMailId: Long? = null): String {
        val encodedTo = Uri.encode(to)
        val encodedSubject = Uri.encode(subject)
        val encodedBody = Uri.encode(body)
        val replyTo = replyToMailId?.toString().orEmpty()
        return "compose?to=$encodedTo&subject=$encodedSubject&body=$encodedBody&replyTo=$replyTo"
    }
}

private fun NavController.navigateClearingBackStack(route: String) {
    navigate(route) {
        popUpTo(graph.id) { inclusive = true }
        launchSingleTop = true
    }
}

@Composable
fun AppNavGraph() {
    val navController = rememberNavController()
    val token by XyecocApp.instance.securePrefs.tokenFlow.collectAsState()
    val hasToken = !token.isNullOrBlank()
    val startDestination = if (hasToken) Screen.Inbox else Screen.Login

    val pendingCompose by com.xyecoc.mail.util.MailIntentHandler.pendingCompose.collectAsState()
    val pendingMailId by com.xyecoc.mail.util.MailIntentHandler.pendingMailId.collectAsState()

    androidx.compose.runtime.LaunchedEffect(pendingCompose, hasToken) {
        if (pendingCompose != null && hasToken) {
            navController.navigate(Screen.createCompose())
        }
    }

    androidx.compose.runtime.LaunchedEffect(pendingMailId, hasToken) {
        if (pendingMailId != null && hasToken) {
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
        startDestination = startDestination
    ) {
        composable(Screen.Login) {
            LoginScreen(
                onNavigateToRegister = { navController.navigate(Screen.Register) },
                onNavigateToForgotPassword = { navController.navigate(Screen.ForgotPassword) },
                onNavigateToTwoFactor = { email, pass ->
                    navController.navigate(Screen.createTwoFactor(email, pass))
                },
                onLoginSuccess = {
                    navController.navigate(Screen.Inbox) {
                        popUpTo(Screen.Login) { inclusive = true }
                    }
                }
            )
        }

        composable(Screen.Register) {
            RegisterScreen(
                onNavigateBack = { navController.popBackStack() },
                onRegisterSuccess = {
                    navController.navigate(Screen.Inbox) {
                        popUpTo(Screen.Login) { inclusive = true }
                    }
                }
            )
        }

        composable(Screen.ForgotPassword) {
            ForgotPasswordScreen(
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable(
            route = Screen.TwoFactor,
            arguments = listOf(
                navArgument("email") { type = NavType.StringType },
                navArgument("pass") { type = NavType.StringType }
            )
        ) { backStackEntry ->
            val email = backStackEntry.arguments?.getString("email") ?: ""
            val pass = backStackEntry.arguments?.getString("pass") ?: ""
            TwoFactorScreen(
                email = email,
                pass = pass,
                onSuccess = {
                    navController.navigate(Screen.Inbox) {
                        popUpTo(Screen.Login) { inclusive = true }
                    }
                },
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable(Screen.Inbox) {
            val context = androidx.compose.ui.platform.LocalContext.current
            InboxScreen(
                onMailClick = { mailId -> navController.navigate(Screen.createReader(mailId)) },
                onComposeClick = { navController.navigate(Screen.createCompose()) },
                onSettingsClick = { navController.navigate(Screen.Settings) },
                onSupportClick = {
                    val supportUrl = com.xyecoc.mail.util.RemoteConfigManager.appSupportUrl.ifBlank { "https://t.me/m/cvuQusUtYzZk" }
                    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(supportUrl))
                    context.startActivity(intent)
                }
            )
        }

        composable(
            route = Screen.Reader,
            arguments = listOf(navArgument("mailId") { type = NavType.LongType })
        ) { backStackEntry ->
            val mailId = backStackEntry.arguments?.getLong("mailId") ?: 0L
            ReaderScreen(
                mailId = mailId,
                onNavigateBack = { navController.popBackStack() },
                onReplyClick = { to, subject, quotedBody ->
                    navController.navigate(Screen.createCompose(to = to, subject = subject, body = quotedBody, replyToMailId = mailId))
                }
            )
        }

        composable(
            route = Screen.Compose,
            arguments = listOf(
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
                navArgument("replyTo") {
                    type = NavType.StringType
                    defaultValue = ""
                }
            )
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
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable(Screen.Settings) {
            SettingsScreen(
                onNavigateBack = { navController.popBackStack() },
                onLoggedOut = {
                    navController.navigateClearingBackStack(Screen.Login)
                }
            )
        }

    }
}
