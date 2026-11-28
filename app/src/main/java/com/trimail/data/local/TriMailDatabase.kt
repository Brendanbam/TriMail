package com.trimail.data.local

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [AccountEntity::class, MessageEntity::class, MessageFts::class, AttachmentEntity::class, RuleEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class TriMailDatabase : RoomDatabase() {
    abstract fun messageDao(): MessageDao
    abstract fun attachmentDao(): AttachmentDao
    abstract fun accountDao(): AccountDao
    abstract fun ruleDao(): RuleDao
}
