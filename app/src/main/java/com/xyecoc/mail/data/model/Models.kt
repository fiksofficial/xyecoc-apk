package com.xyecoc.mail.data.model

import androidx.compose.runtime.Immutable
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.annotations.SerializedName

@Immutable
@Entity(
    tableName = "mails",
    indices = [
        Index(value = ["folder", "id"]),
        Index(value = ["folder", "read"]),
        Index(value = ["folder"])
    ]
)
data class MailItem(
    @PrimaryKey val id: Long = 0L,
    val subject: String = "",
    val snippet: String = "",
    val sender: String = "",
    @SerializedName("from_name") val fromName: String = "",
    @SerializedName("from_email") val fromEmail: String = "",
    val to: String = "",
    val message: String? = null,
    @SerializedName("created_at") val createdAt: String = "",
    val read: Boolean = false,
    val important: Boolean = false,
    @SerializedName("tag_name") val tagName: String? = null,
    @SerializedName("tag_color") val tagColor: String? = null,
    val folder: String = "inbox",
    val hasAttachments: Boolean = false
) {
    fun getDisplayName(): String {
        val cleanFromName = com.xyecoc.mail.util.CloudflareUtils.cleanText(fromName)
        val cleanFromEmail = com.xyecoc.mail.util.CloudflareUtils.cleanText(fromEmail)
        val cleanSender = com.xyecoc.mail.util.CloudflareUtils.cleanText(sender)

        return when {
            cleanFromName.isNotBlank() && !cleanFromName.contains('*') -> cleanFromName
            cleanFromEmail.isNotBlank() && !cleanFromEmail.contains('*') -> cleanFromEmail
            cleanSender.isNotBlank() && !cleanSender.contains('*') -> cleanSender
            cleanFromName.isNotBlank() -> cleanFromName
            cleanSender.isNotBlank() -> cleanSender
            cleanFromEmail.isNotBlank() -> cleanFromEmail
            else -> "Неизвестный"
        }
    }

    fun getDisplaySubject(): String {
        val raw = subject.ifBlank { snippet.ifBlank { "Без темы" } }
        return com.xyecoc.mail.util.CloudflareUtils.cleanText(raw)
    }
}

/**
 * Lightweight projection for inbox list — excludes the heavy `message` column.
 * Maps to the same `mails` table via Room's automatic column matching.
 */
@Immutable
data class MailPreview(
    val id: Long = 0L,
    val subject: String = "",
    val snippet: String = "",
    val sender: String = "",
    val fromName: String = "",
    val fromEmail: String = "",
    val to: String = "",
    val createdAt: String = "",
    val read: Boolean = false,
    val important: Boolean = false,
    val tagName: String? = null,
    val tagColor: String? = null,
    val folder: String = "inbox",
    val hasAttachments: Boolean = false
) {
    fun getDisplayName(): String {
        val cleanFromName = com.xyecoc.mail.util.CloudflareUtils.cleanText(fromName)
        val cleanFromEmail = com.xyecoc.mail.util.CloudflareUtils.cleanText(fromEmail)
        val cleanSender = com.xyecoc.mail.util.CloudflareUtils.cleanText(sender)

        return when {
            cleanFromName.isNotBlank() && !cleanFromName.contains('*') -> cleanFromName
            cleanFromEmail.isNotBlank() && !cleanFromEmail.contains('*') -> cleanFromEmail
            cleanSender.isNotBlank() && !cleanSender.contains('*') -> cleanSender
            cleanFromName.isNotBlank() -> cleanFromName
            cleanSender.isNotBlank() -> cleanSender
            cleanFromEmail.isNotBlank() -> cleanFromEmail
            else -> "Неизвестный"
        }
    }

    fun getDisplaySubject(): String {
        val raw = subject.ifBlank { snippet.ifBlank { "Без темы" } }
        return com.xyecoc.mail.util.CloudflareUtils.cleanText(raw)
    }
}

data class Attachment(
    val id: Long = 0,
    @SerializedName("file_name", alternate = ["filename", "name"]) val fileName: String = "",
    @SerializedName("file_size", alternate = ["size"]) val fileSize: Long = 0,
    val extension: String = "",
    val content: String? = null,
    @SerializedName("created_at") val createdAt: String = ""
)

