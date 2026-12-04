package com.aicode.feature.agent.domain.token

import java.util.Locale
import kotlin.math.ceil

/**
 * 文本 token 估算，按模型家族对字符类别加权。
 *
 * 权重参考 New API tokenkit 的 EstimateFamily（OpenAI / Claude / Claude 4.7+ /
 * Gemini / Unknown）。这里是独立的 Kotlin 实现，不引入 tiktoken；OpenAI 模型也走
 * 同一套加权估算，用于上游未返回 usage 时的本地兜底。
 */
enum class TokenModelFamily {
    OPENAI,
    CLAUDE,
    CLAUDE_47,
    GEMINI,
    UNKNOWN
}

object TokenTextEstimator {
    private data class Weights(
        val word: Double,
        val number: Double,
        val cjk: Double,
        val symbol: Double,
        val mathSymbol: Double,
        val urlDelim: Double,
        val atSign: Double,
        val emoji: Double,
        val newline: Double,
        val space: Double
    )

    private val weights = mapOf(
        TokenModelFamily.OPENAI to Weights(0.75, 1.86, 0.96, 0.60, 2.68, 0.77, 2.0, 2.12, 0.95, 0.17),
        TokenModelFamily.CLAUDE to Weights(1.24, 1.53, 1.38, 0.66, 4.52, 0.74, 2.82, 2.6, 1.19, 0.14),
        TokenModelFamily.CLAUDE_47 to Weights(1.52, 1.77, 1.4, 0.89, 4.52, 1.45, 2.82, 2.6, 1.38, 0.21),
        TokenModelFamily.GEMINI to Weights(0.89, 2.42, 0.93, 0.65, 1.05, 1.3, 2.5, 1.08, 1.28, 0.0),
        TokenModelFamily.UNKNOWN to Weights(1.02, 1.55, 0.85, 0.4, 2.68, 1.0, 2.0, 2.12, 0.5, 0.42)
    )

    fun familyOf(model: String?): TokenModelFamily {
        val normalized = model.orEmpty().lowercase(Locale.ROOT)
        return when {
            normalized.contains("gemini") -> TokenModelFamily.GEMINI
            normalized.contains("claude") ->
                if (claudeUsesModernTokenizer(normalized)) TokenModelFamily.CLAUDE_47 else TokenModelFamily.CLAUDE
            OPENAI_MARKERS.any { normalized.contains(it) } -> TokenModelFamily.OPENAI
            else -> TokenModelFamily.UNKNOWN
        }
    }

    fun estimate(text: String, model: String?): Int = estimate(text, familyOf(model))

    fun estimate(text: String, family: TokenModelFamily): Int {
        if (text.isEmpty()) return 0
        val weight = weights[family] ?: weights.getValue(TokenModelFamily.UNKNOWN)
        var count = 0.0
        var current = RunType.NONE
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            index += Character.charCount(codePoint)
            when {
                Character.isWhitespace(codePoint) -> {
                    current = RunType.NONE
                    count += if (codePoint == '\n'.code || codePoint == '\t'.code) weight.newline else weight.space
                }
                isCjk(codePoint) -> {
                    current = RunType.NONE
                    count += weight.cjk
                }
                isEmoji(codePoint) -> {
                    current = RunType.NONE
                    count += weight.emoji
                }
                isLetterOrNumber(codePoint) -> {
                    val next = if (isNumber(codePoint)) RunType.NUMBER else RunType.LETTER
                    if (current != next) {
                        count += if (next == RunType.NUMBER) weight.number else weight.word
                        current = next
                    }
                }
                else -> {
                    current = RunType.NONE
                    count += when {
                        isMathSymbol(codePoint) -> weight.mathSymbol
                        codePoint == '@'.code -> weight.atSign
                        isUrlDelimiter(codePoint) -> weight.urlDelim
                        else -> weight.symbol
                    }
                }
            }
        }
        return ceil(count).coerceAtMost(Int.MAX_VALUE.toDouble()).toInt()
    }

    private enum class RunType { NONE, LETTER, NUMBER }

    private val OPENAI_MARKERS = listOf("gpt-", "o1", "o3", "o4", "chatgpt")

    private fun claudeUsesModernTokenizer(model: String): Boolean {
        val name = model.substringAfter("claude-", missingDelimiterValue = "")
        if (name.isEmpty()) return true
        val version = mutableListOf<Int>()
        for (part in name.split('-', '.')) {
            val digits = part.takeWhile(Char::isDigit).length
            if (digits == 0 || digits > 2) {
                if (version.isNotEmpty()) break
                continue
            }
            val number = part.substring(0, digits).toIntOrNull() ?: continue
            version += number
            if (version.size == 2 || digits < part.length) break
        }
        if (version.isEmpty()) return true
        val major = version[0]
        val minor = version.getOrElse(1) { 0 }
        return major > 4 || (major == 4 && minor >= 7)
    }

    private fun isCjk(codePoint: Int): Boolean =
        Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HAN ||
            codePoint in 0x3040..0x30FF ||
            codePoint in 0xAC00..0xD7A3

    private fun isEmoji(codePoint: Int): Boolean =
        codePoint in 0x1F300..0x1F9FF ||
            codePoint in 0x2600..0x26FF ||
            codePoint in 0x2700..0x27BF ||
            codePoint in 0x1FA00..0x1FAFF

    private fun isLetterOrNumber(codePoint: Int): Boolean =
        Character.isLetter(codePoint) || isNumber(codePoint)

    private fun isNumber(codePoint: Int): Boolean = when (Character.getType(codePoint)) {
        Character.DECIMAL_DIGIT_NUMBER.toInt(),
        Character.LETTER_NUMBER.toInt(),
        Character.OTHER_NUMBER.toInt() -> true
        else -> false
    }

    private fun isMathSymbol(codePoint: Int): Boolean {
        if (codePoint <= Char.MAX_VALUE.code && codePoint.toChar() in MATH_SYMBOLS) return true
        return codePoint in 0x2200..0x22FF ||
            codePoint in 0x2A00..0x2AFF ||
            codePoint in 0x1D400..0x1D7FF
    }

    private fun isUrlDelimiter(codePoint: Int): Boolean =
        codePoint <= Char.MAX_VALUE.code && codePoint.toChar() in URL_DELIMITERS

    private const val MATH_SYMBOLS = "∑∫∂√∞≤≥≠≈±×÷∈∉∋∌⊂⊃⊆⊇∪∩∧∨¬∀∃∄∅∆∇∝∟∠∡∢°′″‴⁺⁻⁼⁽⁾ⁿ₀₁₂₃₄₅₆₇₈₉₊₋₌₍₎²³¹⁴⁵⁶⁷⁸⁹⁰"
    private const val URL_DELIMITERS = "/:?&=;#%"
}