package com.trimail.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        AccountEntity::class, MessageEntity::class, MessageFts::class, AttachmentEntity::class, RuleEntity::class,
        PendingActionEntity::class,
    ],
    version = 3,
    exportSchema = true,
)
abstract class TriMailDatabase : RoomDatabase() {
    abstract fun messageDao(): MessageDao
    abstract fun attachmentDao(): AttachmentDao
    abstract fun accountDao(): AccountDao
    abstract fun ruleDao(): RuleDao
    abstract fun pendingActionDao(): PendingActionDao

    companion object {
        /** v1 -> v2: retry queue for failed server actions + gradual download of older mail. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `pending_actions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`accountId` TEXT NOT NULL, `msgKey` TEXT NOT NULL, `action` TEXT NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, `attempts` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_pending_actions_msgKey` ON `pending_actions` (`msgKey`)")
                db.execSQL("ALTER TABLE `accounts` ADD COLUMN `gmailBackfillToken` TEXT")
                db.execSQL("ALTER TABLE `accounts` ADD COLUMN `yahooInboxLowUid` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `accounts` ADD COLUMN `backfillCount` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `accounts` ADD COLUMN `backfillDone` INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v2 -> v3: meeting invites (iCalendar text) for Accept / Maybe / Decline. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `messages` ADD COLUMN `calendar` TEXT")
            }
        }

        val ALL_MIGRATIONS = arrayOf(MIGRATION_1_2, MIGRATION_2_3)
    }
}