data class MailDetails(
    val id: Long = 0,
    val subject: String? = null,
    val snippet: String? = null,
    val sender: String? = null,
    @SerializedName("from_name") val fromName: String? = null,
    @SerializedName("from_email") val fromEmail: String? = null,
    val to: String? = null,
    val message: String? = null,
    @SerializedName("created_at") val createdAt: String? = null,
    val read: Boolean = false,
    val important: Boolean = false,
    val attachments: List<Attachment?> = emptyList()
) {
    fun getDisplayName(): String {
        val cleanFromName = fromName?.let { com.xyecoc.mail.util.CloudflareUtils.cleanText(it) }
        val cleanFromEmail = fromEmail?.let { com.xyecoc.mail.util.CloudflareUtils.cleanText(it) }
        val cleanSender = sender?.let { com.xyecoc.mail.util.CloudflareUtils.cleanText(it) }

        return when {
            !cleanFromName.isNullOrBlank() && !cleanFromName.contains('*') -> cleanFromName
            !cleanFromEmail.isNullOrBlank() && !cleanFromEmail.contains('*') -> cleanFromEmail
            !cleanSender.isNullOrBlank() && !cleanSender.contains('*') -> cleanSender
            !cleanFromName.isNullOrBlank() -> cleanFromName
            !cleanSender.isNullOrBlank() -> cleanSender
            !cleanFromEmail.isNullOrBlank() -> cleanFromEmail
            else -> "Неизвестный"
        }
    }

    fun getDisplaySubject(): String {
        val raw = subject?.takeIf { it.isNotBlank() }
            ?: snippet?.takeIf { it.isNotBlank() }
            ?: "Без темы"
        return com.xyecoc.mail.util.CloudflareUtils.cleanText(raw)
    }

    @Suppress("USELESS_ELVIS", "UNCHECKED_CAST")
    fun getValidAttachments(): List<Attachment> {
        return ((attachments as List<Attachment?>?) ?: emptyList()).filterNotNull()
    }
}

@Immutable
@Entity(tableName = "folders")
data class Folder(
    @PrimaryKey val id: Long = 0L,
    val name: String = "",
    val from: String? = null,
    val contains: String? = null,
    val unreadCount: Int = 0
)

@Immutable
@Entity(tableName = "tags")
data class Tag(
    @PrimaryKey val id: Long = 0L,
    val name: String = "",
    val color: String = "",
    val from: String? = null,
    val contains: String? = null
)

@Immutable
@Entity(tableName = "filters")
data class FilterItem(
    @PrimaryKey val id: Long = 0L,
    val from: String = "",
    val contains: String = "",
    val folder: Long? = null,
    val action: String = "move"
)

@Immutable
@Entity(tableName = "aliases")
data class AliasAddress(
    @PrimaryKey val id: Long = 0L,
    val email: String = ""
)

@Entity(tableName = "accounts")
data class UserAccount(
    @PrimaryKey val email: String = "",
    val token: String = "",
    val firstName: String = "",
    val lastName: String = "",
    val signature: String = "",
    val signatureReply: Boolean = true,
    val signatureNew: Boolean = true,
    val twoFactor: Boolean = false,
    val reserveEmail: String? = null,
    val deletedAt: String? = null,
    val role: Int = 1
)

data class SecurityInfo(
    val twoFactor: Boolean = false,
    val reserveEmail: String? = null,
    val deletedAt: String? = null
)

@Immutable
@Entity(tableName = "feedbacks")
data class FeedbackItem(
    @PrimaryKey val id: Long = 0L,
    @SerializedName("first_name") val firstName: String = "",
    val type: String = "question",
    val subject: String = "",
    val message: String = "",
    val support: String? = null,
    val read: Boolean = false,
    @SerializedName("updated_at") val updatedAt: String = ""
)

