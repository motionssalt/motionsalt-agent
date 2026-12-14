package com.motionsalt.core

import org.json.JSONArray
import org.json.JSONObject

data class PlanEntry(
    val content: String,
    val status: String,
)

data class DiffFile(
    val path: String,
    val diff: String,
    val added: Int,
    val removed: Int,
    val newFile: Boolean = false,
)

data class PermissionOption(
    val id: String,
    val name: String,
    val kind: String,
)

sealed interface AgentEvent {
    data class UserMessage(val text: String, val attachments: List<String> = emptyList()) : AgentEvent
    data class AssistantText(val text: String) : AgentEvent
    data class ThoughtText(val text: String) : AgentEvent
    data class PlanUpdate(val entries: List<PlanEntry>) : AgentEvent
    data class ToolCall(
        val id: String,
        val kind: String,
        val title: String,
        val status: String,
        val command: String? = null,
        val cwd: String? = null,
        val input: String? = null,
        val output: String? = null,
        val files: List<DiffFile> = emptyList(),
        val paths: List<String> = emptyList(),
        val exitCode: Int? = null,
    ) : AgentEvent

    data class ToolUpdate(
        val id: String,
        val status: String? = null,
        val title: String? = null,
        val output: String? = null,
        val files: List<DiffFile>? = null,
        val exitCode: Int? = null,
    ) : AgentEvent

    data class PermissionRequest(
        val id: String,
        val toolId: String,
        val title: String,
        val options: List<PermissionOption>,
    ) : AgentEvent

    data class PermissionResult(
        val id: String,
        val option: String,
        val name: String,
    ) : AgentEvent

    data class ErrorEvent(val text: String) : AgentEvent
    data class TurnEnd(val reason: String) : AgentEvent
    data class SaveStatus(val saved: Boolean, val detail: String = "") : AgentEvent
}

object AgentEventParser {
    fun parse(jsonText: String): AgentEvent? {
        val obj = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        return parseObject(obj)
    }

    fun parseObject(obj: JSONObject): AgentEvent? {
        return when (obj.optString("t")) {
            "user" -> {
                val atts = obj.optJSONArray("attachments").toStringList()
                AgentEvent.UserMessage(obj.optString("text"), atts)
            }
            "text" -> AgentEvent.AssistantText(obj.optString("text"))
            "thought" -> AgentEvent.ThoughtText(obj.optString("text"))
            "plan" -> {
                val arr = obj.optJSONArray("entries") ?: JSONArray()
                val entries = (0 until arr.length()).mapNotNull { i ->
                    arr.optJSONObject(i)?.let {
                        PlanEntry(it.optString("content"), it.optString("status", "pending"))
                    }
                }
                AgentEvent.PlanUpdate(entries)
            }
            "tool" -> AgentEvent.ToolCall(
                id = obj.optString("id"),
                kind = obj.optString("kind", "other"),
                title = obj.optString("title", "Tool"),
                status = obj.optString("status", "pending"),
                command = obj.optString("command").takeIf { it.isNotEmpty() },
                cwd = obj.optString("cwd").takeIf { it.isNotEmpty() },
                input = obj.optString("input").takeIf { it.isNotEmpty() },
                output = obj.optString("output").takeIf { it.isNotEmpty() },
                files = parseFiles(obj.optJSONArray("files")),
                paths = obj.optJSONArray("paths").toStringList(),
                exitCode = if (obj.has("exit_code") && !obj.isNull("exit_code")) obj.optInt("exit_code") else null,
            )
            "tool_update" -> AgentEvent.ToolUpdate(
                id = obj.optString("id"),
                status = obj.optString("status").takeIf { it.isNotEmpty() },
                title = obj.optString("title").takeIf { it.isNotEmpty() },
                output = obj.optString("output").takeIf { it.isNotEmpty() },
                files = if (obj.has("files")) parseFiles(obj.optJSONArray("files")) else null,
                exitCode = if (obj.has("exit_code") && !obj.isNull("exit_code")) obj.optInt("exit_code") else null,
            )
            "permission" -> {
                val arr = obj.optJSONArray("options") ?: JSONArray()
                val options = (0 until arr.length()).mapNotNull { i ->
                    arr.optJSONObject(i)?.let {
                        PermissionOption(
                            id = it.optString("id"),
                            name = it.optString("name", it.optString("id")),
                            kind = it.optString("kind", ""),
                        )
                    }
                }
                AgentEvent.PermissionRequest(
                    id = obj.optString("id"),
                    toolId = obj.optString("tool_id"),
                    title = obj.optString("title", "Permission needed"),
                    options = options,
                )
            }
            "permission_result" -> AgentEvent.PermissionResult(
                id = obj.optString("id"),
                option = obj.optString("option"),
                name = obj.optString("name"),
            )
            "error" -> AgentEvent.ErrorEvent(obj.optString("text", "Unknown error"))
            "turn_end" -> AgentEvent.TurnEnd(obj.optString("reason", "completed"))
            "save_status" -> AgentEvent.SaveStatus(obj.optBoolean("saved", false), obj.optString("detail"))
            else -> null
        }
    }

