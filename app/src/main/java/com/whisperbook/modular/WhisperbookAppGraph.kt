package com.whisperbook.modular

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Application-scoped dependency graph and long-running task coordinator (ADR 0027).
 *
 * Book imports, restarts, audiobook exports, and plugin queries execute inside [appScope] instead
 * of an Activity-bound coroutine scope, guaranteeing screen rotation or configuration changes never
 * kill in-flight work.
 */
class WhisperbookAppGraph(val app: Application) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val composition: NativeComposition by lazy { NativeComposition(app) }
    val modelPacks: ModelPacks by lazy { ModelPacks(app) }
    val companionClient: CompanionClient by lazy { CompanionClient(app) }
    internal val pluginDiscovery: PluginDiscovery by lazy { PluginDiscovery(app) }
    internal val companionDiscovery: CompanionDiscovery by lazy { CompanionDiscovery(app) }
    internal val governor: PipelineGovernor by lazy { PipelineGovernor.of(app) }

    data class ImportState(
        val importing: Boolean = false,
        val lastImportedBook: JSONObject? = null,
        val lastImportedGeneration: Int = 0,
        val error: String? = null,
    )

    private val _importState = MutableStateFlow(ImportState())
    val importState: StateFlow<ImportState> = _importState.asStateFlow()

    private val _plugins = MutableStateFlow<List<PluginDiscovery.DiscoveredPlugin>>(emptyList())
    internal val plugins: StateFlow<List<PluginDiscovery.DiscoveredPlugin>> = _plugins.asStateFlow()

    private val _skipSilence = MutableStateFlow(readSkipSilence())
    val skipSilence: StateFlow<Boolean> = _skipSilence.asStateFlow()

    private val _onboardingDone = MutableStateFlow(readOnboardingDone())
    val onboardingDone: StateFlow<Boolean> = _onboardingDone.asStateFlow()

    private fun readSkipSilence(): Boolean =
        app.getSharedPreferences("whisperbook_playback", Application.MODE_PRIVATE)
            .getBoolean("skip_silence", false)

    fun setSkipSilence(enabled: Boolean) {
        _skipSilence.value = enabled
        app.getSharedPreferences("whisperbook_playback", Application.MODE_PRIVATE)
            .edit()
            .putBoolean("skip_silence", enabled)
            .apply()
    }

    private fun readOnboardingDone(): Boolean =
        app.getSharedPreferences("whisperbook_ux", Application.MODE_PRIVATE)
            .getBoolean("onboarding_v2_done", false)

    fun markOnboardingDone() {
        _onboardingDone.value = true
        app.getSharedPreferences("whisperbook_ux", Application.MODE_PRIVATE)
            .edit()
            .putBoolean("onboarding_v2_done", true)
            .apply()
    }

    fun refreshPlugins() {
        appScope.launch {
            _plugins.value = runCatching { pluginDiscovery.discover() }.getOrDefault(emptyList())
        }
    }

    fun acceptPlugin(packageName: String, signingSha256: String) {
        appScope.launch {
            runCatching { pluginDiscovery.acceptPluginLicence(packageName, signingSha256) }
            _plugins.value = runCatching { pluginDiscovery.discover() }.getOrDefault(emptyList())
        }
    }

    fun revokePlugin(packageName: String) {
        appScope.launch {
            runCatching { pluginDiscovery.revokePluginAcceptance(packageName) }
            _plugins.value = runCatching { pluginDiscovery.discover() }.getOrDefault(emptyList())
        }
    }

    fun clearImportError() {
        _importState.value = _importState.value.copy(error = null)
    }

    /** Streams a document from [uri] inside [appScope] — survives Activity rotation and >20 MB books. */
    fun importFromUri(uri: Uri, language: String, route: StageRoute?) {
        if (_importState.value.importing) return
        _importState.value = _importState.value.copy(importing = true, error = null)
        app.stopService(Intent(app, PreparationService::class.java))
        appScope.launch {
            runCatching {
                    val (name, size) = queryDisplayNameAndSize(uri)
                    val type =
                        app.contentResolver.getType(uri)
                            ?: when {
                                name.endsWith(".epub", true) -> "application/epub+zip"
                                name.endsWith(".pdf", true) -> "application/pdf"
                                else -> "text/plain"
                            }
                    check(!BenchmarkSession.running) { "Wait for the benchmark to finish." }
                    composition.importUriOnWorker(name, uri, size, type, language, route)
                }
                .onSuccess { imported ->
                    File(composition.home, "playlist.json").delete()
                    File(composition.home, "preparation.json").delete()
                    _importState.value =
                        ImportState(
                            importing = false,
                            lastImportedBook = imported,
                            lastImportedGeneration = _importState.value.lastImportedGeneration + 1,
                            error = null,
                        )
                }
                .onFailure { failure ->
                    _importState.value =
                        _importState.value.copy(
                            importing = false,
                            error = failure.message ?: "Import failed. Choose a UTF-8 text, EPUB, or PDF file.",
                        )
                }
        }
    }

    fun importFromLink(address: String, language: String, route: StageRoute?, onDone: () -> Unit = {}) {
        if (_importState.value.importing) return
        _importState.value = _importState.value.copy(importing = true, error = null)
        app.stopService(Intent(app, PreparationService::class.java))
        appScope.launch {
            runCatching {
                    val captured = UrlCapture.fetch(address)
                    check(!BenchmarkSession.running) { "Wait for the benchmark to finish." }
                    composition.importOnWorker(captured.name, captured.bytes, captured.mediaType, language, route)
                }
                .onSuccess { imported ->
                    File(composition.home, "playlist.json").delete()
                    File(composition.home, "preparation.json").delete()
                    _importState.value =
                        ImportState(
                            importing = false,
                            lastImportedBook = imported,
                            lastImportedGeneration = _importState.value.lastImportedGeneration + 1,
                            error = null,
                        )
                }
                .onFailure { failure ->
                    _importState.value = _importState.value.copy(importing = false, error = failure.message)
                }
            onDone()
        }
    }

    fun importSample(language: String) {
        if (_importState.value.importing) return
        _importState.value = _importState.value.copy(importing = true, error = null)
        app.stopService(Intent(app, PreparationService::class.java))
        appScope.launch {
            runCatching {
                    check(!BenchmarkSession.running) { "Wait for the benchmark to finish." }
                    composition.importOnWorker(
                        if (language == "fr") "La fenêtre ouverte" else "The open window",
                        (if (language == "fr") MainActivity.SAMPLE_FR else MainActivity.SAMPLE_EN).toByteArray(),
                        "text/plain",
                        language,
                    )
                }
                .onSuccess { imported ->
                    File(composition.home, "playlist.json").delete()
                    File(composition.home, "preparation.json").delete()
                    _importState.value =
                        ImportState(
                            importing = false,
                            lastImportedBook = imported,
                            lastImportedGeneration = _importState.value.lastImportedGeneration + 1,
                            error = null,
                        )
                }
                .onFailure { failure ->
                    _importState.value = _importState.value.copy(importing = false, error = failure.message)
                }
        }
    }

    fun restartStory(bookId: String, route: StageRoute) {
        if (_importState.value.importing) return
        _importState.value = _importState.value.copy(importing = true, error = null)
        appScope.launch {
            runCatching {
                    val saved = composition.savedBook(bookId)
                    val snapshot = composition.artifact(saved.getJSONObject("source"))
                    check(!BenchmarkSession.running) { "Wait for the benchmark to finish." }
                    composition.importOnWorker(
                        saved.getString("name"),
                        composition.objectFile(snapshot.getJSONObject("content")).readBytes(),
                        snapshot.getString("media_type"),
                        saved.getString("language"),
                        route,
                        restartOf = bookId,
                    )
                }
                .onSuccess { imported ->
                    File(composition.home, "playlist.json").delete()
                    File(composition.home, "preparation.json").delete()
                    _importState.value =
                        ImportState(
                            importing = false,
                            lastImportedBook = imported,
                            lastImportedGeneration = _importState.value.lastImportedGeneration + 1,
                            error = null,
                        )
                }
                .onFailure { failure ->
                    _importState.value =
                        _importState.value.copy(
                            importing = false,
                            error = failure.message ?: "The story could not be started again.",
                        )
                }
        }
    }

    fun retryDocumentImport(attemptId: String) {
        if (_importState.value.importing) return
        _importState.value = _importState.value.copy(importing = true, error = null)
        appScope.launch {
            runCatching { composition.retryDocumentImport(attemptId) }
                .onSuccess { imported ->
                    File(composition.home, "playlist.json").delete()
                    File(composition.home, "preparation.json").delete()
                    _importState.value =
                        ImportState(
                            importing = false,
                            lastImportedBook = imported,
                            lastImportedGeneration = _importState.value.lastImportedGeneration + 1,
                            error = null,
                        )
                }
                .onFailure { failure ->
                    _importState.value = _importState.value.copy(importing = false, error = failure.message)
                }
        }
    }

    private fun queryDisplayNameAndSize(uri: Uri): Pair<String, Long> {
        var name = "Imported book"
        var size = 1024L * 1024L
        runCatching {
            app.contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        cursor.getString(0)?.takeIf { it.isNotBlank() }?.let { name = it }
                        if (!cursor.isNull(1)) size = cursor.getLong(1).coerceAtLeast(1L)
                    }
                }
        }
        return name to size
    }
}
