// GlossaryFormat.kt
// how a dictionary meaning is stored and read back: Yomitan's structured content (html-like nodes) is boiled down at import to a few kinds of
// paragraph, so the popup can style them (meanings, part of speech chips, example sentences, notes) without keeping whole node trees around

package com.mochyy.mochymusic.dictionary

/**
 * One stored meaning is paragraphs separated by '\n', each starting with its kind:
 * [Gloss] the meaning itself, [Body] any other text, [ExampleJa]/[ExampleEn] an example sentence and its translation,
 * [Note] a cross reference or remark, [Tags] part of speech labels separated by [TagSeparator].
 * Inside the text, [EmphasisStart]…[EmphasisEnd] marks a keyword and [ReadingStart]…[ReadingEnd] a ruby reading after its base.
 */
object GlossaryFormat {
    const val Gloss = 'g'
    const val Body = 'b'
    const val ExampleJa = 'j'
    const val ExampleEn = 'e'
    const val Note = 'n'
    const val Tags = 't'

    const val TagSeparator = '\u001E'
    const val EmphasisStart = '\u0002'
    const val EmphasisEnd = '\u0003'
    const val ReadingStart = '\u0004'
    const val ReadingEnd = '\u0005'

    data class Paragraph(val kind: Char, val text: String)

    /** a structured content node as read from the dictionary, before it's flattened */
    sealed interface Node {
        data class Text(val text: String) : Node
        data class Element(
            val tag: String?,
            /** the node's data-content, what Jitendex and others use to say what a node is (sense, glossary, example-sentence…) */
            val role: String?,
            /** its data-class, "tag" on part of speech labels */
            val cls: String?,
            /** the list marker from its style, ① on a numbered sense */
            val marker: String?,
            val children: List<Node>,
        ) : Node
    }

    fun plain(text: String): String = Gloss + text.replace('\n', ' ').trim()

    // the attribution line (JMdict | Tatoeba) and the table of other spellings are left out, they're noise in a small popup
    private val HiddenRoles = setOf("attribution", "attribution-footnote", "forms", "forms-label")
    private val ChipRoles = setOf("part-of-speech-info", "misc-info", "field-info", "dialect-info")
    private val NoteRoles = setOf("xref", "sense-note", "info-gloss", "lang-source", "antonym", "extra-info")
    private val BlockTags = setOf("div", "p", "li", "ol", "ul", "table", "tr", "details", "summary", "th", "td")

    fun flatten(root: Node): String {
        val out = Builder()
        walk(root, Body, out)
        out.close()
        return out.result()
    }

    private class Builder {
        private val out = StringBuilder()
        private val current = StringBuilder()
        var kind: Char? = null
            private set
        var pendingMarker: String? = null

        fun text(s: String, k: Char) {
            if (s.isEmpty()) return
            if (kind != k) {
                close()
                kind = k
            }
            if (current.isEmpty()) {
                pendingMarker?.let { current.append(it).append(' ') }
                pendingMarker = null
            }
            current.append(s.replace('\n', ' '))
        }

        // meanings in one glossary list read as one line, split by semicolons
        fun nextGloss() {
            if (kind == Gloss && current.isNotBlank()) current.append("; ")
        }

        fun chip(label: String) {
            if (label.isBlank()) return
            if (kind == Tags) {
                current.append(TagSeparator).append(label.trim())
            } else {
                close()
                kind = Tags
                current.append(label.trim())
            }
        }

        fun close() {
            val k = kind
            val text = current.toString().trim().removeSuffix(";").trim()
            if (k != null && text.isNotEmpty() && text.any { it.isLetterOrDigit() }) {
                if (out.isNotEmpty()) out.append('\n')
                out.append(k).append(text)
            }
            current.setLength(0)
            kind = null
        }

        fun result(): String = out.toString()
    }

    private fun walk(node: Node, k: Char, b: Builder) {
        when (node) {
            is Node.Text -> b.text(node.text, k)
            is Node.Element -> {
                if (node.tag == "rt" || node.tag == "rp" || node.tag == "img" || node.role in HiddenRoles) return
                if (node.cls == "tag" || node.role in ChipRoles) {
                    b.chip(textOf(node))
                    return
                }
                if (node.tag == "ruby") {
                    // its content is usually a list ["三", {rt}], which arrives wrapped in a tagless node
                    val parts = node.children.flatMap(::unwrapped)
                    val base = parts.filterNot { it is Node.Element && (it.tag == "rt" || it.tag == "rp") }.joinToString("") { textOf(it) }
                    val reading = parts.filter { it is Node.Element && it.tag == "rt" }.joinToString("") { textOf(it, keepReadings = true) }
                    b.text(base, k)
                    if (reading.isNotBlank()) b.text("$ReadingStart$reading$ReadingEnd", k)
                    return
                }
                if (node.tag == "br") {
                    b.close()
                    return
                }
                val inner = when {
                    node.role == "example-sentence-a" -> ExampleJa
                    node.role == "example-sentence-b" -> ExampleEn
                    node.role == "glossary" || node.role == "redirect-glossary" -> Gloss
                    node.role == "xref-glossary" -> Note
                    node.role in NoteRoles -> Note
                    else -> k
                }
                node.marker?.let { b.pendingMarker = it }
                if (node.tag == "li" && inner == Gloss) {
                    b.nextGloss()
                    node.children.forEach { walk(it, inner, b) }
                    return
                }
                val block = node.tag in BlockTags
                if (block) b.close()
                val emphasis = node.role == "example-keyword" || node.role == "reference-label"
                if (emphasis) b.text(EmphasisStart.toString(), inner)
                node.children.forEach { walk(it, inner, b) }
                if (emphasis) {
                    b.text(EmphasisEnd.toString(), inner)
                    // "See also" runs straight into the word it points at without this
                    if (node.role == "reference-label") b.text(" ", inner)
                }
                if (block) b.close()
            }
        }
    }

    private fun unwrapped(node: Node): List<Node> =
        if (node is Node.Element && node.tag == null && node.role == null) node.children.flatMap(::unwrapped) else listOf(node)

    private fun textOf(node: Node, keepReadings: Boolean = false): String = when (node) {
        is Node.Text -> node.text
        is Node.Element -> if (!keepReadings && (node.tag == "rt" || node.tag == "rp")) "" else node.children.joinToString("") { textOf(it, keepReadings) }
    }

    /** a stored meaning back into its paragraphs; text from before kinds were stored counts as one meaning */
    fun parse(stored: String): List<Paragraph> = stored.split('\n').mapNotNull { line ->
        if (line.isEmpty()) return@mapNotNull null
        val kind = line[0]
        if (kind in "gbjent") Paragraph(kind, line.substring(1)) else Paragraph(Gloss, line)
    }
}
