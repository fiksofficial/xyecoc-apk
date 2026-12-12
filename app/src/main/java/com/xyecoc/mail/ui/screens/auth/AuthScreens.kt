package com.xyecoc.mail.ui.screens.auth

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xyecoc.mail.ui.components.*
import com.xyecoc.mail.ui.viewmodel.*
import com.xyecoc.mail.util.ExternalLinks

@Composable
private fun AuthLayout(
    title: String,
    description: String,
    onBack: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val window = currentWindowSize()
    val narrow = window.width < 380.dp
    val compact = window.height < 540.dp
    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = {
            if (onBack != null) Row(
                Modifier.fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
                BrandMark()
            }
        },
    ) { padding ->
        Box(
            Modifier.fillMaxSize().padding(padding),
            contentAlignment = if (onBack == null) Alignment.Center else Alignment.TopCenter,
        ) {
            Column(
                Modifier.widthIn(max = 480.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = if (narrow) 12.dp else 20.dp, vertical = 16.dp),
                horizontalAlignment = if (onBack == null) Alignment.CenterHorizontally else Alignment.Start,
            ) {
                if (onBack == null) {
                    BrandMark()
                    Spacer(Modifier.height(if (compact) 12.dp else 24.dp))
                }
                Text(title, style = if (narrow || compact) MaterialTheme.typography.headlineMedium
                    else MaterialTheme.typography.headlineLarge)
                Spacer(Modifier.height(6.dp))
                Text(
                    description,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = if (onBack == null) TextAlign.Center else TextAlign.Start,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(20.dp))
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(if (narrow) 14.dp else 20.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        content = content,
                    )
                }
            }
        }
    }
}

@Composable
private fun AuthField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    password: Boolean = false,
    suffix: String? = null,
    done: Boolean = false,
    onDone: () -> Unit = {},
    enabled: Boolean = true,
) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        enabled = enabled,
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        visualTransformation =
            if (password && !visible) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = {
            if (password)
                IconButton({ visible = !visible }) {
                    Icon(
                        if (visible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        if (visible) "Скрыть пароль" else "Показать пароль",
                    )
                }
        },
        suffix = { if (suffix != null) Text(suffix, style = MaterialTheme.typography.bodySmall) },
        keyboardOptions =
            KeyboardOptions(
                keyboardType = if (password) KeyboardType.Password else KeyboardType.Email,
                autoCorrectEnabled = false,
                imeAction = if (done) ImeAction.Go else ImeAction.Next,
            ),
        keyboardActions = KeyboardActions(onDone = { onDone() }, onGo = { onDone() }),
    )
}

