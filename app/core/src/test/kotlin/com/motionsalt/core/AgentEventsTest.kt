package com.motionsalt.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentEventsTest {
    @Test
    fun parsesAndReducesAllCardTypes() {
        val raw = listOf(
            """{"t":"user","text":"Fix bug","attachments":["log.txt"]}""",
            """{"t":"thought","text":"Checking "}""",
            """{"t":"thought","text":"repo."}""",
            """{"t":"plan","entries":[{"content":"Run tests","status":"in_progress"}]}""",
            """{"t":"tool","id":"tc1","kind":"execute","title":"Run pytest","status":"pending","command":"pytest -q","cwd":"/content/work"}""",
            """{"t":"permission","id":"p1","tool_id":"tc1","title":"Allow running pytest?","options":[{"id":"allow","name":"Allow once","kind":"allow_once"}]}""",
            """{"t":"permission_result","id":"p1","option":"allow","name":"Allow once"}""",
            """{"t":"tool_update","id":"tc1","status":"completed","output":"2 passed","exit_code":0}""",
            """{"t":"tool","id":"tc2","kind":"edit","title":"Edit app.py","status":"completed","files":[{"path":"app.py","diff":"@@ -1 +1 @@\n-old\n+new","added":1,"removed":1,"new_file":false}]}""",
            """{"t":"text","text":"All "}""",
            """{"t":"text","text":"fixed."}""",
            """{"t":"error","text":"Transient warning"}""",
        )
        val events = raw.mapNotNull { AgentEventParser.parse(it) }
        val timeline = TimelineReducer.fromEvents(events)

        assertEquals(8, timeline.size)
        assertTrue(timeline[0] is TimelineItem.UserBubble)
        assertEquals("Checking repo.", (timeline[1] as TimelineItem.ThoughtBlock).text)
        assertTrue(timeline[2] is TimelineItem.PlanCard)
        val exec = timeline[3] as TimelineItem.ToolCard
        assertEquals("completed", exec.status)
        assertEquals(0, exec.exitCode)
        assertEquals("2 passed", exec.output)
        val perm = timeline[4] as TimelineItem.PermissionCard
        assertEquals("Allow once", perm.resolvedOptionName)
        val edit = timeline[5] as TimelineItem.ToolCard
        assertEquals(1, edit.files.size)
        assertEquals("app.py", edit.files[0].path)
        assertEquals("All fixed.", (timeline[6] as TimelineItem.AssistantBubble).text)
        assertEquals("Transient warning", (timeline[7] as TimelineItem.ErrorBanner).text)
    }

    @Test
    fun redactsSensitiveTokens() {
        val raw = "token=github_pat_11CEY3ZJY0123456789 Bearer mysecrettoken99 MSA1.abcdef1234567890"
        val clean = Redaction.redact(raw)
        assertFalse(clean.contains("11CEY3ZJY"))
        assertFalse(clean.contains("mysecrettoken99"))
        assertFalse(clean.contains("abcdef1234567890"))
    }
}
