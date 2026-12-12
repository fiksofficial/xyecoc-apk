package com.xyecoc.mail.ui.screens.support

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xyecoc.mail.ui.components.*
import com.xyecoc.mail.ui.viewmodel.SupportViewModel
import com.xyecoc.mail.util.ExternalLinks

private val TICKET_TYPES =
    listOf("question" to "Вопрос", "bug" to "Ошибка", "payment" to "Оплата")

@Composable
fun SupportScreen(onNavigateBack: () -> Unit, viewModel: SupportViewModel = viewModel()) {
    val feedbacks by viewModel.feedbacks.collectAsStateWithLifecycle()
    val loading by viewModel.isLoading.collectAsStateWithLifecycle()
    val error by viewModel.loadError.collectAsStateWithLifecycle()
    val sending by viewModel.isSending.collectAsStateWithLifecycle()
    var create by rememberSaveable { mutableStateOf(false) }
    var type by rememberSaveable { mutableStateOf("question") }
    var subject by rememberSaveable { mutableStateOf("") }
    var message by rememberSaveable { mutableStateOf("") }
    var sendError by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    Scaffold(
        topBar = {
            AppBackBar("Поддержка", onNavigateBack) {
                IconButton(viewModel::refresh, enabled = !loading) {
                    Icon(Icons.Default.Refresh, "Обновить обращения")
                }
            }
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { create = true },
                icon = { Icon(Icons.Default.Add, null) },
                text = { Text("Задать вопрос") },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 112.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                SectionLabel("Есть вопрос?")
                Text(
                    "Мы рядом.",
                    style = MaterialTheme.typography.displaySmall,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
                Text(
                    "Поможем разобраться с почтой и выслушаем ваши идеи.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(24.dp))
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Column(Modifier.fillMaxWidth().padding(20.dp)) {
                        Icon(
                            Icons.Default.SupportAgent,
                            null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Spacer(Modifier.height(16.dp))
                        Text("Удобнее в Telegram?", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Быстрая связь с нашей командой",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(
                            {
                                if (!ExternalLinks.open(context, "https://t.me/m/cvuQusUtYzZk"))
                                    Toast.makeText(
                                            context,
                                            "Не удалось открыть Telegram",
                                            Toast.LENGTH_SHORT,
                                        )
                                        .show()
                            },
                        ) {
                            Text("Открыть Telegram")
                            Spacer(Modifier.width(8.dp))
                            Icon(Icons.Default.NorthEast, null, Modifier.size(16.dp))
                        }
                        TextButton({ ExternalLinks.open(context, "https://t.me/m/0asmI6p2OWU0") }) {
                            Text("Запросить доступ к отправке")
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
                SectionLabel("Мои обращения")
            }
            if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (error != null) item { MessageStrip(error.orEmpty(), true) }
            if (!loading && feedbacks.isEmpty())
                item {
                    Text(
                        "Пока без вопросов. Новые обращения и ответы поддержки появятся здесь.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            items(feedbacks, key = { it.id }) { ticket ->
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        SectionLabel(
                            when (ticket.type) {
                                "bug" -> "Ошибка"
                                "payment" -> "Оплата"
                                else -> "Вопрос"
                            },
                        )
                        Text(ticket.subject, style = MaterialTheme.typography.titleMedium)
                        Text(ticket.message, style = MaterialTheme.typography.bodyMedium)
                        if (!ticket.support.isNullOrBlank()) {
                            HorizontalDivider()
                            Text(
                                "Ответ команды",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(ticket.support, style = MaterialTheme.typography.bodyMedium)
                        }
                        Text(
                            ticket.updatedAt.substringBefore('T'),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
    val sheetState =
        rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { !sending || it != SheetValue.Hidden },
        )
    if (create)
        ModalBottomSheet(
            onDismissRequest = { if (!sending) create = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text("Чем можем помочь?", style = MaterialTheme.typography.headlineMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TICKET_TYPES.forEach { (value, title) ->
                        FilterChip(type == value, { type = value }, label = { Text(title) })
                    }
                }
                OutlinedTextField(
                    subject,
                    { subject = it },
                    label = { Text("Коротко о вопросе") },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !sending,
                )
                OutlinedTextField(
                    message,
                    { message = it },
                    label = { Text("Расскажите подробнее") },
                    minLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !sending,
                )
                if (sendError != null) MessageStrip(sendError.orEmpty(), true)
                Button(
                    onClick = {
                        sendError = null
                        viewModel.createTicket(
                            type,
                            subject.trim(),
                            message.trim(),
                            {
                                create = false
                                subject = ""
                                message = ""
                            },
                            { sendError = it },
                        )
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    enabled = !sending && subject.isNotBlank() && message.isNotBlank(),
                ) {
                    if (sending)
                        CircularProgressIndicator(
                            Modifier.size(22.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.dp,
                        )
                    else Text("Отправить обращение")
                }
            }
        }
}
