package com.hoplink.data.local.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/**
 * Local SQLite database for HopLink (messages, peer display names, seen packet IDs,
 * pending outbound retry records, and store-and-forward relay queue).
 *
 * Security & threading rules:
 * - Never enables `allowMainThreadQueries()`; all Room operations run on `Dispatchers.IO`.
 * - App cloud backup is disabled (`android:allowBackup="false"` in `AndroidManifest.xml`).
 */
@Database(
    entities = [
        PeerProfileEntity::class,
        MessageEntity::class,
        SeenPacketEntity::class,
        PendingOutboundEntity::class,
        ForwardingQueueEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class HopLinkDatabase : RoomDatabase() {
    abstract fun peerProfileDao(): PeerProfileDao
    abstract fun messageDao(): MessageDao
    abstract fun seenPacketDao(): SeenPacketDao
    abstract fun pendingOutboundDao(): PendingOutboundDao
    abstract fun forwardingQueueDao(): ForwardingQueueDao

    companion object {
        private const val DATABASE_NAME = "hoplink.db"

        fun create(context: Context): HopLinkDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                HopLinkDatabase::class.java,
                DATABASE_NAME
            ).build()
        }
    }
}
