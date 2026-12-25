package com.qingyu.aichat.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** [LatexNormalizer] 的纯 JVM 单元测试。 */
class LatexNormalizerTest {

    @Test fun trimsWhitespaceAndReturnsEmptyForBlankInput() {
        assertEquals("x+1", LatexNormalizer.normalize("  x+1 \n"))
        assertEquals("", LatexNormalizer.normalize("   \n\t"))
    }

    @Test fun removesLabelsTagsAndLayoutCommands() {
        val input = """x = 1 \label{eq:1} \tag{2} \nonumber \notag \displaystyle"""
        assertEquals("x = 1", LatexNormalizer.normalize(input))
    }

    @Test fun stripsTagStarAndLabelWithoutLeavingCommands() {
        val input = """x = 1 \tag*{A} \label{abc}"""
        val normalized = LatexNormalizer.normalize(input)
        assertEquals("x = 1", normalized.trim())
        assertEquals(false, normalized.contains("\\tag"))
        assertEquals(false, normalized.contains("\\label"))
    }

    @Test fun removesEquationDisplaymathAndSubequationsWrappers() {
        assertEquals("x = 1", LatexNormalizer.normalize("""\begin{equation*}x = 1\end{equation*}"""))
        assertEquals("x", LatexNormalizer.normalize("""\begin{displaymath}x\end{displaymath}"""))
        assertEquals(
            """\begin{align}a\end{align}""",
            LatexNormalizer.normalize("""\begin{subequations}\begin{align}a\end{align}\end{subequations}""")
        )
    }

    @Test fun stripsStarsFromEnvironments() {
        assertEquals("""\begin{align}a\end{align}""", LatexNormalizer.normalize("""\begin{align*}a\end{align*}"""))
        assertEquals("""\begin{gather}a\end{gather}""", LatexNormalizer.normalize("""\begin{gather*}a\end{gather*}"""))
        assertEquals("""\begin{eqnarray}a\end{eqnarray}""", LatexNormalizer.normalize("""\begin{eqnarray*}a\end{eqnarray*}"""))
        assertEquals(
            """\begin{pmatrix}1 & 2\end{pmatrix}""",
            LatexNormalizer.normalize("""\begin{pmatrix*}1 & 2\end{pmatrix*}""")
        )
    }

    @Test fun removesOptionalAlignmentArguments() {
        assertEquals(
            """\begin{pmatrix}1 & 2\end{pmatrix}""",
            LatexNormalizer.normalize("""\begin{pmatrix*}[r]1 & 2\end{pmatrix*}""")
        )
        assertEquals(
            """\begin{aligned}a \\ b\end{aligned}""",
            LatexNormalizer.normalize("""\begin{aligned}[t]a \\ b\end{aligned}""")
        )
        assertEquals(
            """\begin{array}{cc}a & b\end{array}""",
            LatexNormalizer.normalize("""\begin{array}[t]{cc}a & b\end{array}""")
        )
    }

    @Test fun keepsUnknownEnvironmentsAndTextCommands() {
        val input = """\begin{foo}\text{hello} & x\end{foo}"""
        assertEquals(input, LatexNormalizer.normalize(input))
    }

    @Test fun normalizationIsIdempotent() {
        val input = """\begin{align*}\label{a}x&=1\tag{1}\\y&=2\end{align*}"""
        val expected = """\begin{align}x&=1\\y&=2\end{align}"""
        val once = LatexNormalizer.normalize(input)
        assertEquals(expected, once)
        assertEquals(once, LatexNormalizer.normalize(once))
    }
}
