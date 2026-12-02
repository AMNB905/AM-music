package com.am.music.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface FavoritesDao {

    @Query("SELECT songId FROM favorites ORDER BY position ASC, addedAt DESC")
    fun observeIds(): Flow<List<String>>

    @Query("SELECT * FROM favorites ORDER BY position ASC, addedAt DESC")
    fun observeAll(): Flow<List<FavoriteEntity>>

    /** 云同步用的一次性全量（不建立观察）。 */
    @Query("SELECT * FROM favorites ORDER BY position ASC, addedAt DESC")
    suspend fun allFavoritesOnce(): List<FavoriteEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM favorites WHERE songId = :songId)")
    suspend fun isFavorite(songId: String): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun add(entity: FavoriteEntity)

    @Query("DELETE FROM favorites WHERE songId = :songId")
    suspend fun remove(songId: String)

    @Query("DELETE FROM favorites")
    suspend fun clearAll()

    /** 拖动排序 / 整体重排：逐首落 position。 */
    @Query("UPDATE favorites SET position = :position WHERE songId = :songId")
    suspend fun updatePosition(songId: String, position: Long)

    @Query("SELECT MIN(position) FROM favorites")
    suspend fun minPosition(): Long?

    @Query("SELECT MAX(position) FROM favorites")
    suspend fun maxPosition(): Long?
}