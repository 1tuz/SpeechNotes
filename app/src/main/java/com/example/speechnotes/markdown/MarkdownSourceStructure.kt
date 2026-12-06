package com.example.speechnotes.markdown

import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Node
import org.commonmark.parser.IncludeSourceSpans
import org.commonmark.parser.Parser

/** Shared parser-backed source map used to keep structural edits away from code blocks. */
internal object MarkdownSourceStructure {
    private val parser = Parser.builder()
        .includeSourceSpans(IncludeSourceSpans.BLOCKS)
        .build()

    fun codeBlockLines(source: String): BooleanArray {
        val lines = source.split('\n')
        val codeLines = BooleanArray(lines.size)
        val document = parser.parse(source)

        fun visit(node: Node) {
            if (node is FencedCodeBlock || node is IndentedCodeBlock) {
                val lineIndices = node.sourceSpans.map { it.lineIndex }
                if (lineIndices.isNotEmpty()) {
                    for (line in lineIndices.min()..lineIndices.max()) {
                        if (line in codeLines.indices) codeLines[line] = true
                    }
                }
            }
            var child = node.firstChild
            while (child != null) {
                visit(child)
                child = child.next
            }
        }

        visit(document)
        return codeLines
    }
}
