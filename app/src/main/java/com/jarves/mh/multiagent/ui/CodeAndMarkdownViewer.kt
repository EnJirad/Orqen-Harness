package com.jarves.mh.multiagent.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.Circle
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun detectFileLanguageBadge(fileName: String): String {
    val lower = fileName.lowercase()
    return when {
        lower.endsWith(".kt") || lower.endsWith(".kts") -> "KOTLIN"
        lower.endsWith(".java") -> "JAVA"
        lower.endsWith(".py") -> "PYTHON"
        lower.endsWith(".ts") || lower.endsWith(".tsx") -> "TYPESCRIPT"
        lower.endsWith(".js") || lower.endsWith(".jsx") || lower.endsWith(".mjs") -> "JAVASCRIPT"
        lower.endsWith(".html") || lower.endsWith(".htm") -> "HTML"
        lower.endsWith(".css") || lower.endsWith(".scss") -> "CSS"
        lower.endsWith(".json") -> "JSON"
        lower.endsWith(".xml") -> "XML"
        lower.endsWith(".md") || lower.endsWith(".markdown") -> "MARKDOWN"
        lower.endsWith(".sh") || lower.endsWith(".bash") -> "SHELL"
        lower.endsWith(".gradle") -> "GRADLE"
        lower.endsWith(".yml") || lower.endsWith(".yaml") -> "YAML"
        lower.endsWith(".sql") -> "SQL"
        lower.endsWith(".c") || lower.endsWith(".h") -> "C"
        lower.endsWith(".cpp") || lower.endsWith(".hpp") -> "C++"
        lower.endsWith(".go") -> "GO"
        lower.endsWith(".rs") -> "RUST"
        lower.endsWith(".properties") || lower.endsWith(".toml") -> "CONFIG"
        else -> "TEXT"
    }
}

fun isMarkdownFileName(fileName: String): Boolean {
    val lower = fileName.lowercase()
    return lower.endsWith(".md") || lower.endsWith(".markdown") || lower.endsWith(".mdx")
}

private val EXTENSIONLESS_DOC_NAMES = setOf(
    "readme", "changelog", "license", "licence", "contributing", "notes", "todo", "install", "authors", "notice",
)

/**
 * True when a file is really a document even though its name does not say so. README,
 * CHANGELOG and LICENSE have no extension, so they used to open as flat grey text where
 * every `#`, `*` and backtick stayed visible and unreadable.
 */
fun looksLikeMarkdownContent(fileName: String, text: String): Boolean {
    if (text.isBlank()) return false
    val base = fileName.substringAfterLast('/').substringBeforeLast('.').lowercase()
    if (base in EXTENSIONLESS_DOC_NAMES) return true
    var score = 0
    for (line in text.lineSequence().take(120)) {
        val t = line.trimStart()
        score += when {
            t.startsWith("```") -> 3
            t.startsWith("## ") || t.startsWith("### ") -> 3
            t.startsWith("# ") -> 2
            t.startsWith("- ") || t.startsWith("* ") || t.startsWith("+ ") -> 1
            t.startsWith("| ") && t.endsWith("|") -> 1
            t.startsWith("> ") -> 1
            t.contains("**") -> 1
            else -> 0
        }
        if (score >= 4) return true
    }
    return false
}

private val CODE_BG = Color(0xFF0A0F1C)
private val CODE_GUTTER_BG = Color(0xFF0D1426)
private val CODE_TEXT = Color(0xFFE2E8F0)
private val CODE_KEYWORD = Color(0xFFC084FC)
private val CODE_STRING = Color(0xFF34D399)
private val CODE_COMMENT = Color(0xFF64748B)
private val CODE_NUMBER = Color(0xFFFBBF24)
private val CODE_TAG_ANNO = Color(0xFF38BDF8)
private val CODE_TYPE = Color(0xFF60A5FA)

