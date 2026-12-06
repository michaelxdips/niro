package com.niro.chat.viewmodel

/** One pending tool call the user has to approve or refuse before it runs. */
data class ToolConfirmation(
    val callId: String,
    val toolName: String,
    val argumentsJson: String,
)
