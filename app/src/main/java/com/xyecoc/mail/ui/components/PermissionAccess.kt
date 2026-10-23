package com.xyecoc.mail.ui.components

import androidx.compose.runtime.staticCompositionLocalOf

data class PermissionAccess(
    val allGranted: Boolean = false,
    val request: () -> Unit = {},
)

val LocalPermissionAccess = staticCompositionLocalOf { PermissionAccess() }
