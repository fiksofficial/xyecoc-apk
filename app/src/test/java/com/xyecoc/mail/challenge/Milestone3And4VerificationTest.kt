package com.xyecoc.mail.challenge

import android.content.Context
import com.google.gson.Gson
import com.xyecoc.mail.data.api.ApiService
import com.xyecoc.mail.data.api.OfflineActionDispatcher
import com.xyecoc.mail.data.api.SocketManager
import com.xyecoc.mail.data.model.RequestPayload
import com.xyecoc.mail.data.local.AppDatabase
import com.xyecoc.mail.data.local.FolderDao
import com.xyecoc.mail.data.local.MailDao
import com.xyecoc.mail.data.local.PendingActionDao
import com.xyecoc.mail.data.local.entity.ActionType
import com.xyecoc.mail.data.local.entity.PendingAction
import com.xyecoc.mail.data.model.ApiResponse
import com.xyecoc.mail.data.model.FeedbackItem
import com.xyecoc.mail.data.model.FilterItem
import com.xyecoc.mail.data.model.Folder
import com.xyecoc.mail.data.model.MailActionPayload
import com.xyecoc.mail.data.model.MailDetails
import com.xyecoc.mail.data.model.MailItem
import com.xyecoc.mail.data.repository.MailRepository
import com.xyecoc.mail.data.repository.SettingsRepository
import com.xyecoc.mail.receiver.MailAlarmReceiver
import com.xyecoc.mail.ui.viewmodel.InboxViewModel
import com.xyecoc.mail.ui.viewmodel.SettingsViewModel
import com.xyecoc.mail.util.CloudflareUtils
import com.xyecoc.mail.util.INetworkMonitor
import com.xyecoc.mail.util.NetworkTransition
import com.xyecoc.mail.util.NetworkType
import com.xyecoc.mail.util.NotificationHelper
import com.xyecoc.mail.util.SecurePrefs
import com.xyecoc.mail.worker.MailSyncWorker
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Milestone 3 & 4 verification: fast mail notifications, sync dedup and audit fixes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Milestone3And4VerificationTest {

    @Before
    fun setUp() {
        NotificationHelper.clearNotifiedHistory()
    }

    @After
    fun tearDown() {
        NotificationHelper.clearNotifiedHistory()
        runCatching { Dispatchers.resetMain() }
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    /** Encodes [plain] with Cloudflare's 1-byte XOR scheme (key prefix + xored UTF-8 bytes). */
    private fun cfEncode(plain: String, key: Int = 0x42): String {
        val sb = StringBuilder("%02x".format(key))
        for (b in plain.toByteArray(Charsets.UTF_8)) {
            sb.append("%02x".format((b.toInt() and 0xFF) xor key))
        }
        return sb.toString()
    }

    private fun mail(id: Long, read: Boolean = false, important: Boolean = false, folder: String = "inbox") =
        MailItem(id = id, subject = "S$id", fromName = "Sender $id", read = read, important = important, folder = folder)

    private fun sourceFile(relative: String): File {
        val candidates = listOf(File(relative), File("app/$relative"))
        return candidates.firstOrNull { it.exists() }
            ?: error("Source file not found: $relative (cwd=${File(".").absolutePath})")
    }

    private fun mainSourceRoot(): File = sourceFile("src/main/java/com/xyecoc/mail")

    // ---------------------------------------------------------------------
    // (2) NotificationHelper: dedup by mail id
    // ---------------------------------------------------------------------

    @Test
    fun markNotified_firstTimeTrue_secondTimeFalse() {
        assertTrue(NotificationHelper.markNotified(1001L))
        assertTrue(NotificationHelper.wasAlreadyNotified(1001L))
        assertFalse(NotificationHelper.markNotified(1001L))
    }

    @Test
    fun markNotified_rejectsNonPositiveIds() {
        assertFalse(NotificationHelper.markNotified(0L))
        assertFalse(NotificationHelper.markNotified(-5L))
        assertFalse(NotificationHelper.wasAlreadyNotified(0L))
    }

    @Test
    fun notifiedHistory_isBoundedAndEvictsOldest() {
        for (id in 1L..500L) assertTrue(NotificationHelper.markNotified(id))
        // 501st insert evicts id=1
        assertTrue(NotificationHelper.markNotified(501L))
        assertFalse(NotificationHelper.wasAlreadyNotified(1L))
        assertTrue(NotificationHelper.wasAlreadyNotified(2L))
        assertTrue(NotificationHelper.wasAlreadyNotified(501L))
    }

    @Test
    fun clearNotifiedHistory_allowsRenotifyAfterLogout() {
        NotificationHelper.markNotified(77L)
        NotificationHelper.clearNotifiedHistory()
        assertFalse(NotificationHelper.wasAlreadyNotified(77L))
        assertTrue(NotificationHelper.markNotified(77L))
    }

    @Test
    fun filterNewUnreadMails_skipsAlreadyNotifiedAndDuplicates() {
        NotificationHelper.markNotified(12L)
        val result = NotificationHelper.filterNewUnreadMails(
            mails = listOf(mail(11), mail(12), mail(13), mail(13), mail(14, read = true)),
            knownIds = setOf(1L, 2L),
            maxKnownId = 10L
        )
        assertEquals(listOf(11L, 13L), result.map { it.id })
    }

    @Test
    fun showNewMailNotification_isDeduplicatedPerMailId() {
        val ctx = mockk<Context>(relaxed = true)
        every { ctx.getSystemService(any<String>()) } returns null
        val m = mail(555L)

        NotificationHelper.showNewMailNotification(ctx, m)
        NotificationHelper.showNewMailNotification(ctx, m)
        NotificationHelper.showNewMailNotification(ctx, m.copy(subject = "changed"))

        // Only the first call passes the dedup gate and reaches the NotificationManager lookup.
        verify(exactly = 1) { ctx.getSystemService(Context.NOTIFICATION_SERVICE) }
        assertTrue(NotificationHelper.wasAlreadyNotified(555L))
    }

    @Test
    fun showNewMailNotification_ignoresReadMail() {
        val ctx = mockk<Context>(relaxed = true)
        NotificationHelper.showNewMailNotification(ctx, mail(600L, read = true))
        verify(exactly = 0) { ctx.getSystemService(any<String>()) }
        assertFalse(NotificationHelper.wasAlreadyNotified(600L))
    }

    // ---------------------------------------------------------------------
    // (2) NotificationHelper: sanitization
    // ---------------------------------------------------------------------

    @Test
    fun buildNotificationContent_decodesCloudflareProtectedSender() {
        val email = "alice@example.com"
        val hex = cfEncode(email)
        val protectedName =
            """<a href="/cdn-cgi/l/email-protection" class="__cf_email__" data-cfemail="$hex">[email&#160;protected]</a>"""
        val content = NotificationHelper.buildNotificationContent(
            MailItem(id = 42L, fromName = protectedName, subject = "Привет", snippet = "Текст")
        )
        assertEquals(email, content.title)
        assertEquals("Привет", content.text)
        assertEquals("Текст", content.subText)
        assertEquals("Текст", content.bigText)
        assertEquals(NotificationHelper.getNotificationId(42L), content.notificationId)
        assertFalse(content.title.contains("<"))
        assertFalse(content.title.contains("protected"))
    }

    @Test
    fun buildNotificationContent_stripsPlaceholdersFromSubjectAndSnippet() {
        val content = NotificationHelper.buildNotificationContent(
            MailItem(id = 43L, fromName = "Bob", subject = "Write to [email protected] now", snippet = "[email protected]")
        )
        assertFalse(content.text.contains("[email"))
        assertTrue(content.text.contains("Write to"))
        assertTrue(content.text.contains("now"))
        // Snippet becomes blank after cleaning -> fallback texts are used.
        assertEquals("Новое сообщение", content.subText)
        assertEquals(content.text, content.bigText)
    }

    @Test
    fun buildNotificationContent_handlesGsonNullFieldsWithoutCrash() {
        val parsed = Gson().fromJson("""{"id":44,"subject":null,"from_name":null,"folder":null,"created_at":null}""", MailItem::class.java)
        val content = NotificationHelper.buildNotificationContent(parsed)
        assertEquals(NotificationHelper.getNotificationId(44L), content.notificationId)
        assertTrue(content.title.isNotBlank())
        assertTrue(content.text.isNotBlank())
    }

    @Test
    fun filterNewUnreadMails_returnsSanitizedMails() {
        val hex = cfEncode("bob@example.org")
        val result = NotificationHelper.filterNewUnreadMails(
            mails = listOf(MailItem(id = 5L, fromEmail = hex, subject = "[email protected]")),
            knownIds = emptySet(),
            maxKnownId = 0L
        )
        assertEquals(1, result.size)
        assertEquals("bob@example.org", result[0].fromEmail)
        assertFalse(result[0].subject.contains("[email"))
    }

    // ---------------------------------------------------------------------
    // (8) New-mail detection logic
    // ---------------------------------------------------------------------

    @Test
    fun newMailDetection_withCache_usesStrictlyGreaterThanMaxKnownId() {
        val known = setOf(90L, 100L)
        assertFalse(NotificationHelper.isNewUnreadMail(mail(100), known, 100L))
        assertFalse(NotificationHelper.isNewUnreadMail(mail(95), known, 100L)) // older, not cached (e.g. moved back)
        assertTrue(NotificationHelper.isNewUnreadMail(mail(101), known, 100L))
    }

    @Test
    fun newMailDetection_emptyCache_fallsBackToKnownIds() {
        assertTrue(NotificationHelper.isNewUnreadMail(mail(5), emptySet(), 0L))
        assertFalse(NotificationHelper.isNewUnreadMail(mail(5), setOf(5L), 0L))
    }

    @Test
    fun newMailDetection_rejectsReadAndInvalidIds() {
        assertFalse(NotificationHelper.isNewUnreadMail(mail(200, read = true), emptySet(), 100L))
        assertFalse(NotificationHelper.isNewUnreadMail(MailItem(id = 0L), emptySet(), 0L))
    }

    @Test
    fun newMailDetection_respectsNotifiedHistoryFlag() {
        NotificationHelper.markNotified(300L)
        assertFalse(NotificationHelper.isNewUnreadMail(mail(300), emptySet(), 100L))
        assertTrue(NotificationHelper.isNewUnreadMail(mail(300), emptySet(), 100L, checkNotifiedHistory = false))
    }

    // ---------------------------------------------------------------------
    // (1)/(5) Background pollers: notifications enabled + pushPoll + dedup
    // ---------------------------------------------------------------------

    private fun prefs(token: String? = "tok", enabled: Boolean = true): SecurePrefs = mockk<SecurePrefs>(relaxed = true).also {
        every { it.getToken() } returns token
        every { it.getNotificationsEnabled() } returns enabled
    }

    private fun dbWithInbox(knownIds: List<Long>, maxId: Long?): AppDatabase {
        val mailDao = mockk<MailDao>(relaxed = true)
        coEvery { mailDao.getMailIdsByFolder("inbox") } returns knownIds
        coEvery { mailDao.getMaxMailId("inbox") } returns maxId
        return mockk<AppDatabase>(relaxed = true).also { every { it.mailDao() } returns mailDao }
    }

    private fun repoReturning(mails: List<MailItem>): MailRepository = mockk<MailRepository>(relaxed = true).also {
        coEvery { it.fetchMails(folder = "inbox", page = 1, searchText = any(), lastMailId = any()) } returns
            ApiResponse(status = 1, mails = mails)
        coEvery { it.fetchMails(any(), any(), any(), any()) } returns ApiResponse(status = 1, mails = mails)
    }

    @Test
    fun alarmCheck_notifiesOnlyMailsNewerThanCache() = runBlocking {
        val ctx = mockk<Context>(relaxed = true)
        val notified = mutableListOf<Long>()
        val result = MailAlarmReceiver.performAlarmCheck(
            context = ctx,
            prefs = prefs(),
            db = dbWithInbox(listOf(98L, 99L, 100L), 100L),
            mailRepoProvider = { repoReturning(listOf(mail(99), mail(101), mail(102, read = true), mail(103))) },
            pushPollEnabled = true,
            notifyAction = { _, m -> notified += m.id }
        )
        assertEquals(listOf(101L, 103L), notified)
        assertEquals(listOf(101L, 103L), result.map { it.id })
    }

    @Test
    fun alarmCheck_skipsWhenNotificationsDisabled() = runBlocking {
        var repoCreated = false
        val notified = mutableListOf<Long>()
        MailAlarmReceiver.performAlarmCheck(
            context = mockk(relaxed = true),
            prefs = prefs(enabled = false),
            db = dbWithInbox(emptyList(), null),
            mailRepoProvider = { repoCreated = true; repoReturning(listOf(mail(1))) },
            pushPollEnabled = true,
            notifyAction = { _, m -> notified += m.id }
        )
        assertFalse(repoCreated)
        assertTrue(notified.isEmpty())
    }

    @Test
    fun alarmCheck_skipsWhenRemotePushPollDisabled() = runBlocking {
        var repoCreated = false
        MailAlarmReceiver.performAlarmCheck(
            context = mockk(relaxed = true),
            prefs = prefs(),
            db = dbWithInbox(emptyList(), null),
            mailRepoProvider = { repoCreated = true; repoReturning(listOf(mail(1))) },
            pushPollEnabled = false,
            notifyAction = { _, _ -> error("must not notify") }
        )
        assertFalse(repoCreated)
    }

    @Test
    fun syncWorker_respectsNotificationsToggleAndCache() = runBlocking {
        val notified = mutableListOf<Long>()
        MailSyncWorker.performSync(
            context = mockk(relaxed = true),
            prefs = prefs(enabled = false),
            db = dbWithInbox(emptyList(), null),
            mailRepoProvider = { repoReturning(listOf(mail(1))) },
            pushPollEnabled = true,
            notifyAction = { _, m -> notified += m.id }
        )
        assertTrue(notified.isEmpty())

        MailSyncWorker.performSync(
            context = mockk(relaxed = true),
            prefs = prefs(),
            db = dbWithInbox(listOf(10L), 10L),
            mailRepoProvider = { repoReturning(listOf(mail(9), mail(10), mail(11))) },
            pushPollEnabled = true,
            notifyAction = { _, m -> notified += m.id }
        )
        assertEquals(listOf(11L), notified)
    }

    // ---------------------------------------------------------------------
    // (3) toggleImportant true/false
    // ---------------------------------------------------------------------

    private class RepoFixture {
        val mailDao = mockk<MailDao>(relaxed = true)
        val folderDao = mockk<FolderDao>(relaxed = true)
        val pendingDao = mockk<PendingActionDao>(relaxed = true)
        val db = mockk<AppDatabase>(relaxed = true).also {
            every { it.mailDao() } returns mailDao
            every { it.folderDao() } returns folderDao
            every { it.pendingActionDao() } returns pendingDao
        }
        val inserted = slot<PendingAction>()
        val repo: MailRepository

        init {
            coEvery { pendingDao.insertAction(capture(inserted)) } returns 1L
            repo = MailRepository(
                api = mockk<ApiService>(relaxed = true),
                socketManager = mockk<SocketManager>(relaxed = true),
                prefs = mockk<SecurePrefs>(relaxed = true),
                db = db,
                dispatcher = mockk<OfflineActionDispatcher>(relaxed = true),
                outboxManager = null
            )
        }

        fun queuedPayload(): MailActionPayload =
            Gson().fromJson(inserted.captured.payloadJson, MailActionPayload::class.java)
    }

    @Test
    fun performMailAction_importantTrue_isPersistedAndQueuedAsTrue() = runBlocking {
        val f = RepoFixture()
        coEvery { f.mailDao.getMailById(7L) } returns mail(7L, important = false)
        f.repo.performMailAction(7L, "important", true, folder = "inbox")
        coVerify { f.mailDao.updateImportantStatus(7L, true) }
        assertEquals(ActionType.MAIL_ACTION.name, f.inserted.captured.actionType)
        assertEquals(true, f.queuedPayload().value)
    }

    @Test
    fun performMailAction_importantFalse_isPersistedAndQueuedAsFalse() = runBlocking {
        val f = RepoFixture()
        coEvery { f.mailDao.getMailById(8L) } returns mail(8L, important = true)
        f.repo.performMailAction(8L, "important", false, folder = "inbox")
        coVerify { f.mailDao.updateImportantStatus(8L, false) }
        assertEquals(false, f.queuedPayload().value)
    }

    @Test
    fun performMailAction_importantWithoutValue_togglesCurrentState() = runBlocking {
        val f = RepoFixture()
        coEvery { f.mailDao.getMailById(9L) } returns mail(9L, important = true)
        f.repo.performMailAction(9L, "important")
        coVerify { f.mailDao.updateImportantStatus(9L, false) }
        assertEquals(false, f.queuedPayload().value)
    }

    @Test
    fun performMailAction_moveToFolderById_movesLocallyByFolderName() = runBlocking {
        val f = RepoFixture()
        coEvery { f.folderDao.getFolderById(5L) } returns Folder(id = 5L, name = "Работа")
        f.repo.performMailAction(10L, "move-to-folder", 5L, folder = "inbox")
        coVerify { f.mailDao.moveToFolder(10L, "Работа") }
        // Server payload keeps the folder id (Gson round-trip gives Double, normalized later).
        assertEquals(5L, OfflineActionDispatcher.normalizeActionValue(f.queuedPayload().value))
    }

    private fun inboxRepoMock(): MailRepository = mockk<MailRepository>(relaxed = true).also {
        every { it.getLocalMails(any()) } returns flowOf(emptyList())
        every { it.getLocalFolders() } returns flowOf(emptyList())
        every { it.getLocalTags() } returns flowOf(emptyList())
        every { it.mailUpdates } returns MutableSharedFlow()
        coEvery { it.fetchMails(any(), any(), any(), any()) } returns ApiResponse(status = 1)
        coEvery { it.performMailAction(any(), any(), any(), any()) } returns ApiResponse(status = 1)
    }

    @Test
    fun inboxViewModel_toggleImportant_passesNegatedFlag() {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        val repo = inboxRepoMock()
        val vm = InboxViewModel(repo)

        vm.toggleImportant(mail(21L, important = false))
        vm.toggleImportant(mail(22L, important = true))
        dispatcher.scheduler.runCurrent()

        coVerify(exactly = 1) { repo.performMailAction(21L, "important", true, "inbox") }
        coVerify(exactly = 1) { repo.performMailAction(22L, "important", false, "inbox") }
    }

    // ---------------------------------------------------------------------
    // (3) Double -> Long folder id conversion in OfflineActionDispatcher
    // ---------------------------------------------------------------------

    @Test
    fun normalizeActionValue_convertsIntegralDoublesToLong() {
        assertEquals(5L, OfflineActionDispatcher.normalizeActionValue(5.0))
        assertEquals(123456789012L, OfflineActionDispatcher.normalizeActionValue(123456789012.0))
        assertEquals(3L, OfflineActionDispatcher.normalizeActionValue(3.0f))
        assertEquals(2.5, OfflineActionDispatcher.normalizeActionValue(2.5))
        assertEquals(true, OfflineActionDispatcher.normalizeActionValue(true))
        assertEquals("inbox", OfflineActionDispatcher.normalizeActionValue("inbox"))
        assertNull(OfflineActionDispatcher.normalizeActionValue(null))
        assertTrue((OfflineActionDispatcher.normalizeActionValue(Double.NaN) as Double).isNaN())
    }

    @Test
    fun gsonRoundTrip_folderIdBecomesDouble_andIsNormalizedToLong() {
        val json = Gson().toJson(MailActionPayload(mailId = 1L, action = "move-to-folder", value = 7L))
        val parsed = Gson().fromJson(json, MailActionPayload::class.java)
        assertTrue("Gson decodes untyped numbers as Double", parsed.value is Double)
        val normalized = OfflineActionDispatcher.normalizeActionValue(parsed.value)
        assertTrue(normalized is Long)
        assertEquals(7L, normalized)
    }

    @Test
    fun dispatcher_sendsLongFolderIdToServer() = runTest {
        val pendingDao = mockk<PendingActionDao>(relaxed = true)
        val db = mockk<AppDatabase>(relaxed = true).also { every { it.pendingActionDao() } returns pendingDao }
        val api = mockk<ApiService>()
        val prefs = mockk<SecurePrefs>().also { every { it.getToken() } returns "tok" }
        val monitor = object : INetworkMonitor {
            override val isConnected: StateFlow<Boolean> = MutableStateFlow(true)
            override val networkType: StateFlow<NetworkType> = MutableStateFlow(NetworkType.WIFI)
            override val networkTransitions: SharedFlow<NetworkTransition> = MutableSharedFlow()
        }
        val action = PendingAction(
            id = 1L,
            actionType = ActionType.MAIL_ACTION.name,
            payloadJson = """{"mailId":10,"action":"move-to-folder","value":5.0,"folder":"inbox"}"""
        )
        coEvery { pendingDao.getPendingActionsFifo(any()) } returns listOf(action)
        val captured = slot<RequestPayload>()
        coEvery { api.request<Any>(capture(captured), any(), any()) } returns ApiResponse(status = 1)

        val dispatcher = OfflineActionDispatcher(
            context = mockk(relaxed = true),
            db = db,
            api = api,
            prefs = prefs,
            networkMonitor = monitor,
            scope = backgroundScope,
            outboxAttachmentManager = mockk(relaxed = true)
        )
        assertEquals(1, dispatcher.dispatchPendingActions())
        val data = captured.captured.data as Map<*, *>
        assertEquals(5L, data["value"])
        assertTrue(data["value"] is Long)
    }

    // ---------------------------------------------------------------------
    // (4) cleanMailDetails with null attachments + model defaults
    // ---------------------------------------------------------------------

    @Test
    fun cleanMailDetails_survivesGsonNullAttachments() {
        val details = Gson().fromJson("""{"id":5,"subject":"Hi","attachments":null}""", MailDetails::class.java)
        val cleaned = CloudflareUtils.cleanMailDetails(details)
        assertNotNull(cleaned.attachments)
        assertTrue(cleaned.attachments.isEmpty())
        assertTrue(cleaned.getValidAttachments().isEmpty())
        assertTrue(details.getValidAttachments().isEmpty())
        assertEquals("Hi", cleaned.subject)
    }

    @Test
    fun cleanMailDetails_filtersNullAttachmentEntriesAndNullFields() {
        val details = Gson().fromJson(
            """{"id":6,"attachments":[null,{"id":1,"file_name":"a.txt","extension":null,"created_at":null}]}""",
            MailDetails::class.java
        )
        val cleaned = CloudflareUtils.cleanMailDetails(details)
        assertEquals(1, cleaned.attachments.size)
        val att = cleaned.getValidAttachments().single()
        assertEquals("a.txt", att.fileName)
        assertEquals("", att.extension)
        assertEquals("", att.createdAt)
    }

    @Test
    fun cleanMailDetails_decodesProtectedSender() {
        val hex = cfEncode("carol@example.net")
        val cleaned = CloudflareUtils.cleanMailDetails(MailDetails(id = 1, fromEmail = hex, attachments = emptyList()))
        assertEquals("carol@example.net", cleaned.fromEmail)
    }

    @Test
    fun filterAndFeedbackItems_haveDefaultsAndParseWithoutId() {
        val filter = FilterItem()
        assertEquals(0L, filter.id)
        assertEquals("move", filter.action)
        val feedback = FeedbackItem()
        assertEquals(0L, feedback.id)
        assertEquals("question", feedback.type)

        val parsedFilter = Gson().fromJson("""{"from":"x@y.z"}""", FilterItem::class.java)
        assertEquals("x@y.z", parsedFilter.from)
        assertEquals("move", parsedFilter.action)
        val parsedFeedback = Gson().fromJson("""{"subject":"Q"}""", FeedbackItem::class.java)
        assertEquals("Q", parsedFeedback.subject)
        assertEquals("question", parsedFeedback.type)
    }

    // ---------------------------------------------------------------------
    // (8) decodeEmail rejection cases
    // ---------------------------------------------------------------------

    @Test
    fun decodeEmail_acceptsValidAddressesIncludingCyrillic() {
        assertEquals("user@example.com", CloudflareUtils.decodeEmail(cfEncode("user@example.com")))
        assertEquals("user@example.com", CloudflareUtils.decodeEmail("#" + cfEncode("user@example.com")))
        assertEquals("почта@пример.рф", CloudflareUtils.decodeEmail(cfEncode("почта@пример.рф", key = 0x1f)))
    }

    @Test
    fun decodeEmail_rejectsControlCharacters() {
        assertNull(CloudflareUtils.decodeEmail(cfEncode("us\u0001er@example.com")))
        assertNull(CloudflareUtils.decodeEmail(cfEncode("user@exa\u007fmple.com")))
        assertNull(CloudflareUtils.decodeEmail(cfEncode("us er@example.com")))
        assertNull(CloudflareUtils.decodeEmail(cfEncode("user@ex\tample.com")))
    }

    @Test
    fun decodeEmail_rejectsMultipleOrMissingAt() {
        assertNull(CloudflareUtils.decodeEmail(cfEncode("a@b@example.com")))
        assertNull(CloudflareUtils.decodeEmail(cfEncode("userexample.com")))
        assertNull(CloudflareUtils.decodeEmail(cfEncode("@example.com")))
    }

    @Test
    fun decodeEmail_rejectsBadDomainShape() {
        assertNull(CloudflareUtils.decodeEmail(cfEncode("user@localhost")))
        assertNull(CloudflareUtils.decodeEmail(cfEncode("user@.com")))
        assertNull(CloudflareUtils.decodeEmail(cfEncode("user@example.")))
    }

    @Test
    fun decodeEmail_rejectsMalformedHex() {
        assertNull(CloudflareUtils.decodeEmail(null))
        assertNull(CloudflareUtils.decodeEmail(""))
        assertNull(CloudflareUtils.decodeEmail("ab"))
        assertNull(CloudflareUtils.decodeEmail("abc"))
        assertNull(CloudflareUtils.decodeEmail(cfEncode("user@example.com") + "0"))
        assertNull(CloudflareUtils.decodeEmail("zz" + cfEncode("user@example.com").drop(2)))
        // Invalid UTF-8 sequence (lone continuation byte 0x80 xor key)
        assertNull(CloudflareUtils.decodeEmail("00" + "75" + "80" + "40" + "65" + "2e" + "63" + "6f"))
    }

    // ---------------------------------------------------------------------
    // (6) SettingsViewModel string templates + isSuccess checks
    // ---------------------------------------------------------------------

    @Test
    fun settingsViewModel_folderMessagesUseTemplatesAndRespectFailure() {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        val repo = mockk<SettingsRepository>(relaxed = true)
        every { repo.getLocalAliases() } returns flowOf(emptyList())
        every { repo.getLocalFilters() } returns flowOf(emptyList())
        every { repo.getLocalFolders() } returns flowOf(emptyList())
        every { repo.getLocalTags() } returns flowOf(emptyList())
        coEvery { repo.createFolder("Работа") } returns ApiResponse(status = 1)
        coEvery { repo.createFolder("Плохая") } returns ApiResponse(status = 0, message = "Такая папка уже есть")
        val vm = SettingsViewModel(settingsRepo = repo, authRepo = mockk(relaxed = true))
        dispatcher.scheduler.advanceUntilIdle()

        vm.createFolder("Работа")
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals("Папка \"Работа\" успешно создана", vm.statusMessage.value)

        vm.createFolder("Плохая")
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals("Такая папка уже есть", vm.statusMessage.value)
    }

    @Test
    fun settingsViewModel_sourceHasNoBrokenDoubleSpaceTemplates() {
        val src = sourceFile("src/main/java/com/xyecoc/mail/ui/viewmodel/ViewModels.kt").readText()
        listOf("Папка  ", "Тег  ", "Алиас  ").forEach { broken ->
            assertFalse("Broken template '$broken' still present", src.contains("\"$broken"))
        }
    }

    @Test
    fun settingsScreen_nameSplitUsesWhitespaceRegexWithLimit() {
        val src = sourceFile("src/main/java/com/xyecoc/mail/ui/screens/settings/SettingsScreen.kt").readText()
        assertTrue(src.contains("split(Regex(\"\\\\s+\"), limit = 2)"))
        val parts = "  Иван   Петров  Сидоров ".trim().split(Regex("\\s+"), limit = 2)
        assertEquals(listOf("Иван", "Петров  Сидоров"), parts)
    }

    // ---------------------------------------------------------------------
    // (5)/(8) Static source guarantees
    // ---------------------------------------------------------------------

    @Test
    fun mailForegroundService_neverCallsStartForeground() {
        val service = sourceFile("src/main/java/com/xyecoc/mail/service/MailForegroundService.kt").readText()
        assertFalse(service.contains("startForeground"))
        assertFalse(service.contains("setOngoing(true)"))

        // No source file anywhere in the app may call startForeground or post the old persistent text.
        mainSourceRoot().walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val code = file.readLines().filterNot { line ->
                val t = line.trim()
                t.startsWith("*") || t.startsWith("//") || t.startsWith("/*")
            }.joinToString("\n")
            assertFalse("${file.name} calls startForeground", code.contains("startForeground"))
            assertFalse("${file.name} posts persistent service notification", code.contains("Служба быстрой доставки писем активна"))
        }
    }

    @Test
    fun manifest_doesNotRequestForegroundServiceType() {
        val manifest = sourceFile("src/main/AndroidManifest.xml").readText()
        assertFalse(manifest.contains("foregroundServiceType=\"dataSync\""))
    }

    @Test
    fun mailAlarmScheduler_prefersExactAndAllowWhileIdle_notAlarmClock() {
        val src = sourceFile("src/main/java/com/xyecoc/mail/util/MailAlarmScheduler.kt").readText()
        val code = src.lines().filterNot { it.trim().startsWith("//") }.joinToString("\n")
        assertFalse("setAlarmClock shows a status-bar alarm icon", code.contains("setAlarmClock"))
        assertTrue(code.contains("setExactAndAllowWhileIdle"))
        assertTrue(code.contains("pushPollEnabled"))
    }

    @Test
    fun readerSnippetFallback_hasNoHardcodedDarkTextColor() {
        val src = sourceFile("src/main/java/com/xyecoc/mail/ui/viewmodel/ViewModels.kt").readText()
        assertFalse(src.contains("color:#333"))
    }

    @Test
    fun composeScreen_convertsHtmlReplyQuoteToPlainText() {
        val src = sourceFile("src/main/java/com/xyecoc/mail/ui/screens/compose/ComposeScreen.kt").readText()
        assertTrue(src.contains("htmlToPlainText"))
        val plain = CloudflareUtils.htmlToPlainText(
            "<br><br><blockquote style=\"color:#555\"><b>От:</b> Bob &lt;bob@example.com&gt;<br><b>Тема:</b> Re: Hi<br><br><p>Body</p></blockquote>"
        )
        assertFalse(plain.contains("<br"))
        assertFalse(plain.contains("<b>"))
        assertFalse(plain.contains("<p"))
        assertFalse(plain.contains("blockquote"))
        assertTrue(plain.contains("От: Bob <bob@example.com>"))
        assertTrue(plain.contains("Body"))
    }

    @Test
    fun replySendRequest_keepsEditedRecipientsAndSubject() {
        val req = OfflineActionDispatcher.createSendRequest(
            com.xyecoc.mail.data.model.SendMailPayload(
                recipients = listOf("edited@example.com", "cc@example.com"),
                subject = "Re: Edited subject",
                messageHtml = "Body",
                replyToMailId = 99L
            ),
            "tok",
            emptyList()
        )
        assertEquals("reply-confirm", req.action)
        val data = req.data as Map<*, *>
        assertEquals(99L, data["mail_id"])
        assertEquals("edited@example.com,cc@example.com", data["users"])
        assertEquals("Re: Edited subject", data["subject"])
    }

    @Test
    fun sendMail_propagatesSelectedSenderAliasToRequest() = runBlocking {
        val f = RepoFixture()
        f.repo.sendMail(
            recipients = listOf("recipient@example.com"),
            subject = "Alias test",
            messageHtml = "<p>Hello</p>",
            from = "alias@xyecoc.com"
        )
        val storedPayload = Gson().fromJson(
            f.inserted.captured.payloadJson,
            com.xyecoc.mail.data.model.SendMailPayload::class.java
        )
        assertEquals("alias@xyecoc.com", storedPayload.from)

        val req = OfflineActionDispatcher.createSendRequest(storedPayload, "tok", emptyList())
        val data = req.data as Map<*, *>
        val params = req.params as Map<*, *>
        assertEquals("alias@xyecoc.com", data["from"])
        assertEquals("alias@xyecoc.com", params["from"])
    }

    @Test
    fun webSocketAndFcmPaths_gateOnNotificationsEnabledAndSanitize() {
        val app = sourceFile("src/main/java/com/xyecoc/mail/XyecocApp.kt").readText()
        assertTrue(app.contains("getNotificationsEnabled()"))
        assertTrue(app.contains("filterNewUnreadMails"))
        val fcm = sourceFile("src/main/java/com/xyecoc/mail/service/XyecocFirebaseMessagingService.kt").readText()
        assertTrue(fcm.contains("getNotificationsEnabled()"))
        assertTrue(fcm.contains("CloudflareUtils.cleanText"))
        assertTrue(fcm.contains("NotificationHelper.markNotified"))
        val socket = sourceFile("src/main/java/com/xyecoc/mail/data/api/SocketManager.kt").readText()
        assertTrue(socket.contains("cleanMailItem"))
    }
}
