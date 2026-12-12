package com.xyecoc.mail

import android.app.Application
import android.os.Build
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.disk.DiskCache
import com.google.firebase.FirebaseApp
import com.google.firebase.crashlytics.FirebaseCrashlytics
import com.xyecoc.mail.data.api.ApiService
import com.xyecoc.mail.data.api.OfflineActionDispatcher
import com.xyecoc.mail.data.api.SocketManager
import com.xyecoc.mail.data.local.AppDatabase
import com.xyecoc.mail.util.FirebaseUserHelper
import com.xyecoc.mail.util.NetworkMonitor
import com.xyecoc.mail.util.NotificationHelper
import com.xyecoc.mail.util.RemoteConfigManager
import com.xyecoc.mail.util.SecurePrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

class XyecocApp : Application(), ImageLoaderFactory {

    val applicationScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var database: AppDatabase
        private set

    lateinit var securePrefs: SecurePrefs
        private set

    lateinit var networkMonitor: NetworkMonitor
        private set

    lateinit var offlineActionDispatcher: OfflineActionDispatcher
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        database = AppDatabase.getInstance(this)
        securePrefs = SecurePrefs(this)
        networkMonitor = NetworkMonitor(this)

        offlineActionDispatcher = OfflineActionDispatcher(
            context = this,
            db = database,
            api = ApiService.shared,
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
        FirebaseUserHelper.syncUser(this)

        NotificationHelper.ensureChannel(this)
        // A first sign-in and late Remote Config activation can both happen
        // after Application.onCreate, while the activity is already running.
        applicationScope.launch {
            combine(securePrefs.tokenFlow, RemoteConfigManager.configUpdates) { token, _ ->
                Triple(!token.isNullOrBlank(), securePrefs.getNotificationsEnabled() &&
                    RemoteConfigManager.pushPollEnabled, securePrefs.getPollInterval())
            }.distinctUntilChanged().collect {
                MainActivity.syncPeriodicWork(this@XyecocApp)
            }
        }

        // Подключаем WebSocket для живых уведомлений пока приложение работает
        SocketManager.shared.attachNetworkMonitor(networkMonitor)
        val initialToken = securePrefs.getToken()
        if (!initialToken.isNullOrBlank()) {
            SocketManager.shared.connect(initialToken)
        }

        // Моментальные уведомления через WebSocket если сокет активен
        applicationScope.launch {
            SocketManager.shared.mailUpdatesFlow.collect { update ->
                if (securePrefs.getNotificationsEnabled() && (update.isSuccess() || update.mails != null)) {
                    val mails = update.mails ?: return@collect
                    val knownIds = runCatching { database.mailDao().getMailIdsByFolder("inbox").toHashSet() }.getOrDefault(emptySet())
                    val maxKnownId = runCatching { database.mailDao().getMaxMailId("inbox") ?: 0L }.getOrDefault(0L)
                    val newUnread = NotificationHelper.filterNewUnreadMails(
                        mails = mails,
                        knownIds = knownIds,
                        maxKnownId = maxKnownId
                    )
                    for (mail in newUnread.take(5)) {
                        NotificationHelper.showNewMailNotification(instance, mail)
                    }
                }
            }
        }
    }

    override fun newImageLoader(): ImageLoader {
        val cacheSizeMb = RemoteConfigManager.avatarCacheSizeMb.coerceAtLeast(5L)
        return ImageLoader.Builder(this)
            .components {
                if (Build.VERSION.SDK_INT >= 28) {
                    add(ImageDecoderDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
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
