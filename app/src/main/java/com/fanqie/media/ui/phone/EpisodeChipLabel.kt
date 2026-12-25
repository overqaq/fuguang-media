package com.fanqie.media.ui.phone
internal fun episodeChipLabel(name: String): String {
    val trimmed = name.trim()
    val match = EPISODE_NUMBER_PATTERN.find(trimmed) ?: return trimmed
    return match.groupValues.drop(1).first { it.isNotEmpty() }
}
private val EPISODE_NUMBER_PATTERN = Regex("^(?:第\\s*(\\d+)\\s*[集话期]|EP\\s*(\\d+))$", RegexOption.IGNORE_CASE)
