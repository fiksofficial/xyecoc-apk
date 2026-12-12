package com.xyecoc.mail.data.local

import androidx.room.*
import com.xyecoc.mail.data.model.*
import kotlinx.coroutines.flow.Flow

// Only these columns need to survive partial folder and socket responses.
data class CachedMailMetadata(
    val id: Long,
    val folder: String,
    val tagId: Long?,
    val tagName: String?,
    val tagColor: String?,
    val hasAttachments: Boolean,
    val assigningTag: Boolean,
)

data class MailTag(val name: String, val color: String?)

private const val TAG_PENDING = """
    EXISTS (SELECT 1 FROM pending_actions p WHERE p.mail_id = mails.id
        AND p.action_type = 'ASSIGN_TAG' AND p.status IN ('PENDING', 'IN_PROGRESS', 'FAILED_RETRYABLE'))
"""

private const val MAIL_FOLDER_FILTER = """
    FROM mails m LEFT JOIN tags t ON t.id = m.tagId
    WHERE CASE WHEN substr(:folder, 1, 4) = 'tag:'
        THEN 'tag:' || COALESCE(NULLIF(t.name, ''), m.tagName)
        ELSE m.folder END = :folder
"""

@Dao
interface MailDao {
    @Query("SELECT * FROM mails WHERE folder = :folder ORDER BY id DESC")
    fun getMailsByFolder(folder: String): Flow<List<MailItem>>

    @Query("SELECT * FROM mails WHERE folder = :folder ORDER BY id DESC LIMIT :limit OFFSET :offset")
    fun getMailsByFolderPaged(folder: String, limit: Int, offset: Int): Flow<List<MailItem>>

    @Query("""
        SELECT m.id, m.subject, m.snippet, m.sender, m.fromName, m.fromEmail, m.`to`, m.createdAt,
               m.read, m.important, COALESCE(NULLIF(t.name, ''), m.tagName) AS tagName,
               COALESCE(NULLIF(t.color, ''), m.tagColor) AS tagColor, m.folder, m.hasAttachments
        $MAIL_FOLDER_FILTER
        ORDER BY m.id DESC
    """)
    fun getMailPreviewsByFolder(folder: String): Flow<List<MailPreview>>

    @Query("""
        SELECT COALESCE(NULLIF(t.name, ''), m.tagName) AS name,
               COALESCE(NULLIF(t.color, ''), m.tagColor) AS color
        FROM mails m LEFT JOIN tags t ON t.id = m.tagId
        WHERE m.id = :mailId AND COALESCE(NULLIF(t.name, ''), m.tagName, '') != ''
    """)
    fun observeMailTag(mailId: Long): Flow<MailTag?>

    @Query("SELECT * FROM mails WHERE id = :mailId")
    suspend fun getMailById(mailId: Long): MailItem?

    @Query("SELECT * FROM mails WHERE id IN (:mailIds)")
    suspend fun getMailsByIds(mailIds: List<Long>): List<MailItem>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun replaceMails(mails: List<MailItem>)

    @Query("""
        SELECT mails.id, mails.folder, mails.tagId, mails.hasAttachments,
               COALESCE(NULLIF(t.name, ''), mails.tagName) AS tagName,
               COALESCE(NULLIF(t.color, ''), mails.tagColor) AS tagColor,
               $TAG_PENDING AS assigningTag
        FROM mails LEFT JOIN tags t ON t.id = mails.tagId WHERE mails.id IN (:ids)
    """)
    suspend fun cachedMetadata(ids: List<Long>): List<CachedMailMetadata>

    @Query("SELECT id FROM tags WHERE name = :name LIMIT 1")
    suspend fun tagIdByName(name: String): Long?

    @Query("UPDATE mails SET hasAttachments = :present WHERE id = :id AND hasAttachments != :present")
    suspend fun setHasAttachments(id: Long, present: Boolean)

    @Transaction
    suspend fun insertMails(mails: List<MailItem>) {
        mergeMailPage(mails, tagView = null)
    }

    // A tag is a view of messages across folders. Preserve the actual folder
    // when synchronizing that view, including for messages already in the inbox.
    @Transaction
    suspend fun insertTaggedMails(mails: List<MailItem>, name: String, tagId: Long? = null) {
        mergeMailPage(mails, tagView = name, viewId = tagId ?: tagIdByName(name))
    }

