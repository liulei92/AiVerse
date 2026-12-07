package com.aiverse.feature.agent.domain.workflow

import com.aiverse.feature.agent.domain.model.AgentMessage
import com.aiverse.feature.agent.domain.provider.AIResponse
import com.aiverse.feature.agent.domain.token.TokenModelFamily
import com.aiverse.feature.agent.domain.token.TokenTextEstimator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 上游缺失 usage 时的本地估算：家族判定、加权口径与 [ContextTokenEstimator.resolveUsage] 的兜底规则。
 */
class TokenUsageEstimationTest {

    @Test
    fun familyFollowsModelName() {
        assertEquals(TokenModelFamily.OPENAI, TokenTextEstimator.familyOf("gpt-4o-mini"))
        assertEquals(TokenModelFamily.OPENAI, TokenTextEstimator.familyOf("o3-mini"))
        assertEquals(TokenModelFamily.CLAUDE, TokenTextEstimator.familyOf("claude-3-5-sonnet-20241022"))
        assertEquals(TokenModelFamily.CLAUDE_47, TokenTextEstimator.familyOf("claude-opus-4-7"))
        assertEquals(TokenModelFamily.CLAUDE_47, TokenTextEstimator.familyOf("claude-sonnet-4-7"))
        assertEquals(TokenModelFamily.GEMINI, TokenTextEstimator.familyOf("gemini-2.5-pro"))
        assertEquals(TokenModelFamily.UNKNOWN, TokenTextEstimator.familyOf("deepseek-v4-pro"))
        assertEquals(TokenModelFamily.UNKNOWN, TokenTextEstimator.familyOf(null))
    }

    @Test
    fun emptyTextCostsNothing() {
        assertEquals(0, TokenTextEstimator.estimate("", TokenModelFamily.OPENAI))
        assertEquals(0, TokenTextEstimator.estimate("", TokenModelFamily.UNKNOWN))
    }

    @Test
    fun chineseIsDenserThanAsciiForAggregatedWords() {
        // 中文逐字加权（GEMINI 0.93/字）：100 字 = 93，进位不变。
        val chinese = TokenTextEstimator.estimate("汉".repeat(100), TokenModelFamily.GEMINI)
        // 0.93 是二进制浮点，累加 100 次可能落在 92.999…/93.000…1，进位后是 93 或 94，断范围更稳。
        assertTrue("中文 100 字应约为 93 token，实际 $chinese", chinese in 92..94)

        // 连续字母整段只按一个词加权（0.89），这里钉住该口径，避免以后再按字符数误判。
        assertEquals(1, TokenTextEstimator.estimate("a".repeat(100), TokenModelFamily.GEMINI))

        // 20 组 "hello world " = 40 个词 × 0.89 = 35.6，空格在 GEMINI 权重为 0，进位 36。
        val ascii = TokenTextEstimator.estimate("hello world ".repeat(20), TokenModelFamily.GEMINI)
        assertEquals(36, ascii)
        assertTrue(chinese > ascii)
    }

    @Test
    fun toolsAndSystemPromptAreIncludedInRequestEstimate() {
        val messages = listOf(AgentMessage.UserMessage(content = "hello world"))
        val withExtra = ContextTokenEstimator.estimateRequest("system prompt", messages, emptyList(), "gpt-4o")
        val withoutSystem = ContextTokenEstimator.estimateRequest("", messages, emptyList(), "gpt-4o")
        assertTrue(withExtra > withoutSystem)
    }

    @Test
    fun completeUsageSkipsEstimationAndLambdas() {
        var estimateCalls = 0
        val result = ContextTokenEstimator.resolveUsage(
            reported = AIResponse(content = "hi", inputTokens = 120, outputTokens = 30),
            status = "success",
            hasOutputContent = true,
            estimateInput = { estimateCalls++; 999 },
            estimateOutput = { estimateCalls++; 999 }
        )
        assertEquals(ContextTokenEstimator.TokenUsageResolution(120, 30, false), result)
        assertEquals(0, estimateCalls)
    }

    @Test
    fun missingUsageOnSuccessEstimatesBoth() {
        val result = ContextTokenEstimator.resolveUsage(
            reported = AIResponse(content = "hi"),
            status = "success",
            hasOutputContent = true,
            estimateInput = { 100 },
            estimateOutput = { 20 }
        )
        assertEquals(ContextTokenEstimator.TokenUsageResolution(100, 20, true), result)
    }

    @Test
    fun missingInputOnlyIsEstimated() {
        var outputEstimated = false
        val result = ContextTokenEstimator.resolveUsage(
            reported = AIResponse(content = "hi", outputTokens = 40),
            status = "success",
            hasOutputContent = true,
            estimateInput = { 70 },
            estimateOutput = { outputEstimated = true; 999 }
        )
        assertEquals(ContextTokenEstimator.TokenUsageResolution(70, 40, true), result)
        assertFalse(outputEstimated)
    }

    @Test
    fun missingOutputWithoutContentKeepsZeroAndSkipsEstimation() {
        var estimateCalls = 0
        val result = ContextTokenEstimator.resolveUsage(
            reported = AIResponse(content = "", inputTokens = 60),
            status = "success",
            hasOutputContent = false,
            estimateInput = { estimateCalls++; 999 },
            estimateOutput = { estimateCalls++; 999 }
        )
        assertEquals(ContextTokenEstimator.TokenUsageResolution(60, 0, false), result)
        assertEquals(0, estimateCalls)
    }

    @Test
    fun failedCallWithoutOutputIsNotInvented() {
        // 失败且没有任何输出：原样保留上报值（0/0），不凭空补一个估算值。
        val result = ContextTokenEstimator.resolveUsage(
            reported = null,
            status = "error",
            hasOutputContent = false,
            estimateInput = { 999 },
            estimateOutput = { 999 }
        )
        assertEquals(ContextTokenEstimator.TokenUsageResolution(0, 0, false), result)
    }

    @Test
    fun cancelledCallWithPartialTextIsEstimated() {
        // 用户中途取消但已经吐出正文：这部分确实消耗了 token，补估算。
        val result = ContextTokenEstimator.resolveUsage(
            reported = null,
            status = "cancelled",
            hasOutputContent = true,
            estimateInput = { 300 },
            estimateOutput = { 12 }
        )
        assertEquals(ContextTokenEstimator.TokenUsageResolution(300, 12, true), result)
    }
}
