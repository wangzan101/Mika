package com.wangzan101.mika.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MarkdownMathDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val d = "$"
    private val justifiedBody = MikaType.Body.copy(textAlign = TextAlign.Justify)

    @Test
    fun rendersInlineBlockAndMixedMarkdownWithoutBreakingJustifyOrQuotes() {
        val sample = """
            ### 二次方程与微积分

            在实数域 ${d}\mathbb{R}${d} 上，当判别式 ${d}\Delta = b^2 - 4ac \ge 0${d} 时，方程 \(ax^2 + bx + c = 0\) 的根由求根公式给出：

            $$
            x = \frac{-b \pm \sqrt{b^2 - 4ac}}{2a}
            $$

            高斯求积分与级数：

            \[
            \sum_{i=1}^{n} i^2 = \frac{n(n+1)(2n+1)}{6}, \quad \int_0^\infty e^{-x^2}\,dx = \frac{\sqrt{\pi}}{2}
            \]

            矩阵与分段函数：

            $$
            A = \begin{pmatrix} a_{11} & a_{12} \\ a_{21} & a_{22} \end{pmatrix}, \quad
            f(x) = \begin{cases} x^2 & x \ge 0 \\ -x & x < 0 \end{cases}
            $$

            > 引用块里的行内公式 ${d}\vec{F} = m\vec{a}${d} 和块级公式：
            >
            > $$
            > \lim_{n \to \infty} \left(1 + \frac{1}{n}\right)^n = e
            > $$

            价格 ${d}5 到 ${d}10 不误判，不支持宏 ${d}\customunknown{x}${d} 保留源码：

            ```tex
            ${d}${d}a^2 + b^2 = c^2${d}${d}
            ```
        """.trimIndent()

        compose.setContent {
            MikaTheme(dark = false) {
                SelectionContainer {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .background(MikaTheme.colors.bg)
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                    ) {
                        MarkdownText(sample, justifiedBody.copy(color = MikaTheme.colors.ink))
                    }
                }
            }
        }

        compose.onAllNodesWithTag("math-block").assertCountEquals(4)
        compose.onNodeWithText("二次方程与微积分").assertIsDisplayed()
        compose.onNodeWithTag("code-block-language").assertExists()
        compose.onNodeWithText("${d}5", substring = true).assertExists()
        compose.onNodeWithText("${d}\\customunknown{x}${d}", substring = true).assertExists()
    }

    @Test
    fun streamingPartialMathAndDarkThemeRenderSafely() {
        val partial = "正在推导 ${d}\\alpha_1 + \\beta_2${d} 和未闭合公式：\n\n${d}${d}\\sum_{i=1}^{n} \\frac{1}{i^2"
        compose.setContent {
            MikaTheme(dark = true) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .background(MikaTheme.colors.bg)
                        .padding(16.dp),
                ) {
                    MarkdownText(partial, MikaType.Body.copy(color = MikaTheme.colors.ink), streaming = true)
                }
            }
        }
        compose.onAllNodesWithTag("math-block").assertCountEquals(0)
        compose.onNodeWithText("正在推导", substring = true).assertIsDisplayed()
        compose.onNodeWithText("\\sum_{i=1}^{n}", substring = true).assertIsDisplayed()
    }
}
