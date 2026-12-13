package com.metrolist.shared.db

import androidx.room3.RoomDatabase
import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

val MIGRATION_65_66 =
    object : Migration(65, 66) {
        override suspend fun migrate(connection: SQLiteConnection) {
            connection.execSQL("CREATE INDEX index_cached_audio_kind_lastAccessedAt ON cached_audio(kind, lastAccessedAt)")
            connection.execSQL("CREATE INDEX index_cached_audio_kind_cachedAt ON cached_audio(kind, cachedAt)")
            connection.execSQL("ALTER TABLE cached_audio ADD COLUMN autoMix INTEGER NOT NULL DEFAULT 0")
            connection.execSQL("ALTER TABLE song ADD COLUMN albumArtist TEXT")
            connection.execSQL("ALTER TABLE song ADD COLUMN discNumber INTEGER")
            connection.execSQL("ALTER TABLE song ADD COLUMN trackNumber INTEGER")
            connection.execSQL("ALTER TABLE song ADD COLUMN genre TEXT")
            connection.execSQL("ALTER TABLE song ADD COLUMN replayGainTrackDb REAL")
            connection.execSQL("ALTER TABLE song ADD COLUMN replayGainAlbumDb REAL")
            connection.execSQL("ALTER TABLE song ADD COLUMN iTunNorm TEXT")
            connection.execSQL(
                """CREATE TABLE download_queue(
                    songId TEXT NOT NULL PRIMARY KEY, position INTEGER NOT NULL, songJson TEXT NOT NULL,
                    state TEXT NOT NULL, enqueuedAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL,
                    downloadedBytes INTEGER NOT NULL, totalBytes INTEGER, attemptCount INTEGER NOT NULL, lastError TEXT
                )""",
            )
            connection.execSQL("CREATE TABLE offline_key(docId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, kind TEXT NOT NULL, sourceId TEXT NOT NULL)")
            connection.execSQL("CREATE UNIQUE INDEX index_offline_key_kind_sourceId ON offline_key(kind, sourceId)")
            connection.execSQL("CREATE VIRTUAL TABLE offline_fts USING FTS4(body TEXT NOT NULL, tokenize=unicode61)")
            installOfflineIndex(connection)
        }
    }

internal object OfflineIndexCallback : RoomDatabase.Callback() {
    override suspend fun onCreate(connection: SQLiteConnection) = installOfflineIndex(connection)
}

private fun installOfflineIndex(connection: SQLiteConnection) {
    // Only update indexed fields. A play-count update must not re-tokenize the library.
    val sources = mapOf(
        "song" to listOf("title", "customTitle", "customArtist", "albumName", "albumArtist", "genre"),
        "artist" to listOf("name"),
        "album" to listOf("title"),
        "playlist" to listOf("name"),
        "lyrics" to listOf("lyrics", "userLyrics"),
    )
    for ((table, fields) in sources) {
        fun body(alias: String) = fields.joinToString(" || ' ' || ") { "COALESCE($alias.$it, '')" }
        val changed = (fields + "id").joinToString(" OR ") { "OLD.$it IS NOT NEW.$it" }
        // The outer INSERT OR REPLACE policy can override a trigger's conflict
        // policy. Check existence explicitly to keep the document ID stable.
        val insert = """
            INSERT INTO offline_key(kind, sourceId) SELECT '$table', NEW.id
                WHERE NOT EXISTS(SELECT 1 FROM offline_key WHERE kind='$table' AND sourceId=NEW.id);
            INSERT OR REPLACE INTO offline_fts(rowid, body)
                SELECT docId, ${body("NEW")} FROM offline_key WHERE kind='$table' AND sourceId=NEW.id;
        """
        val delete = """
            DELETE FROM offline_fts WHERE rowid=(SELECT docId FROM offline_key WHERE kind='$table' AND sourceId=OLD.id);
            DELETE FROM offline_key WHERE kind='$table' AND sourceId=OLD.id;
        """
        connection.execSQL("CREATE TRIGGER offline_${table}_ai AFTER INSERT ON $table BEGIN $insert END")
        connection.execSQL("CREATE TRIGGER offline_${table}_au AFTER UPDATE ON $table WHEN $changed BEGIN $delete $insert END")
        connection.execSQL("CREATE TRIGGER offline_${table}_ad AFTER DELETE ON $table BEGIN $delete END")
        connection.execSQL("INSERT INTO offline_key(kind,sourceId) SELECT '$table', id FROM $table")
        connection.execSQL(
            """INSERT INTO offline_fts(rowid,body) SELECT k.docId, ${body("t")}
               FROM offline_key k JOIN $table t ON k.sourceId=t.id WHERE k.kind='$table'""",
        )
    }
}
