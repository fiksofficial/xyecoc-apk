package com.xyecoc.mail.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.xyecoc.mail.R
import com.xyecoc.mail.XyecocApp
import com.xyecoc.mail.data.model.MailPreview
import com.xyecoc.mail.util.DateUtils
import com.xyecoc.mail.util.GravatarUtils
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow

@Composable
fun currentWindowSize(): DpSize {
    val size = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) { DpSize(size.width.toDp(), size.height.toDp()) }
}

@Composable
fun MailAvatar(name: String, email: String = "", size: Dp = 44.dp) {
    val colors = MaterialTheme.colorScheme
    val colorBucket = (name.hashCode() and Int.MAX_VALUE) % 3
    val background =
        when (colorBucket) {
            0 -> colors.primaryContainer
            1 -> colors.secondaryContainer
            else -> colors.tertiaryContainer
        }
    val foreground =
        when (colorBucket) {
            0 -> colors.onPrimaryContainer
            1 -> colors.onSecondaryContainer
            else -> colors.onTertiaryContainer
        }
    val avatarProvider by
        remember {
            runCatching { XyecocApp.instance.securePrefs.avatarProviderFlow }
                .getOrElse { MutableStateFlow("local") }
        }.collectAsStateWithLifecycle()
    val url = remember(email, avatarProvider) { GravatarUtils.getUrl(email, avatarProvider) }
    val initial = remember(name) { name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?" }
    Box(
        Modifier.size(size)
            .clip(RoundedCornerShape(14.dp))
            .background(background)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Text(
            initial,
            style = MaterialTheme.typography.titleMedium,
            color = foreground,
        )
        if (url.isNotBlank()) key(url) {
            AsyncImage(url, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

@Composable
fun AccountAvatar(email: String) {
    val address = email.trim()
    MailAvatar(name = address.ifBlank { "@" }, email = address, size = 44.dp)
}

@Composable
fun BrandMark() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BrandLogo(Modifier.size(42.dp))
        Text(
            "xyecoc.com",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun BrandLogo(modifier: Modifier = Modifier) {
    Image(painterResource(R.drawable.xyecoc_logo), null, modifier, contentScale = ContentScale.Fit)
}

@Composable
fun AppBackBar(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    TopAppBar(
        title = {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        navigationIcon = {
            IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
        },
        actions = actions,
        colors =
            TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
            ),
    )
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        modifier,
        style = MaterialTheme.typography.labelSmall,
        letterSpacing = 1.5.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    message: String,
    action: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier.padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(88.dp)
                .background(
                    MaterialTheme.colorScheme.secondaryContainer,
                    RoundedCornerShape(28.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon,
                null,
                Modifier.size(36.dp),
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
        Spacer(Modifier.height(24.dp))
        Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        OutlinedButton(onClick = onAction) { Text(action) }
    }
}

@Composable
fun MessageStrip(text: String, isError: Boolean = false, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color =
            if (isError) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(16.dp),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                if (isError) Icons.Default.ErrorOutline else Icons.Default.Info,
                null,
                Modifier.size(20.dp),
                tint =
                    if (isError) MaterialTheme.colorScheme.onErrorContainer
                    else MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color =
                    if (isError) MaterialTheme.colorScheme.onErrorContainer
                    else MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

internal fun tagTint(raw: String?, fallback: Color): Color {
    val hex = raw?.trim()?.removePrefix("#") ?: return fallback
    if (hex.length != 6 || hex.any { it.digitToIntOrNull(16) == null }) return fallback
    return Color(0xFF000000L or hex.toLong(16))
}

@Composable
fun TagMarker(raw: String?, size: Dp = 18.dp) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(size).background(tagTint(raw, colors.primary), CircleShape)
        .border(1.dp, colors.onSurface.copy(alpha = 0.20f), CircleShape))
}

@Composable
fun MailTagBadge(name: String, color: String?, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val tint = tagTint(color, colors.primary)
    Row(
        modifier.background(tint.copy(alpha = 0.12f).compositeOver(colors.surface), CircleShape)
            .border(1.dp, tint.copy(alpha = 0.3f), CircleShape)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        TagMarker(color, 10.dp)
        Text(name, style = MaterialTheme.typography.labelMedium, color = colors.onSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun MailListItem(
    mail: MailPreview,
    onClick: () -> Unit,
    onStarClick: () -> Unit,
    onSelect: () -> Unit,
    selected: Boolean,
    selecting: Boolean,
    modifier: Modifier = Modifier,
) {
    val outgoing = mail.folder == "sent" || mail.folder == "draft"
    val name = if (outgoing) mail.to.ifBlank { "Без получателя" } else mail.getDisplayName()
    val date = remember(mail.createdAt, Locale.getDefault(), ZoneId.systemDefault()) {
        DateUtils.formatDate(mail.createdAt)
    }
    val colors = MaterialTheme.colorScheme
    val unread = !mail.read && !outgoing
    val tag = mail.tagName?.takeIf { it.isNotBlank() }
        ?: mail.folder.takeIf { it.startsWith("tag:") }?.removePrefix("tag:")
    val tint = tagTint(mail.tagColor, colors.primary)
    Surface(
        color = when {
            selected -> colors.primaryContainer
            tag != null -> tint.copy(alpha = 0.12f).compositeOver(colors.surface)
            else -> colors.surface
        },
        contentColor = if (selected) colors.onPrimaryContainer else colors.onSurface,
        shape = RoundedCornerShape(18.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.combinedClickable(
                onClick = if (selecting) onSelect else onClick,
                onLongClick = onSelect,
                onLongClickLabel = "Выбрать письмо",
            ).semantics {
                if (selecting) this.selected = selected
                stateDescription = if (mail.read) "Прочитано" else "Не прочитано"
            }.padding(start = 8.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        ) {
            IconToggleButton(checked = selected, onCheckedChange = { onSelect() },
                modifier = Modifier.semantics { contentDescription = "Выбрать письмо «${mail.getDisplaySubject()}»" },
            ) {
                if (selected) Icon(Icons.Default.CheckCircle, null, Modifier.size(36.dp), tint = colors.primary)
                else MailAvatar(name, if (outgoing) "" else mail.fromEmail, size = 40.dp)
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f).align(Alignment.CenterVertically).padding(vertical = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (unread) {
                        Box(Modifier.size(7.dp).background(colors.primary, CircleShape))
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        if (outgoing) "Кому: $name" else name,
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (unread) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        date,
                        Modifier.padding(start = 6.dp, end = 10.dp).widthIn(max = 104.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (unread) colors.primary else colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(Modifier.heightIn(min = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            mail.getDisplaySubject(),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (mail.snippet.isNotBlank() && mail.subject.isNotBlank())
                            Text(
                                mail.snippet,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        if (tag != null) MailTagBadge(tag, mail.tagColor, Modifier.padding(top = 5.dp))
                    }
                    if (mail.hasAttachments)
                        Icon(Icons.Default.AttachFile, "Есть вложения", Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                    if (!selecting) {
                        // Keep the full touch target centered on the subject without stretching its line.
                        IconToggleButton(
                            checked = mail.important,
                            onCheckedChange = { onStarClick() },
                            modifier = Modifier.height(20.dp).wrapContentHeight(unbounded = true),
                        ) {
                            Icon(
                                if (mail.important) Icons.Default.Star else Icons.Outlined.StarBorder,
                                if (mail.important) "Убрать из важных" else "Добавить в важные",
                                Modifier.size(20.dp),
                                tint = if (mail.important) colors.primary else colors.outline,
                            )
                        }
                    } else Spacer(Modifier.width(12.dp))
                }
            }
        }
    }
}
