package com.niro.chat.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.niro.chat.data.canvas.CanvasAskResult
import com.niro.chat.data.canvas.CanvasDocument
import com.niro.chat.data.canvas.CanvasEditorState
import com.niro.chat.data.canvas.CanvasSaveResult
import com.niro.chat.data.canvas.CanvasStore
import com.niro.chat.data.canvas.CanvasVersion
import com.niro.chat.ui.canvas.CanvasDocumentState
import com.niro.chat.ui.canvas.CanvasReviser
import com.niro.chat.ui.canvas.CanvasRevisionState
import com.niro.chat.ui.canvas.CanvasView
import com.niro.chat.ui.canvas.canCompare
import com.niro.chat.ui.canvas.revisionFailure
import com.niro.chat.ui.canvas.revisionPrompt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface CanvasDraftTransition {
    data object Leave : CanvasDraftTransition
    data class OpenVersion(val version: Int) : CanvasDraftTransition
}

/**
 * Owns one canvas document: loading it, the editor state, and the revision call.
 *
 * Saves append through [CanvasStore]; a pending transition can proceed only after an append succeeds
 * or the user explicitly discards the draft.
 */
class CanvasViewModel(
    private val store: CanvasStore,
    private val documentId: String,
    private val reviser: CanvasReviser,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _document = MutableStateFlow<CanvasDocumentState>(CanvasDocumentState.Loading(documentId))
    val document: StateFlow<CanvasDocumentState> = _document.asStateFlow()

    private val _revision = MutableStateFlow<CanvasRevisionState>(CanvasRevisionState.Idle)
    val revision: StateFlow<CanvasRevisionState> = _revision.asStateFlow()

    private val _view = MutableStateFlow(CanvasView.DOCUMENT)
    val view: StateFlow<CanvasView> = _view.asStateFlow()

    /** A save or load refusal the screen shows under the header. Never a silent failure. */
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    private val _pendingTransition = MutableStateFlow<CanvasDraftTransition?>(null)
    val pendingTransition: StateFlow<CanvasDraftTransition?> = _pendingTransition.asStateFlow()

    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()

    init {
        viewModelScope.launch { reload() }
    }

    fun selectVersion(version: Int) {
        val editor = currentEditor() ?: return
        if (_saving.value || _pendingTransition.value != null || !editor.canSelectVersion(version)) return
        if (editor.isDirty) {
            _pendingTransition.value = CanvasDraftTransition.OpenVersion(version)
        } else {
            edit { it.selectVersion(version) }
        }
    }

    fun requestLeave(onLeave: () -> Unit) {
        if (_saving.value || _pendingTransition.value != null) return
        if (currentEditor()?.isDirty == true) {
            _pendingTransition.value = CanvasDraftTransition.Leave
        } else {
            onLeave()
        }
    }

    fun cancelTransition() {
        if (!_saving.value) _pendingTransition.value = null
    }

    fun discardAndContinue(onLeave: () -> Unit) {
        val transition = _pendingTransition.value ?: return
        if (_saving.value) return
        _notice.value = null
        edit { it.discardDraft() }
        _pendingTransition.value = null
        completeTransition(transition, onLeave)
    }

    fun saveAndContinue(onLeave: () -> Unit) {
        val transition = _pendingTransition.value ?: return
        saveDraft { saved ->
            _pendingTransition.value = null
            if (saved) completeTransition(transition, onLeave)
        }
    }

    private fun completeTransition(transition: CanvasDraftTransition, onLeave: () -> Unit) {
        when (transition) {
            CanvasDraftTransition.Leave -> onLeave()
            is CanvasDraftTransition.OpenVersion -> edit { it.selectVersion(transition.version) }
        }
    }

    fun compareWith(version: Int?) {
        edit { it.compareWith(version) }
    }

    /** Diff is only reachable with a second version; asking for it otherwise keeps Document. */
    fun showView(view: CanvasView) {
        val editor = currentEditor()
        _view.value = if (view == CanvasView.DIFF && (editor == null || !canCompare(editor))) {
            CanvasView.DOCUMENT
        } else {
            view
        }
    }

    fun toggleView() {
        showView(if (_view.value == CanvasView.DOCUMENT) CanvasView.DIFF else CanvasView.DOCUMENT)
    }

    fun changeDraft(text: String) {
        if (_saving.value || currentEditor()?.body == text) return
        _notice.value = null
        edit { it.withDraft(text) }
    }

    fun changeSelection(start: Int, end: Int) {
        if (!_saving.value) edit { it.withSelection(start, end) }
    }

    fun changeQuestion(text: String) {
        edit { it.withQuestion(text) }
    }

    fun saveVersion() {
        if (_pendingTransition.value == null && currentEditor()?.isDirty == true) saveDraft()
    }

    private fun saveDraft(onResult: (Boolean) -> Unit = {}) {
        if (_saving.value || _revision.value is CanvasRevisionState.Running) return
        val editor = currentEditor() ?: return
        _saving.value = true
        _notice.value = null
        viewModelScope.launch {
            val succeeded = try {
                when (val saved = withContext(io) { store.save(documentId, editor.body) }) {
                    is CanvasSaveResult.Saved -> {
                        _revision.value = CanvasRevisionState.Idle
                        applyAppend(saved.version)
                        true
                    }
                    is CanvasSaveResult.Refused -> {
                        _notice.value = saved.reason
                        false
                    }
                }
            } finally {
                _saving.value = false
            }
            onResult(succeeded)
        }
    }

    /**
     * Sends the targeted revision prompt built from the saved version and the live selection, then
     * appends the answer as a new version. A blank answer, a refused save or a model error all end
     * in a failed state with the reason; none of them touches the stored versions.
     */
    fun askToRevise() {
        val editor = currentEditor() ?: return
        if (_saving.value || _pendingTransition.value != null || _revision.value is CanvasRevisionState.Running) return
        val ask = editor.ask as? CanvasAskResult.Ready ?: return
        val prompt = revisionPrompt(editor, ask)
        _notice.value = null
        _revision.value = CanvasRevisionState.Running
        viewModelScope.launch {
            val revised = try {
                reviser.revise(prompt)
            } catch (cancelled: CancellationException) {
                _revision.value = CanvasRevisionState.Idle
                throw cancelled
            } catch (error: Throwable) {
                _revision.value = CanvasRevisionState.Failed(revisionFailure(error))
                return@launch
            }
            val trimmed = revised.trim()
            if (trimmed.isEmpty()) {
                _revision.value = CanvasRevisionState.Failed(revisionFailure(null))
                return@launch
            }
            when (val saved = withContext(io) { store.save(documentId, trimmed) }) {
                is CanvasSaveResult.Saved -> {
                    applyAppend(saved.version, revisionBase = editor.selectedVersion)
                    _revision.value = CanvasRevisionState.Appended(saved.version.version)
                }
                is CanvasSaveResult.Refused -> _revision.value = CanvasRevisionState.Failed(saved.reason)
            }
        }
    }

    private fun applyAppend(version: CanvasVersion, revisionBase: Int? = null) {
        edit { editor ->
            val updated = editor.document.copy(versions = editor.document.versions + version)
            if (revisionBase != null && (editor.isDirty || editor.selectedVersion != revisionBase)) {
                editor.copy(document = updated)
            } else {
                editor.saved(updated)
            }
        }
    }

    private fun currentEditor(): CanvasEditorState? = (_document.value as? CanvasDocumentState.Ready)?.editor

    private fun edit(transform: (CanvasEditorState) -> CanvasEditorState) {
        val ready = _document.value as? CanvasDocumentState.Ready ?: return
        val next = transform(ready.editor)
        if (next != ready.editor) _document.value = ready.copy(editor = next)
    }

    private suspend fun reload() {
        val document: CanvasDocument? = withContext(io) { store.document(documentId) }
        _document.value = if (document == null) {
            CanvasDocumentState.Missing(documentId)
        } else {
            CanvasDocumentState.Ready(CanvasEditorState.of(document))
        }
    }
}