    @Query("""
        UPDATE mails SET tagId = NULL, tagName = NULL, tagColor = NULL
        WHERE id BETWEEN :minId AND :maxId AND id NOT IN (:fetchedIds)
          AND NOT $TAG_PENDING
          AND (tagId IN (SELECT id FROM tags WHERE name = :name)
               OR (tagId IS NULL AND tagName = :name))
    """)
    suspend fun removeMissingTags(name: String, minId: Long, maxId: Long, fetchedIds: List<Long>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMail(mail: MailItem)

    @Query("UPDATE mails SET read = :isRead WHERE id = :mailId")
    suspend fun updateReadStatus(mailId: Long, isRead: Boolean)

    @Query("UPDATE mails SET read = :isRead WHERE id IN (:mailIds)")
    suspend fun updateReadStatusForIds(mailIds: List<Long>, isRead: Boolean)

    @Query("UPDATE mails SET important = :isImportant WHERE id = :mailId")
    suspend fun updateImportantStatus(mailId: Long, isImportant: Boolean)

    @Query("UPDATE mails SET folder = :newFolder WHERE id = :mailId")
    suspend fun moveToFolder(mailId: Long, newFolder: String)

    @Query("""
        UPDATE mails SET tagId = :tagId,
            tagName = (SELECT name FROM tags WHERE id = :tagId),
            tagColor = (SELECT color FROM tags WHERE id = :tagId)
        WHERE id = :mailId
    """)
    suspend fun setTag(mailId: Long, tagId: Long)

    @Query("""
        UPDATE mails SET tagId = :tagId, tagName = :name, tagColor = :color
        WHERE id = :mailId AND tagId IS NULL AND COALESCE(tagName, '') = ''
          AND NOT $TAG_PENDING
    """)
    suspend fun fillMissingTag(mailId: Long, tagId: Long?, name: String?, color: String?)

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

    @Query("SELECT m.id $MAIL_FOLDER_FILTER AND m.read = 0")
    suspend fun getUnreadMailIdsByFolder(folder: String): List<Long>

    /** Delete cached mails older than [cutoffTimestamp] (epoch-ms formatted as string in createdAt). */
    @Query("DELETE FROM mails WHERE createdAt < :cutoffTimestamp AND folder NOT IN ('drafts', 'outbox')")
    suspend fun pruneOlderThan(cutoffTimestamp: String): Int
}

// A missing tag on a folder page is not proof of removal. Only an explicit
// replacement, synchronizing the tag itself, or deleting it should clear it.
private suspend fun MailDao.mergeMailPage(mails: List<MailItem>, tagView: String?, viewId: Long? = null) {
    mails.chunked(900).forEach { page ->
        val known = cachedMetadata(page.map { it.id }).associateBy { it.id }
        replaceMails(page.map { mail ->
            val old = known[mail.id]
            val pending = old?.takeIf { it.assigningTag }
            val id = mail.tagId?.takeIf { it > 0 } ?: viewId
            val name = mail.tagName?.takeIf { it.isNotBlank() } ?: tagView
            val sameTag = when {
                id != null && old?.tagId != null -> id == old.tagId
                name != null -> name == old?.tagName
                else -> id == null
            }
            val previous = old?.takeIf { sameTag }
            val physicalFolder = old?.folder?.takeIf { tagView != null && !it.startsWith("tag:") }
            mail.copy(
                folder = physicalFolder ?: mail.folder,
                tagId = pending?.tagId ?: id ?: previous?.tagId,
                tagName = if (pending != null) pending.tagName else name ?: previous?.tagName,
                tagColor = if (pending != null) pending.tagColor
                    else mail.tagColor?.takeIf { it.isNotBlank() } ?: previous?.tagColor,
                hasAttachments = mail.hasAttachments || old?.hasAttachments == true,
            )
        })
    }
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

    @Query("""
        UPDATE mails SET tagId = NULL, tagName = NULL, tagColor = NULL
        WHERE tagId = :tagId OR (tagId IS NULL AND tagName = (SELECT name FROM tags WHERE id = :tagId))
    """)
    suspend fun clearTagFromMail(tagId: Long)

    @Query("DELETE FROM tags WHERE id = :tagId")
    suspend fun deleteTagRow(tagId: Long)

    @Transaction
    suspend fun deleteTag(tagId: Long) {
        clearTagFromMail(tagId)
        deleteTagRow(tagId)
    }

    @Query("SELECT id FROM tags")
    suspend fun tagIds(): List<Long>

    @Query("DELETE FROM tags")
    suspend fun clearAll()

    /** Atomically replace all tags in a single transaction. */
    @Transaction
    suspend fun replaceAll(tags: List<Tag>) {
        val retained = tags.mapTo(hashSetOf()) { it.id }
        tagIds().filterNot { it in retained }.forEach { deleteTag(it) }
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