private val COMMON_KEYWORDS = setOf(
    "package", "import", "class", "interface", "object", "fun", "val", "var", "return", "if", "else",
    "when", "for", "while", "do", "try", "catch", "finally", "throw", "private", "public", "protected",
    "internal", "override", "open", "abstract", "sealed", "data", "enum", "companion", "suspend",
    "inline", "lateinit", "by", "true", "false", "null", "this", "super", "in", "is", "as",
    "def", "from", "elif", "pass", "break", "continue", "lambda", "with", "yield", "async", "await",
    "None", "True", "False", "and", "or", "not", "self",
    "function", "const", "let", "export", "default", "new", "typeof", "void", "switch", "case",
    "static", "final", "extends", "implements", "throws", "boolean", "int", "long", "float", "double",
    "select", "where", "insert", "update", "delete", "create", "table", "into", "values",
)

/** Languages where `#` starts a comment. Everywhere else `#` must stay ordinary text. */
private val HASH_COMMENT_LANGS = setOf(
    "PYTHON", "SHELL", "YAML", "CONFIG", "INI", "TOML", "PROPERTIES", "MARKDOWN", "RUBY", "PERL", "R", "DOCKERFILE", "MAKEFILE",
)
private const val SHARED_TOKENS =
    """"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|@[A-Za-z_][A-Za-z0-9_]*|</?[A-Za-z_][A-Za-z0-9_.:-]*|\b\d+(?:\.\d+)?[fFlL]?\b|\b[A-Z][A-Za-z0-9_]*\b|\b[a-z_][A-Za-z0-9_]*\b"""
// Two cached tokenizers: pulling `#` out of the non-hash languages stops a single `#`
// (a CSS colour, a Kotlin char literal) from swallowing the rest of the line.
private val HASH_TOKEN_REGEX = Regex("""(//.*$|#.*$|/\*.*?\*/|$SHARED_TOKENS)""")
private val SLASH_TOKEN_REGEX = Regex("""(//.*$|/\*.*?\*/|$SHARED_TOKENS)""")

/** Lines longer than this are shown unstyled; tokenizing them costs far more than it helps. */
private const val MAX_HIGHLIGHT_LINE_CHARS = 4_000

private fun highlightCodeLine(line: String, lang: String): AnnotatedString = buildAnnotatedString {
    if (line.isEmpty()) return@buildAnnotatedString
    // Minified/generated files can contain single lines of tens of thousands of characters.
    // Running the tokenizer on those is pure main-thread-adjacent CPU with no readability gain,
    // so long lines are rendered as plain text.
    if (line.length > MAX_HIGHLIGHT_LINE_CHARS) {
        withStyle(SpanStyle(color = CODE_TEXT)) { append(line) }
        return@buildAnnotatedString
    }
    var cursor = 0
    val isHashCommentLang = lang in HASH_COMMENT_LANGS
    val tokenizer = if (isHashCommentLang) HASH_TOKEN_REGEX else SLASH_TOKEN_REGEX
    for (m in tokenizer.findAll(line)) {
        val start = m.range.first
        val end = m.range.last + 1
        if (start > cursor) {
            withStyle(SpanStyle(color = CODE_TEXT)) { append(line.substring(cursor, start)) }
        }
        val tok = m.value
        val style = when {
            tok.startsWith("//") || tok.startsWith("/*") || (isHashCommentLang && tok.startsWith("#")) ->
                SpanStyle(color = CODE_COMMENT, fontStyle = FontStyle.Italic)
            tok.startsWith("\"") || tok.startsWith("'") -> {
                val after = line.substring(end).trimStart()
                if (lang == "JSON" && after.startsWith(":")) {
                    SpanStyle(color = CODE_TAG_ANNO, fontWeight = FontWeight.Medium)
                } else {
                    SpanStyle(color = CODE_STRING)
                }
            }
            tok.startsWith("@") || tok.startsWith("<") ->
                SpanStyle(color = CODE_TAG_ANNO, fontWeight = FontWeight.Medium)
            tok[0].isDigit() ->
                SpanStyle(color = CODE_NUMBER)
            tok in COMMON_KEYWORDS ->
                SpanStyle(color = CODE_KEYWORD, fontWeight = FontWeight.SemiBold)
            tok[0].isUpperCase() ->
                SpanStyle(color = CODE_TYPE)
            else ->
                SpanStyle(color = CODE_TEXT)
        }
        withStyle(style) { append(tok) }
        cursor = end
    }
    if (cursor < line.length) {
        withStyle(SpanStyle(color = CODE_TEXT)) { append(line.substring(cursor)) }
    }
}