    private fun parseFiles(arr: JSONArray?): List<DiffFile> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let {
                DiffFile(
                    path = it.optString("path"),
                    diff = it.optString("diff"),
                    added = it.optInt("added", 0),
                    removed = it.optInt("removed", 0),
                    newFile = it.optBoolean("new_file", false),
                )
            }
        }
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { optString(it).takeIf { s -> s.isNotEmpty() } }
    }
}

sealed interface TimelineItem {
    val key: String

    data class UserBubble(
        override val key: String,
        val text: String,
        val attachments: List<String> = emptyList(),
    ) : TimelineItem

    data class AssistantBubble(
        override val key: String,
        val text: String,
    ) : TimelineItem

    data class ThoughtBlock(
        override val key: String,
        val text: String,
    ) : TimelineItem

    data class PlanCard(
        override val key: String,
        val entries: List<PlanEntry>,
    ) : TimelineItem

    data class ToolCard(
        override val key: String,
        val id: String,
        val kind: String,
        val title: String,
        val status: String,
        val command: String? = null,
        val cwd: String? = null,
        val input: String? = null,
        val output: String? = null,
        val files: List<DiffFile> = emptyList(),
        val paths: List<String> = emptyList(),
        val exitCode: Int? = null,
    ) : TimelineItem

    data class PermissionCard(
        override val key: String,
        val id: String,
        val toolId: String,
        val title: String,
        val options: List<PermissionOption>,
        val resolvedOptionName: String? = null,
    ) : TimelineItem

    data class ErrorBanner(
        override val key: String,
        val text: String,
    ) : TimelineItem
}

object TimelineReducer {
    fun reduce(existing: List<TimelineItem>, event: AgentEvent): List<TimelineItem> {
        val list = existing.toMutableList()
        when (event) {
            is AgentEvent.UserMessage -> {
                list += TimelineItem.UserBubble("u_${list.size}", event.text, event.attachments)
            }
            is AgentEvent.AssistantText -> {
                val last = list.lastOrNull()
                if (last is TimelineItem.AssistantBubble) {
                    list[list.lastIndex] = last.copy(text = last.text + event.text)
                } else {
                    list += TimelineItem.AssistantBubble("a_${list.size}", event.text)
                }
            }
            is AgentEvent.ThoughtText -> {
                val last = list.lastOrNull()
                if (last is TimelineItem.ThoughtBlock) {
                    list[list.lastIndex] = last.copy(text = last.text + event.text)
                } else {
                    list += TimelineItem.ThoughtBlock("th_${list.size}", event.text)
                }
            }
            is AgentEvent.PlanUpdate -> {
                val idx = list.indexOfLast { it is TimelineItem.PlanCard }
                val card = TimelineItem.PlanCard("plan_${if (idx >= 0) idx else list.size}", event.entries)
                if (idx >= 0 && list.lastIndex - idx <= 2) {
                    list[idx] = card
                } else {
                    list += card
                }
            }
            is AgentEvent.ToolCall -> {
                val idx = list.indexOfFirst { it is TimelineItem.ToolCard && it.id == event.id }
                val card = TimelineItem.ToolCard(
                    key = "tool_${event.id.ifBlank { list.size.toString() }}",
                    id = event.id,
                    kind = event.kind,
                    title = event.title,
                    status = event.status,
                    command = event.command,
                    cwd = event.cwd,
                    input = event.input,
                    output = event.output,
                    files = event.files,
                    paths = event.paths,
                    exitCode = event.exitCode,
                )
                if (idx >= 0) list[idx] = card else list += card
            }
            is AgentEvent.ToolUpdate -> {
                val idx = list.indexOfFirst { it is TimelineItem.ToolCard && it.id == event.id }
                if (idx >= 0) {
                    val cur = list[idx] as TimelineItem.ToolCard
                    list[idx] = cur.copy(
                        status = event.status ?: cur.status,
                        title = event.title ?: cur.title,
                        output = event.output ?: cur.output,
                        files = event.files ?: cur.files,
                        exitCode = event.exitCode ?: cur.exitCode,
                    )
                }
            }
            is AgentEvent.PermissionRequest -> {
                list += TimelineItem.PermissionCard(
                    key = "perm_${event.id}",
                    id = event.id,
                    toolId = event.toolId,
                    title = event.title,
                    options = event.options,
                )
            }
            is AgentEvent.PermissionResult -> {
                val idx = list.indexOfFirst { it is TimelineItem.PermissionCard && it.id == event.id }
                if (idx >= 0) {
                    val cur = list[idx] as TimelineItem.PermissionCard
                    list[idx] = cur.copy(resolvedOptionName = event.name.ifBlank { event.option })
                }
            }
            is AgentEvent.ErrorEvent -> {
                list += TimelineItem.ErrorBanner("err_${list.size}", event.text)
            }
            is AgentEvent.TurnEnd, is AgentEvent.SaveStatus -> Unit
        }
        return list
    }

    fun fromEvents(events: List<AgentEvent>): List<TimelineItem> {
        var acc: List<TimelineItem> = emptyList()
        for (ev in events) acc = reduce(acc, ev)
        return acc
    }
}
