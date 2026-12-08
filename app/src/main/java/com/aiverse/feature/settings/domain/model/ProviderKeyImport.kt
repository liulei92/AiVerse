package com.aiverse.feature.settings.domain.model

/** 批量导入 Key 时单行的错误原因；具体文案由 UI 层按原因取资源，便于测试与本地化。 */
enum class ProviderKeyImportError {
    EMPTY_KEY,
    INVALID_KEY,
    INVALID_WEIGHT,
    TOO_MANY_COLUMNS
}

sealed interface ProviderKeyImportResult {
    /**
     * @param keys 解析成功、且与现有列表不重复的 Key（按粘贴顺序，权重已按行序填好）
     * @param skippedDuplicates 与现有列表或本批前面重复而被跳过的条数
     */
    data class Success(
        val keys: List<ProviderKey>,
        val skippedDuplicates: Int
    ) : ProviderKeyImportResult

    data class Failure(
        val lineNumber: Int,
        val reason: ProviderKeyImportError
    ) : ProviderKeyImportResult
}

/**
 * 批量粘贴导入多 Key：一行一条，格式 `key[,名称[,权重]]`。
 *
 * - 空行跳过；key 只允许字母、数字和 `-` `_` `.`
 * - 名称可留空（列表里显示为「密钥 #N」）；权重可留空，留空给 1（所有 Key 平均分流量），写 0 表示停用
 * - 与现有列表重复（key 完全相同）的跳过，不覆盖原有名称与权重；同一批里重复的也只收第一条
 * - 只要有一行不合法，整批失败（返回行号与原因），调用方保留输入让用户改
 */
object ProviderKeyImporter {

    private val KEY_PATTERN = Regex("^[A-Za-z0-9._-]+$")

    fun parse(
        text: String,
        existing: List<ProviderKey> = emptyList()
    ): ProviderKeyImportResult {
        val seen = existing.mapTo(mutableSetOf()) { it.value }
        val imported = mutableListOf<ProviderKey>()
        var skipped = 0

        text.lines().forEachIndexed { index, rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEachIndexed

            val lineNumber = index + 1
            val columns = line.split(',').map { it.trim() }
            if (columns.size > 3) {
                return ProviderKeyImportResult.Failure(lineNumber, ProviderKeyImportError.TOO_MANY_COLUMNS)
            }

            val value = columns.first()
            if (value.isEmpty()) {
                return ProviderKeyImportResult.Failure(lineNumber, ProviderKeyImportError.EMPTY_KEY)
            }
            if (!KEY_PATTERN.matches(value)) {
                return ProviderKeyImportResult.Failure(lineNumber, ProviderKeyImportError.INVALID_KEY)
            }

            val name = columns.getOrNull(1).orEmpty()
            val weightColumn = columns.getOrNull(2).orEmpty()
            val weight = if (weightColumn.isEmpty()) {
                // 不写权重就一律给 1，多个 Key 平均分流量；要倾斜自己写第三列。
                DEFAULT_KEY_WEIGHT
            } else {
                val parsed = weightColumn.toIntOrNull()
                if (parsed == null || parsed !in 0..MAX_KEY_WEIGHT) {
                    return ProviderKeyImportResult.Failure(lineNumber, ProviderKeyImportError.INVALID_WEIGHT)
                }
                parsed
            }

            if (!seen.add(value)) {
                skipped++
                return@forEachIndexed
            }
            imported += ProviderKey(value = value, weight = weight, name = name)
        }

        return ProviderKeyImportResult.Success(keys = imported, skippedDuplicates = skipped)
    }
}
