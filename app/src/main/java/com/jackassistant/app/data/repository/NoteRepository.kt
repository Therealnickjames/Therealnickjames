package com.jackassistant.app.data.repository

import com.jackassistant.app.data.db.NoteDao
import com.jackassistant.app.data.db.NoteEntity
import kotlinx.coroutines.flow.Flow

class NoteRepository(private val noteDao: NoteDao) {

    fun getAllNotes(): Flow<List<NoteEntity>> = noteDao.getAllNotes()

    fun getRecentNotes(limit: Int = 10): Flow<List<NoteEntity>> = noteDao.getRecentNotes(limit)

    fun getStarredNotes(): Flow<List<NoteEntity>> = noteDao.getStarredNotes()

    fun getNotesByType(type: String): Flow<List<NoteEntity>> = noteDao.getNotesByType(type)

    // Wave 2: search & filtering
    fun searchNotes(query: String): Flow<List<NoteEntity>> = noteDao.searchNotes(query)

    fun getNotesByTag(tag: String): Flow<List<NoteEntity>> = noteDao.getNotesByTag(tag)

    fun getNotesByDateRange(startTime: Long, endTime: Long): Flow<List<NoteEntity>> =
        noteDao.getNotesByDateRange(startTime, endTime)

    fun getFilteredNotes(
        type: String? = null,
        tag: String? = null,
        startTime: Long = 0L,
        endTime: Long = System.currentTimeMillis(),
    ): Flow<List<NoteEntity>> = noteDao.getFilteredNotes(type, tag, startTime, endTime)

    suspend fun getNoteById(id: Long): NoteEntity? = noteDao.getNoteById(id)

    suspend fun insertNote(note: NoteEntity): Long = noteDao.insertNote(note)

    suspend fun updateNote(note: NoteEntity) = noteDao.updateNote(note)

    suspend fun deleteNote(note: NoteEntity) = noteDao.deleteNote(note)

    suspend fun deleteNoteById(id: Long) = noteDao.deleteNoteById(id)

    suspend fun createConversationNote(
        transcriptIn: String,
        transcriptOut: String,
        timestamp: Long = System.currentTimeMillis()
    ): Long {
        return insertNote(
            NoteEntity(
                timestamp = timestamp,
                transcriptIn = transcriptIn,
                transcriptOut = transcriptOut,
                type = "conversation"
            )
        )
    }
}
