package com.aicode.feature.agent.domain.subagent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubagentTierFallbackNoticeTest {

    @Test
    fun firstTime_returnsTrueOncePerSessionAndFallback() {
        val notice = SubagentTierFallbackNotice()

        assertTrue(notice.firstTime("s1", SubagentModelTier.STRONG, SubagentModelFallback.TIER_UNAVAILABLE, SubagentModelTier.STANDARD))
        assertFalse(notice.firstTime("s1", SubagentModelTier.STRONG, SubagentModelFallback.TIER_UNAVAILABLE, SubagentModelTier.STANDARD))
        // 同一档位的另一种降级结果、另一个会话都算首次
        assertTrue(notice.firstTime("s1", SubagentModelTier.STRONG, SubagentModelFallback.TIER_UNAVAILABLE, null))
        assertTrue(notice.firstTime("s1", SubagentModelTier.STRONG, SubagentModelFallback.DEFINITION_PINNED, null))
        assertTrue(notice.firstTime("s2", SubagentModelTier.STRONG, SubagentModelFallback.TIER_UNAVAILABLE, SubagentModelTier.STANDARD))
    }
}
