package com.beichen.guider.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

class ToolsLayoutTest {
    @Test fun landscapeColumnsAlignAndFitTheAvailableHeight() {
        for (height in listOf(300, 315, 322)) {
            val layout = ToolsLayout(820.dp, height.dp, 1f)
            val used = (layout.headingHeight + layout.rowHeight) * 3 + layout.gap * 2
            assertTrue(height.dp - used in 0.dp..4.dp)
            // 主功能卡下面是相机/档案和观测工作台两排，仍要和右边的三组工具等高。
            assertEquals(used.value, (layout.featureHeight + (layout.gap + layout.rowHeight) * 2).value, .01f)
            assertEquals(820.dp, layout.featureWidth + layout.gap + layout.groupWidth)
        }
    }

    @Test fun landscapeIncludesTheBoardAndAllToolsWithoutScrolling() {
        // 全屏工具页去除安全区和顶栏之后的宽高。
        for ((width, height, scale) in listOf(
            Triple(862, 332, 1f), // 1600 × 720，280 dpi
            Triple(509, 262, 1f), // 800 × 480，240 dpi
            Triple(509, 262, 1.3f),
            Triple(612, 315, 1f),
        )) {
            val layout = ToolsLayout(width.dp, height.dp, scale)
            assertFalse(layout.stacked)
            assertFalse(layout.onePerLine)
            assertTrue(layout.rowHeight >= 48.dp)
            assertTrue(layout.contentHeight <= height.dp)
            assertTrue(layout.featureHeight + (layout.gap + layout.rowHeight) * 2 <= height.dp)
            assertTrue(layout.featureHeight >= 96.dp)
            assertEquals(width == 862, layout.hints)
            assertEquals(width == 509, layout.verticalIcons)
        }
    }

    @Test fun narrowOrMagnifiedWindowsStackInsteadOfSqueezingTheButtons() {
        val largeType = ToolsLayout(430.dp, 244.dp, 2f)
        assertTrue(largeType.stacked)
        assertFalse(largeType.hints)
        assertTrue(largeType.verticalIcons)
        val layout = ToolsLayout(288.dp, 210.dp, 2f)
        assertTrue(layout.stacked)
        assertTrue(layout.onePerLine)
        assertFalse(layout.hints)
        assertTrue(layout.rowHeight >= 48.dp)
        assertTrue(ToolsLayout(380.dp, 152.dp, 1f).rowHeight >= 48.dp)
    }
}
