package com.xyecoc.mail.data.local

import androidx.room.*
import com.xyecoc.mail.data.model.*
import kotlinx.coroutines.flow.Flow

@Dao
interface MailDao {
    @Query("SELECT * FROM mails WHERE folder = :folder ORDER BY id DESC")
    fun getMailsByFolder(folder: String): Flow<List<MailItem>>

    @Query("SELECT * FROM mails WHERE folder = :folder ORDER BY id DESC LIMIT :limit OFFSET :offset")
    fun getMailsByFolderPaged(folder: String, limit: Int, offset: Int): Flow<List<MailItem>>

    @Query("""
        SELECT id, subject, snippet, sender, fromName, fromEmail, `to`, createdAt,
               read, important, tagName, tagColor, folder, hasAttachments
        FROM mails WHERE folder = :folder ORDER BY id DESC
    """)
    fun getMailPreviewsByFolder(folder: String): Flow<List<MailPreview>>

    @Query("SELECT * FROM mails WHERE id = :mailId")
    suspend fun getMailById(mailId: Long): MailItem?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMails(mails: List<MailItem>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMail(mail: MailItem)

    @Query("UPDATE mails SET read = :isRead WHERE id = :mailId")
    suspend fun updateReadStatus(mailId: Long, isRead: Boolean)

    @Query("UPDATE mails SET important = :isImportant WHERE id = :mailId")
    suspend fun updateImportantStatus(mailId: Long, isImportant: Boolean)

    @Query("UPDATE mails SET folder = :newFolder WHERE id = :mailId")
    suspend fun moveToFolder(mailId: Long, newFolder: String)

    @Query("DELETE FROM mails WHERE id = :mailId")
    suspend fun deleteMail(mailId: Long)

    @Query("DELETE FROM mails WHERE id IN (:mailIds)")
    suspend fun deleteMails(mailIds: List<Long>)

    @Query("DELETE FROM mails WHERE folder = :folder")
    suspend fun clearFolder(folder: String)

    @Query("SELECT COUNT(*) FROM mails WHERE folder = :folder AND read = 0")
    fun getUnreadCount(folder: String = "inbox"): Flow<Int>

    @Transaction
    @Query("DELETE FROM mails WHERE folder = :folder AND id >= :minId AND id NOT IN (:fetchedIds)")
    suspend fun deleteMailsNotInList(folder: String, minId: Long, fetchedIds: List<Long>)

    @Transaction
    @Query("DELETE FROM mails WHERE folder = :folder AND id >= :minId AND id <= :maxId AND id NOT IN (:fetchedIds)")
    suspend fun deleteMailsNotInListRange(folder: String, minId: Long, maxId: Long, fetchedIds: List<Long>)

    @Query("SELECT MAX(id) FROM mails WHERE folder = :folder")
    suspend fun getMaxMailId(folder: String = "inbox"): Long?

    @Query("SELECT id FROM mails WHERE folder = :folder")
    suspend fun getMailIdsByFolder(folder: String = "inbox"): List<Long>

    @Query("UPDATE mails SET read = 1 WHERE folder = :folder")
    suspend fun markFolderAsRead(folder: String)

    @Query("SELECT id FROM mails WHERE folder = :folder AND read = 0")
    suspend fun getUnreadMailIdsByFolder(folder: String): List<Long>

    /** Delete cached mails older than [cutoffTimestamp] (epoch-ms formatted as string in createdAt). */
    @Query("DELETE FROM mails WHERE createdAt < :cutoffTimestamp AND folder NOT IN ('drafts', 'outbox')")
    suspend fun pruneOlderThan(cutoffTimestamp: String): Int
}

@Dao
interface FolderDao {
    @Query("SELECT * FROM folders ORDER BY name ASC")
    fun getAllFolders(): Flow<List<Folder>>

    @Query("SELECT * FROM folders WHERE id = :folderId LIMIT 1")
    suspend fun getFolderById(folderId: Long): Folder?

    @Query("SELECT * FROM folders WHERE name = :name LIMIT 1")
    suspend fun getFolderByName(name: String): Folder?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFolders(folders: List<Folder>)

    @Query("DELETE FROM folders WHERE id = :folderId")
    suspend fun deleteFolder(folderId: Long)

    @Query("DELETE FROM folders")
    suspend fun clearAll()

    /** Atomically replace all folders in a single transaction. */
    @Transaction
    suspend fun replaceAll(folders: List<Folder>) {
        clearAll()
        insertFolders(folders)
    }
}

@Dao
interface TagDao {
    @Query("SELECT * FROM tags ORDER BY name ASC")
    fun getAllTags(): Flow<List<Tag>>

    @Query("SELECT * FROM tags WHERE id = :tagId LIMIT 1")
    suspend fun getTagById(tagId: Long): Tag?

    @Query("SELECT * FROM tags WHERE name = :name LIMIT 1")
    suspend fun getTagByName(name: String): Tag?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTags(tags: List<Tag>)

    @Query("DELETE FROM tags WHERE id = :tagId")
    suspend fun deleteTag(tagId: Long)

    @Query("DELETE FROM tags")
    suspend fun clearAll()

    /** Atomically replace all tags in a single transaction. */
    @Transaction
    suspend fun replaceAll(tags: List<Tag>) {
        clearAll()
        insertTags(tags)
    }
}

@Dao
interface FilterDao {
    @Query("SELECT * FROM filters ORDER BY id DESC")
    fun getAllFilters(): Flow<List<FilterItem>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFilters(filters: List<FilterItem>)

    @Query("DELETE FROM filters WHERE id = :filterId")
    suspend fun deleteFilter(filterId: Long)

    @Query("DELETE FROM filters")
    suspend fun clearAll()

    /** Atomically replace all filters in a single transaction. */
    @Transaction
    suspend fun replaceAll(filters: List<FilterItem>) {
        clearAll()
        insertFilters(filters)
    }
}

@Dao
interface AliasDao {
    @Query("SELECT * FROM aliases ORDER BY email ASC")
    fun getAllAliases(): Flow<List<AliasAddress>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAliases(aliases: List<AliasAddress>)

    @Query("DELETE FROM aliases WHERE id = :aliasId")
    suspend fun deleteAlias(aliasId: Long)

    @Query("DELETE FROM aliases")
    suspend fun clearAll()

    /** Atomically replace all aliases in a single transaction. */
    @Transaction
    suspend fun replaceAll(aliases: List<AliasAddress>) {
        clearAll()
        insertAliases(aliases)
    }
}

@Dao
interface FeedbackDao {
    @Query("SELECT * FROM feedbacks ORDER BY id DESC")
    fun getAllFeedbacks(): Flow<List<FeedbackItem>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFeedbacks(items: List<FeedbackItem>)

    @Query("DELETE FROM feedbacks WHERE id = :id")
    suspend fun deleteFeedback(id: Long)

    @Query("DELETE FROM feedbacks")
    suspend fun clearAll()
}

@Dao
interface AccountDao {
    @Query("SELECT * FROM accounts WHERE email = :email")
    suspend fun getAccount(email: String): UserAccount?

    @Query("SELECT * FROM accounts")
    fun getAllAccounts(): Flow<List<UserAccount>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAccount(account: UserAccount)

    @Query("DELETE FROM accounts WHERE email = :email")
    suspend fun deleteAccount(email: String)
}
