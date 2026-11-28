package com.rakib.linux.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

/** One installed Linux distribution (its rootfs lives as a plain directory
 *  under app-private storage and survives app restarts). */
@Entity(tableName = "distros")
data class DistroEntity(
    @PrimaryKey val id: String, // e.g. "ubuntu-24.04"
    val name: String,           // e.g. "Ubuntu 24.04 LTS"
    val version: String,
    val rootfsPath: String,
    val state: String,          // NOT_INSTALLED | DOWNLOADING | VERIFYING | EXTRACTING | READY | ERROR
    val downloadId: Long = -1L,
    val statusMessage: String = "",
    val installedAt: Long = 0L
)

/** One GUI/CLI app installed inside Linux, discovered by scanning
 *  /usr/share/applications/ desktop files inside the rootfs. */
@Entity(tableName = "installed_apps")
data class InstalledAppEntity(
    @PrimaryKey val id: String, // desktop file name without extension, or package name
    val name: String,
    val exec: String,           // parsed Exec with freedesktop field codes stripped
    val iconPath: String?,
    val packageName: String?,
    val desktopFilePath: String,
    val distro: String,
    val categories: String,
    val terminal: Boolean,
    val installedAt: Long
)

/** The persisted "session" record. The Linux filesystem persists; running
 *  processes / the VNC server do NOT — so on every app launch we re-start
 *  proot + VNC from this record. */
@Entity(tableName = "sessions")
data class SessionEntity(
    @PrimaryKey val id: String = "default",
    val distroId: String,
    val display: String = ":1",
    val geometry: String = "1280x720",
    val lastStartedAt: Long = 0L,
    val guiEnabled: Boolean = false
)

/** One download / install event (rootfs, catalog app, .deb, backup) —
 *  shown in Settings as download history. */
@Entity(tableName = "download_history")
data class DownloadHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String, // rootfs | app | deb | backup
    val label: String,
    val detail: String,
    val bytes: Long = 0L,
    val state: String, // STARTED | DONE | FAILED
    val at: Long = System.currentTimeMillis()
)

/** One diagnostics report (proot failure, setup failure) — the detailed
 *  error text the Diagnostics screen shows and copies. */
@Entity(tableName = "diagnostics")
data class DiagnosticsEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val at: Long = System.currentTimeMillis(),
    val kind: String, // proot | setup | download
    val text: String
)

/** Recently used Linux app (by catalog/desktop id). */
@Entity(tableName = "recent_apps")
data class RecentAppEntity(
    @PrimaryKey val id: String,
    val name: String,
    val lastUsedAt: Long = System.currentTimeMillis()
)

@Dao
interface DistroDao {
    @Query("SELECT * FROM distros ORDER BY name")
    fun getAll(): Flow<List<DistroEntity>>

    @Query("SELECT * FROM distros WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DistroEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(distro: DistroEntity)

    @Query("DELETE FROM distros WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface InstalledAppDao {
    @Query("SELECT * FROM installed_apps ORDER BY name")
    fun getAll(): Flow<List<InstalledAppEntity>>

    @Query("SELECT * FROM installed_apps WHERE distro = :distro ORDER BY name")
    fun getByDistro(distro: String): Flow<List<InstalledAppEntity>>

    @Query("SELECT * FROM installed_apps WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): InstalledAppEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(app: InstalledAppEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(apps: List<InstalledAppEntity>)

    @Query("DELETE FROM installed_apps WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM installed_apps WHERE distro = :distro")
    suspend fun deleteByDistro(distro: String)
}

@Dao
interface SessionDao {
    @Query("SELECT * FROM sessions WHERE id = 'default' LIMIT 1")
    suspend fun getDefault(): SessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(session: SessionEntity)
}

@Dao
interface DownloadHistoryDao {
    @Query("SELECT * FROM download_history ORDER BY at DESC LIMIT 50")
    fun getAll(): Flow<List<DownloadHistoryEntity>>

    @Insert
    suspend fun insert(entry: DownloadHistoryEntity)

    @Query("DELETE FROM download_history WHERE at < :before")
    suspend fun pruneBefore(before: Long)
}

@Dao
interface DiagnosticsDao {
    @Query("SELECT * FROM diagnostics ORDER BY at DESC LIMIT 20")
    fun getAll(): Flow<List<DiagnosticsEntity>>

    @Query("SELECT * FROM diagnostics ORDER BY at DESC LIMIT 1")
    suspend fun getLatest(): DiagnosticsEntity?

    @Insert
    suspend fun insert(entry: DiagnosticsEntity)

    @Query("DELETE FROM diagnostics")
    suspend fun clear()
}

@Dao
interface RecentAppDao {
    @Query("SELECT * FROM recent_apps ORDER BY lastUsedAt DESC LIMIT 8")
    fun getRecent(): Flow<List<RecentAppEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(app: RecentAppEntity)
}

@Database(
    entities = [
        DistroEntity::class, InstalledAppEntity::class, SessionEntity::class,
        DownloadHistoryEntity::class, DiagnosticsEntity::class, RecentAppEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun distroDao(): DistroDao
    abstract fun installedAppDao(): InstalledAppDao
    abstract fun sessionDao(): SessionDao
    abstract fun downloadHistoryDao(): DownloadHistoryDao
    abstract fun diagnosticsDao(): DiagnosticsDao
    abstract fun recentAppDao(): RecentAppDao
}
