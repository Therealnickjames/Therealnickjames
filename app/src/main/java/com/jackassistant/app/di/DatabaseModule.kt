package com.jackassistant.app.di

import android.content.Context
import androidx.room.Room
import com.jackassistant.app.data.db.AppDatabase
import com.jackassistant.app.data.db.NoteDao
import com.jackassistant.app.data.db.SettingsDao
import com.jackassistant.app.data.repository.MarkdownNoteStore
import com.jackassistant.app.data.repository.NoteRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideAppDatabase(@ApplicationContext context: Context): AppDatabase {
        return Room.databaseBuilder(
            context,
            AppDatabase::class.java,
            "jack_database",
        )
            .fallbackToDestructiveMigration()
            .build()
    }

    @Provides
    fun provideNoteDao(database: AppDatabase): NoteDao {
        return database.noteDao()
    }

    @Provides
    fun provideSettingsDao(database: AppDatabase): SettingsDao {
        return database.settingsDao()
    }

    @Provides
    @Singleton
    fun provideNoteRepository(noteDao: NoteDao): NoteRepository {
        return NoteRepository(noteDao)
    }

    @Provides
    @Singleton
    fun provideMarkdownNoteStore(@ApplicationContext context: Context): MarkdownNoteStore {
        return MarkdownNoteStore(context)
    }
}
