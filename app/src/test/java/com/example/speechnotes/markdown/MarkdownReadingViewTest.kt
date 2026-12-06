package com.example.speechnotes.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownReadingViewTest {
    @Test
    fun parsesCommonMarkAndGfmFormattingOffline() {
        val document = MarkdownReadingDocument.parse(
            "# Heading\n\n**bold** and *italic* and ~~removed~~\n\n> quote\n\n- item\n\n[link](https://example.com)\n\n`inline`\n\n```kotlin\nval x = 1\n```\n\n---"
        )
        assertTrue(document.html.contains("<h1>Heading</h1>"))
        assertTrue(document.html.contains("<strong>bold</strong>"))
        assertTrue(document.html.contains("<em>italic</em>"))
        assertTrue(document.html.contains("<del>removed</del>"))
        assertTrue(document.html.contains("<blockquote>"))
        assertTrue(document.html.contains("<li>item</li>"))
        assertTrue(document.html.contains("href=\"https://example.com\""))
        assertTrue(document.html.contains("<code>inline</code>"))
        assertTrue(document.html.contains("<pre><code class=\"language-kotlin\">"))
        assertTrue(document.html.contains("<hr"))
    }

    @Test
    fun togglesOnlyTaskMarkerAndPreservesAllRawFormatting() {
        val source = "## Tasks\t\r\n\r\n  *   [X]  keep   spacing\r\n- [ ] second\r\n"
        val document = MarkdownReadingDocument.parse(source)
        assertTrue(document.interactiveTaskRendering)
        assertEquals(2, document.taskMarkers.size)
        assertFalse(document.html.contains("<input"))
        assertFalse(document.html.contains("<li><\uFFFC"))
        assertEquals(2, document.html.count { it == '\uFFFC' })
        assertEquals(
            "## Tasks\t\r\n\r\n  *   [ ]  keep   spacing\r\n- [ ] second\r\n",
            document.toggleTask(source, 0),
        )
        assertEquals(
            "## Tasks\t\r\n\r\n  *   [X]  keep   spacing\r\n- [x] second\r\n",
            document.toggleTask(source, 1),
        )
        assertEquals(source.replace("[X]", "[x]"), document.toggleTask(document.toggleTask(source, 0), 0))
    }

    @Test
    fun taskLookingTextInsideFencedCodeIsNotTreatedAsInteractive() {
        val source = "- [ ] real\n\n```md\n- [ ] example\n```\n"
        val document = MarkdownReadingDocument.parse(source)
        assertTrue(document.interactiveTaskRendering)
        assertEquals(1, document.taskMarkers.size)
        assertEquals("- [x] real\n\n```md\n- [ ] example\n```\n", document.toggleTask(source, 0))
    }

    @Test
    fun taskItemsUseARealCheckboxPlaceholderWithoutListBulletTags() {
        val document = MarkdownReadingDocument.parse("- [ ] task\n- ordinary\n")
        assertTrue(document.interactiveTaskRendering)
        assertTrue(document.html.contains("<div>\uFFFC task</div>"))
        assertTrue(document.html.contains("<li>ordinary</li>"))
        assertFalse(document.html.contains("☐"))
        assertFalse(document.html.contains("☑"))
    }

    @Test
    fun nestedMixedListsKeepSourceAndTaskPositionAfterRendering() {
        val source = "1. parent\n   - [X] child\n     1. grandchild\n"
        val document = MarkdownReadingDocument.parse(source)
        assertTrue(document.interactiveTaskRendering)
        assertEquals(1, document.taskMarkers.size)
        assertTrue(document.html.contains("<div>&nbsp;&nbsp;&nbsp;&nbsp;\uFFFC child"))
        assertTrue(document.html.contains("<li>grandchild</li>"))
        assertEquals("1. parent\n   - [ ] child\n     1. grandchild\n", document.toggleTask(source, 0))
    }


    @Test
    fun ignoresTaskLookingTextInIndentedCodeAndKeepsRealTaskInteractive() {
        val source = "- [ ] real task\n\nparagraph\n\n    - [ ] code sample\n"
        val document = MarkdownReadingDocument.parse(source)
        assertTrue(document.interactiveTaskRendering)
        assertEquals(1, document.taskMarkers.size)
        assertEquals("- [x] real task\n\nparagraph\n\n    - [ ] code sample\n", document.toggleTask(source, 0))
    }

}