@Composable
private fun PermissionNotice() {
    val access = LocalPermissionAccess.current
    if (!access.allGranted) {
        Text(
            "Сначала разрешите уведомления и фоновую работу. После этого можно войти в почту.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(access.request, Modifier.fillMaxWidth()) { Text("Настроить разрешения") }
    }
}

@Composable
private fun AuthError(state: AuthUiState) {
    if (state is AuthUiState.Error) MessageStrip(state.message, true)
}

@Composable
private fun AuthButton(text: String, loading: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Button(
        onClick,
        Modifier.fillMaxWidth().heightIn(min = 56.dp),
        enabled = enabled && !loading,
        shape = RoundedCornerShape(16.dp),
    ) {
        if (loading)
            CircularProgressIndicator(
                Modifier.size(22.dp),
                color = MaterialTheme.colorScheme.onPrimary,
                strokeWidth = 2.dp,
            )
        else Text(text)
    }
}

@Composable
fun LoginScreen(
    onNavigateToRegister: () -> Unit,
    onNavigateToForgotPassword: () -> Unit,
    onNavigateToTwoFactor: (String, String) -> Unit,
    onLoginSuccess: () -> Unit,
    viewModel: AuthViewModel = viewModel(),
) {
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val access = LocalPermissionAccess.current
    val login = {
        if (
            access.allGranted &&
                email.isNotBlank() &&
                password.isNotBlank() &&
                state !is AuthUiState.Loading
        )
            viewModel.login(email.trim(), password)
    }
    LaunchedEffect(state) {
        when (val current = state) {
            is AuthUiState.Success -> {
                onLoginSuccess()
            }
            is AuthUiState.Requires2FA -> {
                viewModel.resetState()
                onNavigateToTwoFactor(current.email, current.pass)
            }
            else -> Unit
        }
    }
    AuthLayout("Вход в почту", "Введите логин или полный адрес электронной почты.") {
        PermissionNotice()
        AuthField(
            email,
            { email = it },
            "Логин или email",
            enabled = access.allGranted && state !is AuthUiState.Loading,
        )
        AuthField(
            password,
            { password = it },
            "Пароль",
            password = true,
            done = true,
            onDone = login,
            enabled = access.allGranted && state !is AuthUiState.Loading,
        )
        AuthError(state)
        AuthButton(
            "Войти в почту",
            state is AuthUiState.Loading,
            access.allGranted && email.isNotBlank() && password.isNotBlank(),
            login,
        )
        TextButton(
            onNavigateToForgotPassword,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        ) {
            Text("Не помню пароль")
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        TextButton(onNavigateToRegister, Modifier.align(Alignment.CenterHorizontally)) {
            Text("Создать новый ящик")
        }
    }
}

@Composable
fun RegisterScreen(
    onNavigateBack: () -> Unit,
    onRegisterSuccess: () -> Unit,
    viewModel: AuthViewModel = viewModel(),
) {
    var username by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val access = LocalPermissionAccess.current
    val register = {
        error =
            when {
                password.length < 8 -> "В пароле должно быть не менее 8 символов"
                !password.any { it.isDigit() } -> "Добавьте хотя бы одну цифру"
                !password.any { it in 'a'..'z' } -> "Добавьте строчную латинскую букву"
                password != repeat -> "Пароли не совпадают"
                else -> null
            }
        if (
            access.allGranted &&
                error == null &&
                username.length >= 10 &&
                state !is AuthUiState.Loading
        )
            viewModel.register(username, password)
    }
    LaunchedEffect(state) {
        if (state is AuthUiState.Success) {
            onRegisterSuccess()
        }
    }
    AuthLayout("Новый ящик", "Создайте свой адрес в Xyecoc Mail.", onNavigateBack) {
        PermissionNotice()
        AuthField(
            username,
            {
                username =
                    it.filter { c -> c in 'a'..'z' || c in 'A'..'Z' || c.isDigit() || c == '.' }
                        .lowercase()
            },
            "Логин от 10 символов",
            suffix = "@xyecoc.com",
            enabled = access.allGranted,
        )
        AuthField(
            password,
            {
                password = it
                error = null
            },
            "Пароль",
            true,
            enabled = access.allGranted,
        )
        AuthField(
            repeat,
            {
                repeat = it
                error = null
            },
            "Пароль ещё раз",
            true,
            done = true,
            onDone = register,
            enabled = access.allGranted,
        )
        Text(
            "От 8 символов, строчная латинская буква и цифра",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (error != null) MessageStrip(error.orEmpty(), true)
        AuthError(state)
        AuthButton(
            "Создать почту",
            state is AuthUiState.Loading,
            access.allGranted &&
                username.length >= 10 &&
                password.isNotBlank() &&
                repeat.isNotBlank(),
            register,
        )
        TextButton({ ExternalLinks.openSupport(context) }) {
            Text("Нужен короткий адрес? Свяжитесь с нами")
        }
    }
}

@Composable
fun TwoFactorScreen(
    email: String,
    pass: String,
    onSuccess: () -> Unit,
    onNavigateBack: () -> Unit,
    viewModel: AuthViewModel = viewModel(),
) {
    var code by rememberSaveable { mutableStateOf("") }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val access = LocalPermissionAccess.current
    val verify = {
        if (access.allGranted && code.length == 6 && state !is AuthUiState.Loading)
            viewModel.verify2fa(email, pass, code)
    }
    LaunchedEffect(state) {
        if (state is AuthUiState.Success) {
            onSuccess()
        }
    }
    AuthLayout(
        "Подтверждение входа",
        "Введите код из приложения-аутентификатора для $email.",
        onNavigateBack,
    ) {
        PermissionNotice()
        OutlinedTextField(
            code,
            { code = it.filter { c -> c in '0'..'9' }.take(6) },
            label = { Text("Шестизначный код") },
            textStyle = MaterialTheme.typography.headlineMedium,
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            keyboardOptions =
                KeyboardOptions(
                    keyboardType = KeyboardType.NumberPassword,
                    imeAction = ImeAction.Done,
                ),
            keyboardActions = KeyboardActions(onDone = { verify() }),
            modifier = Modifier.fillMaxWidth(),
        )
        AuthError(state)
        AuthButton(
            "Подтвердить вход",
            state is AuthUiState.Loading,
            access.allGranted && code.length == 6,
            verify,
        )
    }
}

@Composable
fun ForgotPasswordScreen(onNavigateBack: () -> Unit, viewModel: AuthViewModel = viewModel()) {
    var email by rememberSaveable { mutableStateOf("") }
    var reserve by rememberSaveable { mutableStateOf(true) }
    var support by rememberSaveable { mutableStateOf(false) }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    AuthLayout(
        "Вернём доступ\nк вашей почте.",
        "Выберите способ восстановления, и мы поможем войти.",
        onNavigateBack,
    ) {
        AuthField(email, { email = it }, "Ваш адрес @xyecoc.com")
        Row(
            Modifier.fillMaxWidth()
                .toggleable(reserve, onValueChange = { reserve = it })
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(reserve, null)
            Spacer(Modifier.width(12.dp))
            Text(
                "Через резервный email",
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Row(
            Modifier.fillMaxWidth()
                .toggleable(support, onValueChange = { support = it })
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(support, null)
            Spacer(Modifier.width(12.dp))
            Text(
                "С помощью поддержки",
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        AuthError(state)
        if (state is AuthUiState.MessageSent)
            MessageStrip(
                "Запрос отправлен. Проверьте резервную почту или дождитесь ответа поддержки.",
            )
        AuthButton(
            "Восстановить доступ",
            state is AuthUiState.Loading,
            email.isNotBlank() && (reserve || support),
        ) {
            viewModel.forgotPassword(email.trim(), reserve, support)
        }
    }
}