private data class HighlightedCodeState(
    val lines: List<AnnotatedString> = emptyList(),
    val totalLines: Int = 0,
    val wasTruncated: Boolean = false,
)

@Composable
fun SyntaxHighlightedCodeView(
    code: String,
    fileName: String,
    modifier: Modifier = Modifier,
    targetLine: Int? = null,
) {
    val lang = remember(fileName) { detectFileLanguageBadge(fileName) }
    val codeState by produceState(
        initialValue = HighlightedCodeState(),
        key1 = code,
        key2 = lang,
    ) {
        value = withContext(Dispatchers.IO) {
            val bounded = UiDisplaySafety.boundCodeLines(
                code = code,
                maxDisplayLines = UiDisplaySafety.DEFAULT_MAX_CODE_DISPLAY_LINES,
            )
            val maxHighlight = minOf(bounded.lines.size, 1500)
            val annotated = List(bounded.lines.size) { idx ->
                val ln = bounded.lines[idx]
                if (idx < maxHighlight) highlightCodeLine(ln, lang)
                else AnnotatedString(ln, SpanStyle(color = CODE_TEXT))
            }
            HighlightedCodeState(
                lines = annotated,
                totalLines = bounded.totalLines,
                wasTruncated = bounded.wasTruncated,
            )
        }
    }
    val highlightedLines = codeState.lines

    val hScroll = rememberScrollState()
    val vListState = rememberLazyListState()
    // Jump to the requested line once the lines are highlighted (file viewer "open at line N").
    val jumpLine = targetLine?.minus(1)?.coerceAtLeast(0)
    LaunchedEffect(jumpLine, highlightedLines.size) {
        if (jumpLine != null && jumpLine < highlightedLines.size) {
            vListState.scrollToItem(jumpLine)
        }
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = CODE_BG,
        border = BorderStroke(1.dp, Color(0xFF1E293B)),
        modifier = modifier,
    ) {
        Column(Modifier.fillMaxSize()) {
            // Subtle language & line count header strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CODE_GUTTER_BG)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color(0xFF1E293B),
                ) {
                    Text(
                        text = lang,
                        color = CODE_TAG_ANNO,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
                Text(
                    text = if (codeState.wasTruncated) {
                        "${codeState.totalLines} บรรทัด (แสดง ${highlightedLines.size} บรรทัดแรก)"
                    } else {
                        "${codeState.totalLines} บรรทัด"
                    },
                    color = Color(0xFF94A3B8),
                    fontSize = 10.sp,
                )
            }
            HorizontalDivider(color = Color(0xFF1E293B))
            SelectionContainer(modifier = Modifier.fillMaxSize()) {
                LazyColumn(
                    state = vListState,
                    modifier = Modifier
                        .fillMaxSize()
                        .horizontalScroll(hScroll),
                    contentPadding = PaddingValues(vertical = 8.dp),
                ) {
                    itemsIndexed(highlightedLines, key = { index, _ -> "ln-$index" }) { idx, annotated ->
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 1.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Text(
                                text = (idx + 1).toString().padStart(4, ' '),
                                color = Color(0xFF475569),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 17.sp,
                                modifier = Modifier.padding(end = 10.dp),
                            )
                            Text(
                                text = annotated,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                softWrap = false,
                                modifier = if (jumpLine != null && idx == jumpLine) {
                                    Modifier.background(Color(0xFFF97316).copy(alpha = 0.22f))
                                } else {
                                    Modifier
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

private sealed class MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock()
    data class Bullet(val prefix: String, val text: String, val marker: ListMarker = ListMarker.NONE) : MdBlock()
    data class Quote(val text: String) : MdBlock()
    data class CodeBlock(val lang: String, val code: String) : MdBlock()
    data class Paragraph(val text: String) : MdBlock()
    data object Divider : MdBlock()
}

/** Checkbox state a bullet carries; rendered as a Material icon instead of an emoji glyph. */
private enum class ListMarker { NONE, UNCHECKED, CHECKED }

private fun parseMarkdownBlocks(raw: String): List<MdBlock> {
    val blocks = mutableListOf<MdBlock>()
    val lines = raw.replace("\r\n", "\n").split('\n')
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()
        when {
            trimmed.isEmpty() -> i++
            trimmed.startsWith("```") -> {
                val lang = trimmed.removePrefix("```").trim().uppercase().ifBlank { "CODE" }
                val sb = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(lines[i])
                    i++
                }
                if (i < lines.size) i++
                blocks += MdBlock.CodeBlock(lang, sb.toString())
            }
            trimmed == "---" || trimmed == "***" || trimmed == "___" -> {
                blocks += MdBlock.Divider
                i++
            }
            trimmed.startsWith("###### ") -> {
                blocks += MdBlock.Heading(6, trimmed.removePrefix("###### ").trim())
                i++
            }
            trimmed.startsWith("##### ") -> {
                blocks += MdBlock.Heading(5, trimmed.removePrefix("##### ").trim())
                i++
            }
            trimmed.startsWith("#### ") -> {
                blocks += MdBlock.Heading(4, trimmed.removePrefix("#### ").trim())
                i++
            }
            trimmed.startsWith("### ") -> {
                blocks += MdBlock.Heading(3, trimmed.removePrefix("### ").trim())
                i++
            }
            trimmed.startsWith("## ") -> {
                blocks += MdBlock.Heading(2, trimmed.removePrefix("## ").trim())
                i++
            }
            trimmed.startsWith("# ") -> {
                blocks += MdBlock.Heading(1, trimmed.removePrefix("# ").trim())
                i++
            }
            trimmed.startsWith("> ") -> {
                blocks += MdBlock.Quote(trimmed.removePrefix("> ").trim())
                i++
            }
            BULLET_REGEX.matches(trimmed) -> {
                val body = trimmed.drop(2).trim()
                val marker = when {
                    body.startsWith("[ ] ") -> ListMarker.UNCHECKED
                    body.startsWith("[x] ", ignoreCase = true) -> ListMarker.CHECKED
                    else -> ListMarker.NONE
                }
                val clean = if (marker != ListMarker.NONE) body.substring(4).trim() else body
                blocks += MdBlock.Bullet("", clean, marker)
                i++
            }
            NUMBERED_REGEX.matches(trimmed) -> {
                val dotIdx = trimmed.indexOf('.')
                val numPrefix = trimmed.substring(0, dotIdx + 1)
                val body = trimmed.substring(dotIdx + 1).trim()
                blocks += MdBlock.Bullet(numPrefix, body)
                i++
            }
            else -> {
                // Merge consecutive plain lines into one paragraph: one block per source line
                // turned wrapped prose into a stack of separate paragraphs.
                val sb = StringBuilder(trimmed)
                i++
                while (i < lines.size) {
                    val next = lines[i].trim()
                    if (next.isEmpty() ||
                        next.startsWith("#") ||
                        next.startsWith("```") ||
                        next.startsWith("> ") ||
                        BULLET_REGEX.matches(next) ||
                        NUMBERED_REGEX.matches(next) ||
                        next == "---" || next == "***" || next == "___"
                    ) break
                    sb.append(' ').append(next)
                    i++
                }
                blocks += MdBlock.Paragraph(sb.toString())
            }
        }
    }
    return blocks
}

private val BULLET_REGEX = Regex("""^[-*+]\s+.*""")
private val NUMBERED_REGEX = Regex("""^\d+\.\s+.*""")

private val INLINE_MD_REGEX = Regex(
    """(\*\*[^*]+\*\*|__[^_]+__|~~[^~]+~~|`[^`]+`|\[[^\]]+\]\([^)]*\)|\*[^*]+\*)""",
)

private fun renderInlineMarkdown(
    text: String,
    baseColor: Color,
    codeBg: Color,
    codeFg: Color,
): AnnotatedString = buildAnnotatedString {
    var cursor = 0
    for (m in INLINE_MD_REGEX.findAll(text)) {
        val start = m.range.first
        val end = m.range.last + 1
        if (start > cursor) {
            withStyle(SpanStyle(color = baseColor)) { append(text.substring(cursor, start)) }
        }
        val tok = m.value
        when {
            tok.startsWith("**") && tok.endsWith("**") -> {
                withStyle(SpanStyle(color = baseColor, fontWeight = FontWeight.Bold)) {
                    append(tok.removePrefix("**").removeSuffix("**"))
                }
            }
            tok.startsWith("__") && tok.endsWith("__") -> {
                withStyle(SpanStyle(color = baseColor, fontWeight = FontWeight.Bold)) {
                    append(tok.removePrefix("__").removeSuffix("__"))
                }
            }
            tok.startsWith("`") && tok.endsWith("`") -> {
                withStyle(
                    SpanStyle(
                        color = codeFg,
                        background = codeBg,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.5.sp,
                    ),
                ) {
                    append(" ${tok.removePrefix("`").removeSuffix("`")} ")
                }
            }
            tok.startsWith("*") && tok.endsWith("*") -> {
                withStyle(SpanStyle(color = baseColor, fontStyle = FontStyle.Italic)) {
                    append(tok.removePrefix("*").removeSuffix("*"))
                }
            }
            tok.startsWith("~~") && tok.endsWith("~~") -> {
                withStyle(
                    SpanStyle(
                        color = baseColor.copy(alpha = 0.6f),
                        textDecoration = androidx.compose.ui.text.style.TextDecoration.LineThrough,
                    ),
                ) {
                    append(tok.removePrefix("~~").removeSuffix("~~"))
                }
            }
            tok.startsWith("[") && tok.contains("](") -> {
                // Links: show the label, tinted; the destination stays readable on tap-free screens
                // by keeping it in the same span tooltip-free rendering.
                val label = tok.substringAfter('[').substringBefore("](")
                withStyle(
                    SpanStyle(
                        color = codeFg,
                        textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline,
                    ),
                ) {
                    append(label)
                }
            }
            else -> withStyle(SpanStyle(color = baseColor)) { append(tok) }
        }
        cursor = end
    }
    if (cursor < text.length) {
        withStyle(SpanStyle(color = baseColor)) { append(text.substring(cursor)) }
    }
}

@Composable
fun FormattedMarkdownDocumentView(
    markdown: String,
    modifier: Modifier = Modifier,
) {
    val blocks by produceState<List<MdBlock>>(initialValue = emptyList(), key1 = markdown) {
        value = withContext(Dispatchers.IO) { parseMarkdownBlocks(markdown) }
    }
    val textColor = MaterialTheme.colorScheme.onSurface
    val primaryColor = MaterialTheme.colorScheme.primary
    val codeInlineBg = MaterialTheme.colorScheme.surfaceVariant
    val codeInlineFg = MaterialTheme.colorScheme.primary

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = modifier,
    ) {
        SelectionContainer(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(blocks, key = { index, _ -> "md-$index" }) { _, block ->
                    when (block) {
                        is MdBlock.Heading -> {
                            val size = when (block.level) {
                                1 -> 19.sp
                                2 -> 16.sp
                                3 -> 14.sp
                                4 -> 13.sp
                                else -> 12.5.sp
                            }
                            val headingTint = if (block.level == 1) primaryColor else textColor
                            val renderedHeading = remember(block.text, headingTint, codeInlineBg, codeInlineFg) {
                                renderInlineMarkdown(block.text, headingTint, codeInlineBg, codeInlineFg)
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = renderedHeading,
                                    fontSize = size,
                                    fontWeight = FontWeight.Bold,
                                    lineHeight = size * 1.35f,
                                )
                                if (block.level == 1) {
                                    HorizontalDivider(color = primaryColor.copy(alpha = 0.3f))
                                }
                            }
                        }
                        is MdBlock.Bullet -> {
                            val renderedBullet = remember(block.text, textColor, codeInlineBg, codeInlineFg) {
                                renderInlineMarkdown(block.text, textColor, codeInlineBg, codeInlineFg)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(start = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                when (block.marker) {
                                    ListMarker.UNCHECKED -> Icon(
                                        imageVector = Icons.Filled.CheckBoxOutlineBlank,
                                        contentDescription = null,
                                        tint = primaryColor,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    ListMarker.CHECKED -> Icon(
                                        imageVector = Icons.Filled.CheckBox,
                                        contentDescription = null,
                                        tint = primaryColor,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    ListMarker.NONE -> if (block.prefix.isNotBlank()) {
                                        Text(
                                            text = block.prefix,
                                            color = primaryColor,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 13.sp,
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Filled.Circle,
                                            contentDescription = null,
                                            tint = primaryColor,
                                            modifier = Modifier.size(6.dp),
                                        )
                                    }
                                }
                                Text(
                                    text = renderedBullet,
                                    fontSize = 13.sp,
                                    lineHeight = 20.sp,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        is MdBlock.Quote -> {
                            val renderedQuote = remember(block.text, textColor, codeInlineBg, codeInlineFg) {
                                renderInlineMarkdown(block.text, textColor, codeInlineBg, codeInlineFg)
                            }
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = primaryColor.copy(alpha = 0.08f),
                                border = BorderStroke(1.dp, primaryColor.copy(alpha = 0.25f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = renderedQuote,
                                    fontSize = 12.5.sp,
                                    lineHeight = 19.sp,
                                    fontStyle = FontStyle.Italic,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                )
                            }
                        }
                        is MdBlock.CodeBlock -> {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = CODE_BG,
                                border = BorderStroke(1.dp, Color(0xFF1E293B)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = block.lang,
                                        color = CODE_TAG_ANNO,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                    val codeScroll = rememberScrollState()
                                    // Remembered and bounded: stops huge code blocks from saturating UI memory.
                                    val highlighted = remember(block.code, block.lang) {
                                        UiDisplaySafety.boundCodeLines(block.code, maxDisplayLines = 500)
                                            .lines
                                            .map { highlightCodeLine(it, block.lang) }
                                    }
                                    Column(modifier = Modifier.horizontalScroll(codeScroll)) {
                                        highlighted.forEach { line ->
                                            Text(
                                                text = line,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 11.5.sp,
                                                lineHeight = 16.sp,
                                                softWrap = false,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        is MdBlock.Paragraph -> {
                            val renderedParagraph = remember(block.text, textColor, codeInlineBg, codeInlineFg) {
                                renderInlineMarkdown(block.text, textColor, codeInlineBg, codeInlineFg)
                            }
                            Text(
                                text = renderedParagraph,
                                fontSize = 13.sp,
                                lineHeight = 20.sp,
                            )
                        }
                        MdBlock.Divider -> {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                        }
                    }
                }
            }
        }
    }
}
