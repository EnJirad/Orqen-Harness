package com.jarves.mh.multiagent.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarves.mh.ui.FileTypeIcon
import com.jarves.mh.ui.theme.OrqenMint

data class CompletionSummaryTopic(
    val heading: String,
    val bullets: List<String>,
)

data class ParsedCompletionSummary(
    val headline: String,
    val topics: List<CompletionSummaryTopic>,
    val modifiedFilePaths: List<String>,
)

private val SUMMARY_REL_PATH_REGEX = Regex(
    """(?<![:/A-Za-z0-9_])((?:\.?[A-Za-z0-9_.-]+/)+[A-Za-z0-9_.-]+\.[A-Za-z0-9]{1,8})(?![A-Za-z0-9_])""",
)
private val SUMMARY_NUMBERED_ITEM_REGEX = Regex("""^\d+[.)]\s+.+""")
private val SUMMARY_NUMBERED_PREFIX_REGEX = Regex("""^\d+[.)]\s+""")

private const val MAX_SUMMARY_RAW_CHARS = 16_000
private const val MAX_SUMMARY_LINES = 220
private const val MAX_SUMMARY_TOPICS = 24
private const val MAX_BULLETS_PER_TOPIC = 20
private const val MAX_SUMMARY_PATHS = 32

/**
 * Parses a completion report message into structured topic sections and full relative
 * `folder/folder/file` paths so the Owner can scan everything accomplished at a glance.
 */
fun parseCompletionSummary(
    rawText: String,
    extraPaths: List<String> = emptyList(),
): ParsedCompletionSummary {
    val boundedRaw = if (rawText.length > MAX_SUMMARY_RAW_CHARS) rawText.take(MAX_SUMMARY_RAW_CHARS) else rawText
    val sanitized = UiDisplaySafety.sanitizeForDisplay(boundedRaw)
    val lines = sanitized.lines().take(MAX_SUMMARY_LINES)
    var headline = ""
    val topics = mutableListOf<CompletionSummaryTopic>()
    var currentHeading: String? = null
    val currentBullets = mutableListOf<String>()
    val foundPaths = linkedSetOf<String>()

    extraPaths.forEach { p ->
        if (foundPaths.size >= MAX_SUMMARY_PATHS) return@forEach
        val clean = p.trim().removePrefix("./").removePrefix("/")
        if (clean.contains('/') && clean.length in 3..180) foundPaths.add(clean)
    }

    fun flushTopic() {
        if (topics.size >= MAX_SUMMARY_TOPICS) {
            currentHeading = null
            currentBullets.clear()
            return
        }
        val h = currentHeading?.trim().orEmpty()
        if (h.isNotBlank() || currentBullets.isNotEmpty()) {
            topics += CompletionSummaryTopic(
                heading = h.ifBlank { "รายละเอียดงานที่ดำเนินการ" },
                bullets = currentBullets.take(MAX_BULLETS_PER_TOPIC),
            )
        }
        currentHeading = null
        currentBullets.clear()
    }

    for (rawLine in lines) {
        val trimmed = rawLine.trim()
        if (trimmed.isEmpty() || trimmed == "---" || trimmed == "***") continue

        if (foundPaths.size < MAX_SUMMARY_PATHS) {
            SUMMARY_REL_PATH_REGEX.findAll(trimmed).forEach { m ->
                if (foundPaths.size >= MAX_SUMMARY_PATHS) return@forEach
                val p = m.groupValues[1].trim().removePrefix("./")
                if (p.length in 3..180 && !p.startsWith("http")) {
                    foundPaths.add(p)
                }
            }
        }

        val cleanedNoTicks = trimmed.replace("`", "").replace("**", "").trim()
        when {
            trimmed.startsWith("#") -> {
                val headingText = cleanedNoTicks.trimStart('#').trim()
                if (headline.isBlank() && topics.isEmpty() && currentHeading == null) {
                    headline = headingText
                } else {
                    flushTopic()
                    currentHeading = headingText
                }
            }
            trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ") -> {
                val itemText = cleanedNoTicks.removePrefix("- ").removePrefix("* ").removePrefix("• ").trim()
                if (itemText.isNotBlank() && currentBullets.size < MAX_BULLETS_PER_TOPIC) {
                    currentBullets += itemText
                }
            }
            SUMMARY_NUMBERED_ITEM_REGEX.matches(cleanedNoTicks) -> {
                val itemText = cleanedNoTicks.replaceFirst(SUMMARY_NUMBERED_PREFIX_REGEX, "").trim()
                if (currentHeading == null && currentBullets.isEmpty()) {
                    currentHeading = itemText
                } else if (itemText.isNotBlank() && currentBullets.size < MAX_BULLETS_PER_TOPIC) {
                    currentBullets += itemText
                }
            }
            trimmed.startsWith("**") && trimmed.endsWith("**") && cleanedNoTicks.length <= 90 -> {
                flushTopic()
                currentHeading = cleanedNoTicks
            }
            else -> {
                if (headline.isBlank() && topics.isEmpty() && currentHeading == null) {
                    headline = cleanedNoTicks
                } else if (cleanedNoTicks.isNotBlank() && currentBullets.size < MAX_BULLETS_PER_TOPIC) {
                    currentBullets += cleanedNoTicks
                }
            }
        }
    }
    flushTopic()

    return ParsedCompletionSummary(
        headline = headline.ifBlank { "สรุปผลการดำเนินงานทั้งหมด" },
        topics = topics,
        modifiedFilePaths = foundPaths.toList(),
    )
}

/**
 * Clean, scannable completion summary card rendered for [GroupMessageType.COMPLETION_REPORT]
 * showing categorized sections and clickable `folder/folder/file` paths.
 */
@Composable
fun TaskCompletionSummaryCard(
    summary: ParsedCompletionSummary,
    onOpenFile: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val accent = OrqenSemanticColors.Success
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = accent.copy(alpha = 0.08f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.42f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(OrqenShapes.IconMedium)
                        .background(accent.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.TaskAlt,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(19.dp),
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "สรุปงานที่ทำเสร็จสมบูรณ์",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                    )
                    Text(
                        text = summary.headline,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (summary.topics.isNotEmpty()) {
                HorizontalDivider(color = accent.copy(alpha = 0.22f))
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        summary.topics.forEach { topic ->
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = accent,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = topic.heading,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                topic.bullets.forEach { bullet ->
                                    Text(
                                        text = "• $bullet",
                                        fontSize = 12.sp,
                                        lineHeight = 18.sp,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.9f),
                                        modifier = Modifier.padding(start = 20.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (summary.modifiedFilePaths.isNotEmpty()) {
                HorizontalDivider(color = accent.copy(alpha = 0.22f))
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Description,
                            contentDescription = null,
                            tint = OrqenMint,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = "ไฟล์ที่แก้ไขทั้งหมด (${summary.modifiedFilePaths.size})",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    summary.modifiedFilePaths.forEach { relPath ->
                        Surface(
                            shape = OrqenShapes.IconSmall,
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f),
                            border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (onOpenFile != null) Modifier.clickable { onOpenFile(relPath) }
                                    else Modifier,
                                ),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                FileTypeIcon(
                                    fileName = relPath.substringAfterLast('/'),
                                    isDirectory = false,
                                    size = 14.dp,
                                    showBadge = false,
                                )
                                Text(
                                    text = relPath,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Medium,
                                    color = OrqenMint,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (onOpenFile != null) {
                                    Icon(
                                        imageVector = Icons.Default.OpenInNew,
                                        contentDescription = "Open file",
                                        tint = OrqenMint.copy(alpha = 0.8f),
                                        modifier = Modifier.size(12.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
