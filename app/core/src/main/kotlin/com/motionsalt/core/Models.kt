package com.motionsalt.core

data class ModelInfo(
    val id: String,
    val name: String,
    val description: String = "",
)

data class ChatSummary(
    val id: String,
    val title: String,
    val createdSec: Long,
    val updatedSec: Long,
    val model: String = "",
    val shard: Int = 1,
)

data class ProjectFileEntry(
    val path: String,
    val sizeBytes: Long,
)

enum class ConnectionPhase {
    Disconnected,
    OpeningColab,
    ConnectingBackend,
    RestoringAuth,
    NeedsAntigravitySignIn,
    Ready,
    Error,
}
