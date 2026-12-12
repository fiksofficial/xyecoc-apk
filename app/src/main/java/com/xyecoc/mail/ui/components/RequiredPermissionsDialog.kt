package com.xyecoc.mail.ui.components

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.xyecoc.mail.MainActivity

object PermissionUtils {
    private fun appSavingIntent() = Intent("com.transsion.batterylab.app_saving")
        .setPackage("com.transsion.batterylab")

    fun hasAppSavingSettings(context: Context): Boolean =
        appSavingIntent().resolveActivity(context.packageManager) != null

    fun openAppSavingSettings(context: Context) {
        try {
            context.startActivity(appSavingIntent())
        } catch (_: android.content.ActivityNotFoundException) {
            openAppSettings(context)
        } catch (_: SecurityException) {
            openAppSettings(context)
        }
    }

    fun hasRequiredPermissions(context: Context): Boolean =
        hasNotificationPermission(context) &&
            isBatteryOptimizationIgnored(context) &&
            hasExactAlarmPermission(context)

    fun hasNotificationPermission(context: Context): Boolean {
        val areEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        if (!areEnabled) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun isBatteryOptimizationIgnored(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            return powerManager?.isIgnoringBatteryOptimizations(context.packageName) ?: true
        }
        return true
    }

    fun hasExactAlarmPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val alarmManager =
                context.getSystemService(Context.ALARM_SERVICE) as? android.app.AlarmManager
            alarmManager?.canScheduleExactAlarms() ?: true
        } else {
            true
        }
    }

    fun requestExactAlarmPermission(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                val intent =
                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                        data = Uri.parse("package:${context.packageName}")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                context.startActivity(intent)
            } catch (_: Exception) {
                openAppSettings(context)
            }
        }
    }

    fun openNotificationSettings(context: Context) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val intent =
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                context.startActivity(intent)
            } else {
                openAppSettings(context)
            }
        } catch (_: Exception) {
            openAppSettings(context)
        }
    }

    fun requestIgnoreBatteryOptimization(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val intent =
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:${context.packageName}")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                context.startActivity(intent)
            } catch (_: Exception) {
                try {
                    val intent =
                        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    context.startActivity(intent)
                } catch (_: Exception) {
                    openAppSettings(context)
                }
            }
        }
    }

    fun openAppSettings(context: Context) {
        try {
            val intent =
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", context.packageName, null)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            context.startActivity(intent)
        } catch (_: Exception) {}
    }
}

@Composable
fun RequiredPermissionsDialog(
    modifier: Modifier = Modifier,
    onPermissionsChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasNotification by remember {
        mutableStateOf(PermissionUtils.hasNotificationPermission(context))
    }
    var hasBattery by remember {
        mutableStateOf(PermissionUtils.isBatteryOptimizationIgnored(context))
    }
    var hasExactAlarm by remember {
        mutableStateOf(PermissionUtils.hasExactAlarmPermission(context))
    }
    var isDismissed by rememberSaveable { mutableStateOf(false) }

    // Launcher for POST_NOTIFICATIONS (Android 13+)
    val notificationLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            hasNotification = PermissionUtils.hasNotificationPermission(context)
            if (!granted && !hasNotification) {
                PermissionUtils.openNotificationSettings(context)
            }
        }

    // Refresh status when returning from System Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val notif = PermissionUtils.hasNotificationPermission(context)
                val batt = PermissionUtils.isBatteryOptimizationIgnored(context)
                val exact = PermissionUtils.hasExactAlarmPermission(context)
                hasNotification = notif
                hasBattery = batt
                hasExactAlarm = exact
                if (notif && batt && exact) {
                    MainActivity.syncPeriodicWork(context)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val allGranted =
        hasNotification &&
            hasBattery &&
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || hasExactAlarm)
    LaunchedEffect(allGranted) { onPermissionsChanged(allGranted) }

    if (!allGranted && !isDismissed) {
        AlertDialog(
            modifier = modifier,
            onDismissRequest = { isDismissed = true },
            title = { Text("Разрешения для почты", style = MaterialTheme.typography.titleLarge) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("Чтобы войти и получать новые письма в фоне, включите доступ в настройках телефона.")
                    PermissionItemRow(
                        icon = Icons.Outlined.NotificationsActive,
                        title = "Уведомления",
                        description = "Сообщать о новых письмах",
                        isGranted = hasNotification,
                    ) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        else PermissionUtils.openNotificationSettings(context)
                    }
                    PermissionItemRow(
                        icon = Icons.Outlined.Bolt,
                        title = "Фоновая работа",
                        description = "Проверять почту при энергосбережении",
                        isGranted = hasBattery,
                    ) { PermissionUtils.requestIgnoreBatteryOptimization(context) }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        PermissionItemRow(
                            icon = Icons.Outlined.NotificationsActive,
                            title = "Точные таймеры",
                            description = "Проверять почту по расписанию",
                            isGranted = hasExactAlarm,
                        ) { PermissionUtils.requestExactAlarmPermission(context) }
                    }
                }
            },
            confirmButton = { TextButton({ isDismissed = true }) { Text("Позже") } },
        )
    }
}

@Composable
private fun PermissionItemRow(
    icon: ImageVector,
    title: String,
    description: String,
    isGranted: Boolean,
    onGrantClick: () -> Unit,
) {
    Surface(
        onClick = onGrantClick,
        enabled = !isGranted,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (isGranted) Icons.Default.CheckCircle else icon,
                    null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(title, style = MaterialTheme.typography.titleSmall)
            }
            Text(description, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                if (isGranted) "Разрешено" else "Включить",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
