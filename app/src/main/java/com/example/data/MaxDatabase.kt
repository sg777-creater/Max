package com.example.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "command_logs")
data class CommandLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val userPrompt: String,
    val assistantReply: String,
    val actionBadge: String,
    val succeeded: Boolean,
    val timestampMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "quick_macros")
data class QuickMacroEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val commandText: String,
    val category: String = "CUSTOM"
)

@Dao
interface CommandLogDao {
    @Query("SELECT * FROM command_logs ORDER BY timestampMs DESC LIMIT 120")
    fun observeRecent(): Flow<List<CommandLogEntity>>

    @Insert
    suspend fun insert(entry: CommandLogEntity): Long

    @Query("DELETE FROM command_logs")
    suspend fun clearAll()
}

@Dao
interface QuickMacroDao {
    @Query("SELECT * FROM quick_macros ORDER BY id ASC")
    fun observeAll(): Flow<List<QuickMacroEntity>>

    @Insert
    suspend fun insert(macro: QuickMacroEntity): Long

    @Query("DELETE FROM quick_macros WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT COUNT(*) FROM quick_macros")
    suspend fun count(): Int
}

@Database(
    entities = [CommandLogEntity::class, QuickMacroEntity::class],
    version = 1,
    exportSchema = false
)
abstract class MaxDatabase : RoomDatabase() {
    abstract fun commandLogDao(): CommandLogDao
    abstract fun quickMacroDao(): QuickMacroDao

    companion object {
        @Volatile
        private var instance: MaxDatabase? = null

        fun getInstance(context: Context): MaxDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    MaxDatabase::class.java,
                    "max_ai_local.db"
                )
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
