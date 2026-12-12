package com.xyecoc.mail.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "pending_actions",
    indices = [
        Index(value = ["status", "created_at"]),
        Index(value = ["action_type"]),
        Index(value = ["mail_id"])
    ]
)
data class PendingAction(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    @ColumnInfo(name = "action_type")
    val actionType: String,

    @ColumnInfo(name = "payload_json")
    val payloadJson: String,

    @ColumnInfo(name = "previous_state_json")
    val previousStateJson: String? = null,

    @ColumnInfo(name = "mail_id")
    val mailId: Long? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "retry_count")
    val retryCount: Int = 0,

    @ColumnInfo(name = "last_attempt_at")
    val lastAttemptAt: Long? = null,

    @ColumnInfo(name = "last_error")
    val lastError: String? = null,

    @ColumnInfo(name = "status")
    val status: String = ActionStatus.PENDING.name
)

enum class ActionType {
    MAIL_ACTION,
    ASSIGN_TAG,
    BATCH_DELETE,
    MARK_ALL_READ,
    SEND_MAIL,
    REPORT_VIOLATION,
    BLOCK_SENDER
}

enum class ActionStatus {
    PENDING,
    IN_PROGRESS,
    FAILED_RETRYABLE,
    FAILED_PERMANENT
}
