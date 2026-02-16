package com.jackassistant.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "notes")
data class NoteEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    
    @ColumnInfo(name = "timestamp")
    val timestamp: Long,
    
    @ColumnInfo(name = "transcript_in")
    val transcriptIn: String,
    
    @ColumnInfo(name = "transcript_out")
    val transcriptOut: String,
    
    @ColumnInfo(name = "tags")
    val tags: String = "", // JSON array as string
    
    @ColumnInfo(name = "type")
    val type: String = "conversation", // conversation, note, reminder, etc.
    
    @ColumnInfo(name = "starred")
    val starred: Boolean = false
)