data class ApiResponse<T>(
    val status: Int? = null,
    val message: String? = null,
    val data: JsonElement? = null,
    val token: String? = null,
    val service: String? = null,
    val action: String? = null,
    val error: String? = null,
    val httpStatusCode: Int? = null,
    val total: JsonElement? = null,
    val mails: List<MailItem>? = null,
    val mail: MailDetails? = null,
    val folders: List<Folder>? = null,
    val tags: List<Tag>? = null,
    val filters: List<FilterItem>? = null,
    val addresses: List<AliasAddress>? = null,
    val questions: List<FeedbackItem>? = null,
    @SerializedName("last_mail_id") val lastMailId: Long? = null,
    @SerializedName("nothing_changed") val nothingChanged: Boolean? = null,
    val id: Long? = null,
    val email: String? = null,
    @SerializedName("first_name") val firstName: String? = null,
    @SerializedName("last_name") val lastName: String? = null,
    val signature: String? = null,
    @SerializedName("signature_reply") val signatureReply: Boolean? = null,
    @SerializedName("signature_new") val signatureNew: Boolean? = null,
    @SerializedName("two_factor") val twoFactor: JsonElement? = null,
    @SerializedName("reserve_email") val reserveEmail: String? = null,
    @SerializedName("deleted_at") val deletedAt: String? = null,
    @SerializedName("storage_used") val storageUsed: Double? = null,
    @SerializedName("storage_total") val storageTotal: Long? = null,
    val qr: String? = null,
    @SerializedName("qr_image") val qrImage: String? = null,
    val secret: String? = null,
    @SerializedName("sent_access") val sentAccess: Int? = null,
    @SerializedName("group") val group: Int? = null,
    val security: String? = null
) {
    val hasPrivateAccountPayload: Boolean
        get() = security == "private" &&
            (id != null || !email.isNullOrBlank() || firstName != null || signature != null ||
                twoFactor != null || reserveEmail != null || storageUsed != null || storageTotal != null ||
                sentAccess != null || group != null ||
                !qr.isNullOrBlank() || !qrImage.isNullOrBlank() || !secret.isNullOrBlank())

    val hasValidPayload: Boolean
        get() = mails != null || mail != null || folders != null || tags != null ||
            filters != null || addresses != null || questions != null ||
            data != null || !token.isNullOrBlank() || nothingChanged == true ||
            lastMailId != null || total != null ||
            !qr.isNullOrBlank() || !qrImage.isNullOrBlank() || !secret.isNullOrBlank() ||
            hasPrivateAccountPayload

    fun isSuccess(): Boolean {
        if (error != null) return false
        if (status == 1) return true
        if (hasPrivateAccountPayload && message == null) return true
        if (status == 0) return false
        return hasValidPayload
    }

    fun isTwoFactorEnabled(): Boolean = try {
        when {
            twoFactor == null || twoFactor.isJsonNull -> false
            twoFactor.isJsonPrimitive && twoFactor.asJsonPrimitive.isBoolean -> twoFactor.asBoolean
            twoFactor.isJsonPrimitive && twoFactor.asJsonPrimitive.isNumber -> twoFactor.asInt != 0
            twoFactor.isJsonPrimitive -> twoFactor.asString.isNotBlank() &&
                !twoFactor.asString.equals("false", ignoreCase = true) && twoFactor.asString != "0"
            else -> false
        }
    } catch (_: Exception) {
        false
    }

    fun extractToken(): String? {
        if (!token.isNullOrBlank()) return token
        if (data == null) return null
        return try {
            if (data.isJsonPrimitive && data.asJsonPrimitive.isString) {
                data.asString
            } else if (data.isJsonObject && data.asJsonObject.has("token")) {
                data.asJsonObject.get("token").asString
            } else {
                null
            }
        } catch (e: Exception) {
            null
        }
    }

    fun getMailDetails(): MailDetails? {
        if (mail != null) return com.xyecoc.mail.util.CloudflareUtils.cleanMailDetails(mail)
        if (data == null) return null
        return try {
            val parsed = Gson().fromJson(data, MailDetails::class.java)
            parsed?.let { com.xyecoc.mail.util.CloudflareUtils.cleanMailDetails(it) }
        } catch (e: Exception) {
            null
        }
    }

    fun getTwoFactorQrData(): TwoFactorQrData? {
        if (qr == null || secret.isNullOrBlank()) return null
        return TwoFactorQrData(secret, qr, qrImage ?: "")
    }
}

data class RequestPayload(
    val service: String,
    val action: String,
    val token: String = "",
    val currentLang: String = "ru",
    val params: Any? = null,
    val data: Any? = null,
    @SerializedName("search_text") val searchText: String? = null,
    @SerializedName("last_mail_id") val lastMailId: Long? = null,
    val page: Int? = null,
    val draft: Boolean? = null,
    @com.google.gson.annotations.SerializedName("draft_id") val draftId: Long? = null,
    @SerializedName("page_id") val pageId: String? = null
)

data class ForgotPasswordData(
    val email: String,
    @SerializedName("reserve_email") val reserveEmail: Boolean,
    @SerializedName("forgot_support") val forgotSupport: Boolean
)

data class TwoFactorQrData(
    val secret: String = "",
    val qr: String = "",
    val qrImage: String = ""
)
