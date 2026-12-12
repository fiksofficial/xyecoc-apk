package com.xyecoc.mail.data.local

import android.app.Application
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.google.gson.Gson
import com.xyecoc.mail.data.api.ApiService
import com.xyecoc.mail.data.model.ApiResponse
import com.xyecoc.mail.data.model.MailItem
import com.xyecoc.mail.data.model.Tag
import com.xyecoc.mail.data.repository.MailRepository
import com.xyecoc.mail.util.SecurePrefs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [24])
class MailPreviewTest {
    private fun withMailDatabase(test: suspend (AppDatabase) -> Unit) {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            runBlocking { test(db) }
        } finally {
            db.close()
        }
    }

    @Test
    fun upgradingTheMailCacheKeepsExistingMailAndPendingActions() {
        val config = SupportSQLiteOpenHelper.Configuration.builder(RuntimeEnvironment.getApplication())
            .callback(object : SupportSQLiteOpenHelper.Callback(5) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE mails (id INTEGER PRIMARY KEY, tagName TEXT)")
                    db.execSQL("INSERT INTO mails VALUES (9, 'Семья')")
                    db.execSQL("CREATE TABLE pending_actions (id INTEGER PRIMARY KEY)")
                    db.execSQL("INSERT INTO pending_actions VALUES (12)")
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build()
        FrameworkSQLiteOpenHelperFactory().create(config).use { helper ->
            val db = helper.writableDatabase
            AppDatabase.MIGRATION_5_6.migrate(db)
            db.query("SELECT tagName, tagId FROM mails WHERE id = 9").use {
                assertTrue(it.moveToFirst())
                assertEquals("Семья", it.getString(0))
                assertTrue(it.isNull(1))
            }
            db.query("SELECT id FROM pending_actions").use {
                assertTrue(it.moveToFirst())
                assertEquals(12L, it.getLong(0))
            }
        }
    }

    @Test
    fun tagDetailsFollowTheDictionaryAndSurviveLegacyResponses() =
        withMailDatabase { db ->
            val mail = Gson().fromJson("""{"id":9,"tag_id":7}""", MailItem::class.java)
            val dao = db.mailDao()
            dao.insertMails(listOf(mail.copy(tagName = "Старое название", tagColor = "00ff00")))
            suspend fun preview() = dao.getMailPreviewsByFolder("inbox").first().single()
            assertEquals("Старое название", preview().tagName)
            db.tagDao().insertTags(listOf(Tag(7, "Семья", "112233"), Tag(8, "Работа", "aabbcc")))
            assertEquals("Семья", preview().tagName)
            assertEquals("112233", preview().tagColor)
            dao.setTag(9L, 8L)
            assertEquals("Работа", preview().tagName)
            assertEquals("aabbcc", preview().tagColor)
            dao.insertTaggedMails(listOf(mail.copy(folder = "tag:Работа", tagId = 8)), "Работа")
            assertEquals(9L, dao.getMailPreviewsByFolder("tag:Работа").first().single().id)
            assertEquals("inbox", preview().folder)
            dao.removeMissingTags("Работа", 0L, Long.MAX_VALUE, emptyList())
            assertTrue(dao.getMailPreviewsByFolder("tag:Работа").first().isEmpty())
            assertNull(preview().tagName)
        }

    @Test
    fun partialRefreshPreservesTagsForInboxAndCustomFoldersUntilReassignedOrDeleted() =
        withMailDatabase { db ->
            val dao = db.mailDao()
            val family = Tag(7, "Семья", "de0192")
            val work = Tag(8, "Работа", "112233")
            db.tagDao().insertTags(listOf(family, work))
            val inbox = MailItem(id = 1)
            val custom = MailItem(id = 2, folder = "Договоры")
            dao.insertMails(listOf(inbox, custom))
            dao.setTag(1, family.id)
            // The tag list can supply the association even without tag_id.
            dao.insertTaggedMails(listOf(custom.copy(folder = "tag:Работа")), work.name)
            dao.insertMails(listOf(
                inbox.copy(subject = "После обновления", read = true),
                custom.copy(tagId = 0, tagName = "", tagColor = ""),
            ))
            suspend fun preview(folder: String) = dao.getMailPreviewsByFolder(folder).first().single()
            assertEquals("После обновления", preview("inbox").subject)
            assertTrue(preview("inbox").read)
            assertEquals(family.name, preview("inbox").tagName)
            assertEquals(family.color, preview("inbox").tagColor)
            assertEquals(work.name, preview("Договоры").tagName)
            assertEquals(work.color, preview("Договоры").tagColor)
            assertEquals(2L, preview("tag:Работа").id)

            dao.insertMails(listOf(inbox.copy(tagId = work.id)))
            assertEquals(work.name, preview("inbox").tagName)
            assertEquals(work.color, preview("inbox").tagColor)
            assertTrue(dao.getMailPreviewsByFolder("tag:Семья").first().isEmpty())
            db.tagDao().deleteTag(work.id)
            dao.insertMails(listOf(inbox, custom))
            assertNull(preview("inbox").tagName)
            assertNull(preview("Договоры").tagColor)
            assertTrue(dao.getMailPreviewsByFolder("tag:Работа").first().isEmpty())
        }

    @Test
    fun assigningATagUpdatesTheReaderAndListBeforeServerSync() = withMailDatabase { db ->
        val dao = db.mailDao()
        val oldMail = MailItem(id = 4, tagId = 1)
        db.tagDao().insertTags(listOf(Tag(1, "Личное", "112233"), Tag(2, "Чеки", "1188cc")))
        dao.insertMails(listOf(oldMail))
        val repo = MailRepository(db = db, dispatcher = null, prefs = null)
        assertTrue(repo.performMailAction(4, "move-to-tag", 2L).isSuccess())
        assertEquals("Чеки", dao.observeMailTag(4).first()?.name)
        assertEquals("Чеки", dao.getMailPreviewsByFolder("inbox").first().single().tagName)
        assertEquals("1188cc", dao.getMailById(4)?.tagColor)
        // An earlier folder refresh may complete after the local assignment.
        dao.insertMails(listOf(oldMail.copy(read = true)))
        dao.removeMissingTags("Чеки", 0L, Long.MAX_VALUE, emptyList())
        assertEquals("Чеки", dao.getMailPreviewsByFolder("inbox").first().single().tagName)
        assertTrue(dao.getMailById(4)!!.read)
        val action = db.pendingActionDao().getPendingActionsFifo(0L).single()
        db.pendingActionDao().deleteActionById(action.id)
        dao.insertMails(listOf(oldMail))
        assertEquals("Личное", dao.observeMailTag(4).first()?.name)
    }

    @Test
    fun pushWithoutTagMetadataFillsJustTheTagWithoutReplacingTheList() = withMailDatabase { db ->
        val dao = db.mailDao()
        dao.insertMails(listOf(MailItem(id = 1, subject = "Старое")))
        db.tagDao().insertTags(listOf(Tag(4, "Заказы", "ff0022")))
        val api = mockk<ApiService>()
        val prefs = mockk<SecurePrefs>(relaxed = true)
        every { prefs.getToken() } returns "test-token"
        coEvery { api.request<Any>(any(), any(), any()) } returns ApiResponse(
            status = 1, mails = listOf(MailItem(id = 5, tagId = 4)),
        )
        val repo = MailRepository(api = api, prefs = prefs, db = db, dispatcher = null)
        repo.applySocketUpdate(ApiResponse(status = 1, mails = listOf(MailItem(id = 5, subject = "Новое"))))
        val items = dao.getMailPreviewsByFolder("inbox").first()
        assertEquals(listOf("Новое", "Старое"), items.map { it.subject })
        assertEquals("Заказы", items.first().tagName)
        assertEquals("ff0022", items.first().tagColor)
    }

    @Test
    fun readAllInTagIncludesMessagesStoredInRealFoldersAndQueuesTheirPreviousState() =
        withMailDatabase { db ->
            val dao = db.mailDao()
            db.tagDao().insertTags(listOf(Tag(8, "Работа", "112233")))
            dao.insertMails(listOf(
                MailItem(id = 1, tagId = 8),
                MailItem(id = 2, tagId = 8, folder = "Договоры"),
                MailItem(id = 3),
            ))
            val repo = MailRepository(db = db, dispatcher = null, prefs = null)
            assertTrue(repo.markAllRead("tag:Работа").isSuccess())
            assertTrue(dao.getUnreadMailIdsByFolder("tag:Работа").isEmpty())
            assertEquals(listOf(3L), dao.getUnreadMailIdsByFolder("inbox"))
            val pending = db.pendingActionDao().getPendingActionsFifo(0).single()
            assertEquals("MARK_ALL_READ", pending.actionType)
            assertEquals(setOf(1L, 2L), Gson().fromJson(pending.previousStateJson, LongArray::class.java).toSet())
        }

    @Test
    fun attachmentInfoSurvivesAListRefreshWithoutMetadata() =
        withMailDatabase { db ->
            val mail = Gson().fromJson(
                """{"id":9,"from":"sender","short_message":"Hello","is_read":true}""",
                MailItem::class.java,
            )
            val dao = db.mailDao()
            dao.insertMails(listOf(mail))
            dao.setHasAttachments(9L, true)
            dao.insertMails(listOf(mail.copy(subject = "Updated")))
            val preview = dao.getMailPreviewsByFolder("inbox").first().single()
            assertEquals("Updated", preview.subject)
            assertEquals("sender", preview.sender)
            assertEquals("Hello", preview.snippet)
            assertTrue(preview.read)
            assertTrue(preview.hasAttachments)
            dao.setHasAttachments(9L, false)
            assertFalse(dao.getMailById(9L)!!.hasAttachments)
        }
}
