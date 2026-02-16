# Changelog

## [Unreleased] — Phase 1: Hilt DI + Gradle Multi-Module Split

### Architecture

- **Introduced Hilt 2.50 for dependency injection** across the entire app, replacing manual singleton wiring through `JackApplication`.
- **Split single `:app` module into 6 Gradle modules** with clean dependency boundaries:
  - `:core:security` — Keystore management, biometric auth, API key storage
  - `:core:audio` — Audio capture, playback, VAD, ExoPlayer pipe streaming
  - `:core:database` — Room database, entities, DAOs
  - `:core:network` — OkHttp/Retrofit clients, STT/TTS/Claude streaming, API services
  - `:feature:voice` — Voice loop orchestrator, intent routing, tool execution, conversation context, note classification, repositories
  - `:app` — UI screens, services, wake word engine, Hilt DI modules, navigation

### Added

- `DatabaseModule.kt` — Hilt module providing `AppDatabase`, DAOs, `NoteRepository`, `MarkdownNoteStore`
- `SecurityModule.kt` — Hilt module providing `KeystoreManager`
- `NetworkModule.kt` — Hilt module providing `ConnectionManager`, `OkHttpClient`, `NetworkManager`
- `SettingsViewModel.kt` — New `@HiltViewModel` for SettingsScreen (replaces direct `KeystoreManager` construction)

### Changed

- `JackApplication` — Stripped all `lazy` singleton properties; now only `@HiltAndroidApp` with `@Inject lateinit var connectionManager` for prewarm
- `MainActivity` — Added `@AndroidEntryPoint` annotation
- `HomeViewModel` — Migrated to `@HiltViewModel` with `@Inject constructor`; no longer casts `application as JackApplication`
- `NotesViewModel` — Migrated to `@HiltViewModel`; changed from `AndroidViewModel` to `ViewModel`
- `HistoryViewModel` — Migrated to `@HiltViewModel`; changed from `AndroidViewModel` to `ViewModel`
- `JackStreamingService` — Added `@AndroidEntryPoint` with `@Inject` fields; removed `JackApplication` cast in `ensureRuntimeStarted()`
- `HomeScreen` — Uses `hiltViewModel()` instead of `viewModel()`; reads `keystoreManager` from ViewModel
- `NotesScreen` — Uses `hiltViewModel()`
- `HistoryScreen` — Uses `hiltViewModel()`
- `SettingsScreen` — Uses `hiltViewModel()` with new `SettingsViewModel`; no longer creates `KeystoreManager(context)` directly
- `AppDatabase` — Removed dead `getDatabase()` companion object singleton (Hilt provides it now)
- `PipeRegistry` — Removed `internal` visibility modifier (now accessed cross-module from `:core:network`)
- `AssistantToolExecutor` — Inlined `TimerAlarmReceiver.EXTRA_LABEL` constant and class reference to break circular module dependency
- `ConversationContextStore` — Fixed `Collection.takeLast()` to `toList().takeLast()`; fixed `JSONObject.put()` overload ambiguity
- `VoiceLoopOrchestrator` — Added missing `import kotlinx.coroutines.cancel`
- `NavGraph` — Replaced unsupported `NavigationBar(shape=...)` parameter with `Modifier.clip()`

### Removed

- All manual singleton properties from `JackApplication` (`database`, `keystoreManager`, `connectionManager`, `networkManager`, `markdownNoteStore`)
- `AppDatabase.getDatabase()` companion object singleton
- Direct `KeystoreManager(context)` construction in UI screens
- All `(application as JackApplication)` casts throughout the codebase

### Build

- Root `build.gradle.kts` — Added `com.android.library` and `com.google.dagger.hilt.android` plugins
- `app/build.gradle.kts` — Added Hilt plugin/deps; replaced direct library deps with `implementation(project(...))` module deps
- `settings.gradle.kts` — Includes all 6 modules
- Unit tests moved to their correct modules (audio tests to `:core:audio`, network tests to `:core:network`)
- Package names unchanged across all modules — zero import rewrites for the split
