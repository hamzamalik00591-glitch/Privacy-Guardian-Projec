package com.example.privacyguardian

import com.example.privacyguardian.data.local.entities.RiskCategory
import org.junit.Assert.assertEquals
import org.junit.Test

class RiskCategoryTest {

    @Test
    fun boundaries_mapToDocumentedCategories() {
        assertEquals(RiskCategory.LOW, RiskCategory.fromScore(0))
        assertEquals(RiskCategory.LOW, RiskCategory.fromScore(24))
        assertEquals(RiskCategory.MEDIUM, RiskCategory.fromScore(25))
        assertEquals(RiskCategory.MEDIUM, RiskCategory.fromScore(49))
        assertEquals(RiskCategory.HIGH, RiskCategory.fromScore(50))
        assertEquals(RiskCategory.HIGH, RiskCategory.fromScore(74))
        assertEquals(RiskCategory.CRITICAL, RiskCategory.fromScore(75))
        assertEquals(RiskCategory.CRITICAL, RiskCategory.fromScore(100))
    }

    @Test
    fun outOfRangeScores_areClamped() {
        assertEquals(RiskCategory.LOW, RiskCategory.fromScore(-10))
        assertEquals(RiskCategory.CRITICAL, RiskCategory.fromScore(250))
    }
}
