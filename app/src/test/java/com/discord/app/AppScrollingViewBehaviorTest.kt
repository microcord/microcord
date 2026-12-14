package com.discord.app

import org.junit.Assert.assertEquals
import org.junit.Test

class AppScrollingViewBehaviorTest {
    @Test
    fun keyboardClosedKeepsNavBarPaddingAndSubtractsOnlyUninsetHeaderTop() {
        assertEquals(72, AppScrollingViewBehavior.resolveRemainingNavBottom(systemBarBottom = 72, imeBottom = 0))
        assertEquals(
            100,
            AppScrollingViewBehavior.resolveExtraHeightUsed(
                topInset = 100,
                imeBottomInset = 0,
                hasUninsetHeader = true,
            ),
        )
    }

    @Test
    fun keyboardOpenMovesImeInsetFromPaddingToMeasuredHeight() {
        assertEquals(0, AppScrollingViewBehavior.resolveRemainingNavBottom(systemBarBottom = 72, imeBottom = 900))
        assertEquals(
            1000,
            AppScrollingViewBehavior.resolveExtraHeightUsed(
                topInset = 100,
                imeBottomInset = 900,
                hasUninsetHeader = true,
            ),
        )
    }

    @Test
    fun partialKeyboardPreservesUncoveredNavBarPadding() {
        assertEquals(32, AppScrollingViewBehavior.resolveRemainingNavBottom(systemBarBottom = 72, imeBottom = 40))
        assertEquals(
            140,
            AppScrollingViewBehavior.resolveExtraHeightUsed(
                topInset = 100,
                imeBottomInset = 40,
                hasUninsetHeader = true,
            ),
        )
    }

    @Test
    fun insetHeaderOmitsTopOffset() {
        assertEquals(
            900,
            AppScrollingViewBehavior.resolveExtraHeightUsed(
                topInset = 100,
                imeBottomInset = 900,
                hasUninsetHeader = false,
            ),
        )
    }
}
