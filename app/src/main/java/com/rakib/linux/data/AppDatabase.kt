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

@Database(
    entities = [DistroEntity::class, InstalledAppEntity::class, SessionEntity::class],
    version = 1,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun distroDao(): DistroDao
    abstract fun installedAppDao(): InstalledAppDao
    abstract fun sessionDao(): SessionDao
}
