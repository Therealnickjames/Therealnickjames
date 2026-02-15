package com.jackassistant.app.data.db

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface NoteDao {
    @Query("SELECT * FROM notes ORDER BY timestamp DESC")
    fun getAllNotes(): Flow<List<NoteEntity>>
    
    @Query("SELECT * FROM notes WHERE id = :id")
    suspend fun getNoteById(id: Long): NoteEntity?
    
    @Query("SELECT * FROM notes WHERE starred = 1 ORDER BY timestamp DESC")
    fun getStarredNotes(): Flow<List<NoteEntity>>
    
    @Query("SELECT * FROM notes WHERE type = :type ORDER BY timestamp DESC")
    fun getNotesByType(type: String): Flow<List<NoteEntity>>
    
    @Query("SELECT * FROM notes ORDER BY timestamp DESC LIMIT :limit")
    fun getRecentNotes(limit: Int): Flow<List<NoteEntity>>
    
    @Insert
    suspend fun insertNote(note: NoteEntity): Long
    
    @Update
    suspend fun updateNote(note: NoteEntity)
    
    @Delete
    suspend fun deleteNote(note: NoteEntity)
    
    @Query("DELETE FROM notes WHERE id = :id")
    suspend fun deleteNoteById(id: Long)

    // Wave 2: Search & filtering
    @Query(
        """
        SELECT * FROM notes
        WHERE (
            transcript_in LIKE '%' || :query || '%'
            OR transcript_out LIKE '%' || :query || '%'
            OR tags LIKE '%' || :query || '%'
        )
        ORDER BY timestamp DESC
        """
    )
    fun searchNotes(query: String): Flow<List<NoteEntity>>

    @Query(
        """
        SELECT * FROM notes
        WHERE tags LIKE '%' || :tag || '%'
        ORDER BY timestamp DESC
        """
    )
    fun getNotesByTag(tag: String): Flow<List<NoteEntity>>

    @Query(
        """
        SELECT * FROM notes
        WHERE timestamp BETWEEN :startTime AND :endTime
        ORDER BY timestamp DESC
        """
    )
    fun getNotesByDateRange(startTime: Long, endTime: Long): Flow<List<NoteEntity>>

    @Query(
        """
        SELECT * FROM notes
        WHERE (:type IS NULL OR type = :type)
          AND (:tag IS NULL OR tags LIKE '%' || :tag || '%')
          AND timestamp BETWEEN :startTime AND :endTime
        ORDER BY timestamp DESC
        """
    )
    fun getFilteredNotes(
        type: String?,
        tag: String?,
        startTime: Long,
        endTime: Long,
    ): Flow<List<NoteEntity>>
}
