package com.xyecoc.mail

import android.app.Application
import com.google.firebase.FirebaseApp
import com.google.firebase.crashlytics.FirebaseCrashlytics
import com.xyecoc.mail.util.RemoteConfigManager
import com.xyecoc.mail.data.local.AppDatabase
import com.xyecoc.mail.util.NetworkMonitor
import com.xyecoc.mail.util.SecurePrefs
import coil.ImageLoaderFactory
import coil.ImageLoader
import coil.disk.DiskCache
import kotlinx.coroutines.launch

class XyecocApp : Application(), ImageLoaderFactory {

    lateinit var database: AppDatabase
        private set

    lateinit var securePrefs: SecurePrefs
        private set

    lateinit var networkMonitor: NetworkMonitor
        private set

    lateinit var offlineActionDispatcher: com.xyecoc.mail.data.api.OfflineActionDispatcher
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        database = AppDatabase.getInstance(this)
        securePrefs = SecurePrefs(this)
        networkMonitor = NetworkMonitor(this)

        offlineActionDispatcher = com.xyecoc.mail.data.api.OfflineActionDispatcher(
            context = this,
            db = database,
            api = com.xyecoc.mail.data.api.ApiService(),
            prefs = securePrefs,
            networkMonitor = networkMonitor
        )

        // Firebase initialization
        FirebaseApp.initializeApp(this)

        // Crashlytics: включить сбор крашей
        FirebaseCrashlytics.getInstance().setCrashlyticsCollectionEnabled(true)

        // Remote Config через единый менеджер
        RemoteConfigManager.initialize()

        // Привязка аккаунта к Firebase Analytics, Crashlytics и FCM топикам
        com.xyecoc.mail.util.FirebaseUserHelper.syncUser(this)

        // Синхронизация фоновой службы и опроса почты
        MainActivity.syncPeriodicWork(this)

        // Принудительно гасим persistent-уведомление старой фоновой службы
        com.xyecoc.mail.service.MailForegroundService.stop(this)

        // Подключаем WebSocket для живых уведомлений пока приложение работает
        com.xyecoc.mail.data.api.SocketManager.shared.attachNetworkMonitor(networkMonitor)
        val initialToken = securePrefs.getToken()
        if (!initialToken.isNullOrBlank()) {
            com.xyecoc.mail.data.api.SocketManager.shared.connect(initialToken)
        }

        // Моментальные уведомления через WebSocket если сокет активен
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            com.xyecoc.mail.data.api.SocketManager.shared.mailUpdatesFlow.collect { update ->
                if (securePrefs.getNotificationsEnabled() && (update.isSuccess() || update.mails != null)) {
                    val mails = update.mails ?: return@collect
                    val knownIds = runCatching { database.mailDao().getMailIdsByFolder("inbox").toHashSet() }.getOrDefault(emptySet())
                    val maxKnownId = runCatching { database.mailDao().getMaxMailId("inbox") ?: 0L }.getOrDefault(0L)
                    val newUnread = com.xyecoc.mail.util.NotificationHelper.filterNewUnreadMails(
                        mails = mails,
                        knownIds = knownIds,
                        maxKnownId = maxKnownId
                    )
                    for (mail in newUnread.take(5)) {
                        com.xyecoc.mail.util.NotificationHelper.showNewMailNotification(instance, mail)
                    }
                }
            }
        }
    }


    override fun newImageLoader(): ImageLoader {
        val cacheSizeMb = RemoteConfigManager.avatarCacheSizeMb.coerceAtLeast(5L)
        return ImageLoader.Builder(this)
            .components {
                if (android.os.Build.VERSION.SDK_INT >= 28) {
                    add(coil.decode.ImageDecoderDecoder.Factory())
                } else {
                    add(coil.decode.GifDecoder.Factory())
                }
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(cacheSizeMb * 1024 * 1024)
                    .build()
            }
            .build()
    }

    companion object {
        lateinit var instance: XyecocApp
            private set
    }
}
