package com.xyecoc.mail.data.model

data class MailActionPayload(
    val mailId: Long,
    val action: String,
    val value: Any? = null,
    val folder: String? = null
)

data class BatchDeletePayload(
    val mailIds: List<Long>,
    val folder: String? = null
)

data class MarkAllReadPayload(
    val folder: String = "inbox"
)

data class SendMailPayload(
    val recipients: List<String>,
    val subject: String,
    val messageHtml: String,
    val isDraft: Boolean = false,
    val attachments: List<OutboxAttachmentMeta> = emptyList(),
    val draftId: Long? = null,
    val replyToMailId: Long? = null,
    val from: String? = null
)

data class OutboxAttachmentMeta(
    val fileName: String,
    val filePath: String,
    val mimeType: String? = null,
    val sizeBytes: Long = 0L
)

data class ReportViolationPayload(
    val mailId: Long,
    val violationType: String,
    val folder: String? = null,
)

data class BlockSenderPayload(
    val mailId: Long,
    val folder: String? = null,
)
