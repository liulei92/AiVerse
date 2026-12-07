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
        // 中文逐字加权、英文按词加权：同样字数下中文 token 明显更多。
        val chinese = TokenTextEstimator.estimate("汉".repeat(100), TokenModelFamily.GEMINI)
        val ascii = TokenTextEstimator.estimate("a".repeat(100), TokenModelFamily.GEMINI)
        assertEquals(93, chinese)
        assertEquals(89, ascii)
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
