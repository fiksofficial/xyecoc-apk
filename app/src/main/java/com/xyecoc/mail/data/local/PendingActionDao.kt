package com.xyecoc.mail.data.local

import androidx.room.*
import com.xyecoc.mail.data.local.entity.PendingAction
import kotlinx.coroutines.flow.Flow

@Dao
interface PendingActionDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAction(action: PendingAction): Long

    @Update
    suspend fun updateAction(action: PendingAction)

    @Query("DELETE FROM pending_actions WHERE id = :id")
    suspend fun deleteActionById(id: Long)

    @Query("SELECT * FROM pending_actions WHERE id = :id")
    suspend fun getActionById(id: Long): PendingAction?

    @Query("SELECT * FROM pending_actions WHERE status = 'PENDING' OR (status = 'FAILED_RETRYABLE' AND (last_attempt_at IS NULL OR last_attempt_at <= :retryBefore)) ORDER BY created_at ASC")
    suspend fun getPendingActionsFifo(retryBefore: Long): List<PendingAction>

    @Query("SELECT * FROM pending_actions WHERE action_type = 'SEND_MAIL' AND status != 'FAILED_PERMANENT' ORDER BY created_at DESC")
    fun getOutboxActions(): Flow<List<PendingAction>>

    @Query("SELECT COUNT(*) FROM pending_actions WHERE action_type = 'SEND_MAIL' AND status IN ('PENDING', 'IN_PROGRESS', 'FAILED_RETRYABLE')")
    fun getOutboxCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM pending_actions WHERE status IN ('PENDING', 'IN_PROGRESS', 'FAILED_RETRYABLE')")
    fun getTotalPendingCount(): Flow<Int>

    @Query("UPDATE pending_actions SET status = :status WHERE id = :id")
    suspend fun updateStatus(id: Long, status: String)

    @Query("""
        UPDATE pending_actions 
        SET status = :status, 
            retry_count = retry_count + 1, 
            last_attempt_at = :attemptAt, 
            last_error = :error 
        WHERE id = :id
    """)
    suspend fun markFailedRetryable(id: Long, status: String, attemptAt: Long, error: String?)

    @Query("DELETE FROM pending_actions WHERE status = 'COMPLETED'")
    suspend fun purgeCompleted()

    @Query("DELETE FROM pending_actions")
    suspend fun clearAll()
}
