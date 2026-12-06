package com.niro.chat.ui.canvas

import com.niro.chat.data.canvas.CanvasSaveResult
import com.niro.chat.data.canvas.CanvasStore

sealed interface CanvasCreateResult {
    data class Created(val documentId: String) : CanvasCreateResult
    data class Refused(val reason: String) : CanvasCreateResult
}

fun createCanvasDocument(store: CanvasStore, requestedId: String): CanvasCreateResult = synchronized(store) {
    val documentId = requestedId.trim()
    if (store.versions(documentId).isNotEmpty()) {
        return@synchronized CanvasCreateResult.Refused("A canvas with this name already exists.")
    }
    when (val result = store.save(documentId, "")) {
        is CanvasSaveResult.Saved -> CanvasCreateResult.Created(result.version.documentId)
        is CanvasSaveResult.Refused -> CanvasCreateResult.Refused(result.reason)
    }
}
