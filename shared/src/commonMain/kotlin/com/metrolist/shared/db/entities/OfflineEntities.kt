package com.metrolist.shared.db.entities

import androidx.room3.Entity
import androidx.room3.Fts4
import androidx.room3.Index
import androidx.room3.PrimaryKey

@Entity(tableName = "download_queue")
data class DownloadQueueEntity(
    @PrimaryKey val songId: String,
    val position: Int,
    val songJson: String,
    val state: String,
    val enqueuedAt: Long,
    val updatedAt: Long,
    val downloadedBytes: Long,
    val totalBytes: Long?,
    val attemptCount: Int,
    val lastError: String?,
)

// Keep a stable integer document ID even if VACUUM renumbers source rowids.
@Entity(tableName = "offline_key", indices = [Index(value = ["kind", "sourceId"], unique = true)])
data class OfflineKey(
    @PrimaryKey(autoGenerate = true) val docId: Long = 0,
    val kind: String,
    val sourceId: String,
)

@Fts4(tokenizer = "unicode61")
@Entity(tableName = "offline_fts")
data class OfflineText(val body: String)
