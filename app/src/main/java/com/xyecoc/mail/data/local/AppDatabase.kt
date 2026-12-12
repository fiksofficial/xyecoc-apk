package com.xyecoc.mail.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.xyecoc.mail.data.local.entity.PendingAction
import com.xyecoc.mail.data.model.*

@Database(
    entities = [
        MailItem::class,
        Folder::class,
        Tag::class,
        FilterItem::class,
        AliasAddress::class,
        FeedbackItem::class,
        UserAccount::class,
        PendingAction::class
    ],
    version = 6,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {

    abstract fun mailDao(): MailDao
    abstract fun folderDao(): FolderDao
    abstract fun tagDao(): TagDao
    abstract fun filterDao(): FilterDao
    abstract fun aliasDao(): AliasDao
    abstract fun feedbackDao(): FeedbackDao
    abstract fun accountDao(): AccountDao
    abstract fun pendingActionDao(): PendingActionDao

    companion object {
        internal val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE mails ADD COLUMN tagId INTEGER")
            }
        }

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "xyecoc_mail.db"
                ).addMigrations(MIGRATION_5_6).fallbackToDestructiveMigration().build()
                INSTANCE = instance
                instance
            }
        }
    }
}
