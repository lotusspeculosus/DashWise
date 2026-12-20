package com.dashwise.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

object ScanStatus {
    const val RUNNING = "RUNNING"
    const val PAUSED = "PAUSED"
    const val DONE = "DONE"
    const val ABANDONED = "ABANDONED"
}

object DidStatus {
    const val CONFIRMED = "CONFIRMED"
    const val REJECTED = "REJECTED"
}

/** One mode 22 sweep. [nextDid] is saved continuously so a scan resumes after an app restart. */
@Entity(tableName = "scan_session")
data class ScanSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val header: String,
    val startDid: Int,
    val endDid: Int,
    val nextDid: Int,
    val status: String,
    val found: Int = 0,
    val negative: Int = 0,
    val noReply: Int = 0,
    val createdAt: Long,
    val updatedAt: Long,
)

/** A positive (62 …) mode 22 response. [dataHex] = bytes after the DID; [responseHex] = whole payload. */
@Entity(tableName = "did_result", primaryKeys = ["header", "did"])
data class DidResultEntity(
    val header: String,
    val did: Int,
    val sessionId: Long,
    val dataHex: String,
    val responseHex: String,
    val length: Int,
    val firstSeen: Long,
    val lastSeen: Long,
    val watched: Boolean = false,
)

/** The user's verdict on a DID: confirmed (with name/unit/formula, shown on Live) or rejected. */
@Entity(tableName = "user_did", primaryKeys = ["header", "did"])
data class UserDidEntity(
    val header: String,
    val did: Int,
    val status: String,
    val name: String,
    val unit: String,
    val formula: String,
    val updatedAt: Long,
)

@Entity(tableName = "known_device")
data class KnownDeviceEntity(
    @PrimaryKey val address: String,
    val name: String?,
    val lastConnected: Long,
)

@Dao
interface ScanDao {
    @Insert
    suspend fun insertSession(s: ScanSessionEntity): Long

    @Query("SELECT * FROM scan_session WHERE id = :id")
    suspend fun session(id: Long): ScanSessionEntity?

    @Query("SELECT * FROM scan_session WHERE status IN ('RUNNING','PAUSED') ORDER BY updatedAt DESC LIMIT 1")
    suspend fun latestUnfinished(): ScanSessionEntity?

    @Query(
        "UPDATE scan_session SET nextDid = :next, found = :found, negative = :negative, " +
            "noReply = :noReply, status = :status, updatedAt = :now WHERE id = :id",
    )
    suspend fun updateProgress(id: Long, next: Int, found: Int, negative: Int, noReply: Int, status: String, now: Long)

    @Query("UPDATE scan_session SET status = :status, updatedAt = :now WHERE id = :id")
    suspend fun setStatus(id: Long, status: String, now: Long)

    @Query("SELECT * FROM did_result WHERE header = :header AND did = :did")
    suspend fun result(header: String, did: Int): DidResultEntity?

    @Upsert
    suspend fun upsertResult(r: DidResultEntity)

    @Query("DELETE FROM did_result WHERE header = :header AND did = :did")
    suspend fun deleteResult(header: String, did: Int)

    @Query("SELECT * FROM did_result ORDER BY header, did")
    fun results(): Flow<List<DidResultEntity>>

    @Query("SELECT * FROM did_result ORDER BY header, did")
    suspend fun resultsNow(): List<DidResultEntity>

    @Query("SELECT * FROM did_result WHERE watched = 1 ORDER BY header, did")
    fun watched(): Flow<List<DidResultEntity>>

    @Query("UPDATE did_result SET watched = :watched WHERE header = :header AND did = :did")
    suspend fun setWatched(header: String, did: Int, watched: Boolean)

    @Query("UPDATE did_result SET watched = 0")
    suspend fun clearWatched()
}

@Dao
interface UserDidDao {
    @Upsert
    suspend fun upsert(d: UserDidEntity)

    @Query("DELETE FROM user_did WHERE header = :header AND did = :did")
    suspend fun delete(header: String, did: Int)

    @Query("SELECT * FROM user_did ORDER BY header, did")
    fun all(): Flow<List<UserDidEntity>>

    @Query("SELECT * FROM user_did WHERE status = 'CONFIRMED' ORDER BY header, did")
    fun confirmed(): Flow<List<UserDidEntity>>
}

@Dao
interface DeviceDao {
    @Upsert
    suspend fun upsert(d: KnownDeviceEntity)

    @Query("SELECT * FROM known_device ORDER BY lastConnected DESC")
    fun all(): Flow<List<KnownDeviceEntity>>
}

@Database(
    entities = [ScanSessionEntity::class, DidResultEntity::class, UserDidEntity::class, KnownDeviceEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun scanDao(): ScanDao
    abstract fun userDidDao(): UserDidDao
    abstract fun deviceDao(): DeviceDao

    companion object {
        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "dashwise.db").build()
    }
}
