package com.qingyu.aichat.ui

/** 轻量 Markdown / JLaTeXMath 能识别的数学环境名（含带星号的写法）。 */
internal val MATH_ENVIRONMENTS: Set<String> = setOf(
    "math", "displaymath", "equation", "equation*",
    "align", "align*", "aligned", "alignat", "alignat*", "alignedat",
    "gather", "gather*", "gathered", "multline", "multline*", "eqnarray", "eqnarray*",
    "split", "cases", "cases*", "array", "array*",
    "matrix", "matrix*", "pmatrix", "pmatrix*", "bmatrix", "bmatrix*",
    "Bmatrix", "Bmatrix*", "vmatrix", "vmatrix*", "Vmatrix", "Vmatrix*", "smallmatrix", "smallmatrix*",
    "flalign", "flalign*", "subequations"
)

/**
 * 把常见 LaTeX 数学写法规整为 JLaTeXMath 0.2.0 能解析的形式（纯 Kotlin，可单测）。
 * 主要处理：去掉 \label/\tag/\nonumber 等排版命令，去掉 equation/subequations 外壳，
 * 去掉环境名星号以及矩阵/对齐环境的可选位置参数。无法解析的公式由渲染层回退为原文。
 */
object LatexNormalizer {
    private val ENV_STAR = Regex("""\\(begin|end)\{([A-Za-z]+)\*\}""")
    private val REMOVED_ENVS = Regex("""\\(?:begin|end)\{(?:equation|displaymath|subequations)\*?\}""")
    private val TAG = Regex("""\\tag\*?\s*\{[^{}]*\}""")
    private val LABEL = Regex("""\\label\s*\{[^{}]*\}""")
    private val REMOVED_COMMANDS = Regex("""\\(?:nonumber|notag|displaystyle|textstyle|scriptstyle|scriptscriptstyle|allowdisplaybreaks)(?![A-Za-z])""")
    private val MATRIX_OPTION = Regex("""(\\begin\{(?:matrix|pmatrix|bmatrix|Bmatrix|vmatrix|Vmatrix|smallmatrix)\})\s*\[[lcr]\]""")
    private val ARRAY_OPTION = Regex("""(\\begin\{array\})\s*\[[tbc]\]""")
    private val ALIGNED_OPTION = Regex("""(\\begin\{(?:aligned|gathered)\})\s*\[[tb]\]""")

    fun normalize(latex: String): String {
        var out = latex.trim()
        if (out.isEmpty()) return out
        out = TAG.replace(out, "")
        out = LABEL.replace(out, "")
        out = REMOVED_COMMANDS.replace(out, "")
        out = REMOVED_ENVS.replace(out, "")
        out = ENV_STAR.replace(out) { m -> "\\${m.groupValues[1]}{${m.groupValues[2]}}" }
        out = MATRIX_OPTION.replace(out) { m -> m.groupValues[1] }
        out = ARRAY_OPTION.replace(out) { m -> m.groupValues[1] }
        out = ALIGNED_OPTION.replace(out) { m -> m.groupValues[1] }
        return out.trim()
    }
}
