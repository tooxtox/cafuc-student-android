package com.tooxtox.cafuc

/** 学业情况 / 毕业要求页面的纯解析逻辑，不依赖 Android UI，便于回归测试。 */
object AcademicParsers {
    data class Category(val name: String, val earned: Double, val required: Double)
    data class Summary(
        val earnedTotal: Double?,
        val requiredTotal: Double?,
        val categories: List<Category>,
        val gpa: Double? = null,
        val plannedCourses: Int? = null,
        val passedCourses: Int? = null,
        val failedCourses: Int? = null,
        val unstudiedCourses: Int? = null,
        val studyingCourses: Int? = null
    )

    private fun number(text: String): Double? =
        Regex("""-?\d+(?:\.\d+)?""").find(text)?.value?.toDoubleOrNull()

    private fun creditNumber(text: String): Double? =
        number(text)?.takeIf { it in 0.0..500.0 }

    // 正方页面大量使用 U+00A0 不换行空格，Java/Kotlin 的 \s 默认不匹配它。
    private fun normalizeSpaces(value: String): String = value
        .replace('\u00A0', ' ')
        .replace('\u2007', ' ')
        .replace('\u202F', ' ')
        .replace("\u200B", "")
        .replace("\uFEFF", "")

    fun parseStudy(rows: List<List<String>>, text: String): Summary {
        val normalizedText = normalizeSpaces(text)
        val normalizedRows = rows.map { row -> row.map { normalizeSpaces(it) } }
        val lines = (normalizedText.lines() + normalizedRows.map { it.joinToString(" ") })
            .map { it.trim() }.filter { it.isNotEmpty() }
        val textAll = (listOf(normalizedText) + normalizedRows.map { it.joinToString(" ") }).joinToString("\n")

        // 教务学业页真实文本：平均学分绩点（GPA）：3.09 已获得学分：66.0
        val gpa = Regex("""平均学分绩点\s*(?:[（(]\s*GPA\s*[）)])?\s*[:：]?\s*(\d+(?:\.\d+)?)""")
            .find(textAll)?.groupValues?.get(1)?.toDoubleOrNull()
            ?: Regex("""GPA\s*[）)]?\s*[:：]\s*(\d+(?:\.\d+)?)""")
                .find(textAll)?.groupValues?.get(1)?.toDoubleOrNull()

        // 只读取“已获得/已获”的学分总数。
        val earnedTotal = Regex("""(?:已获得|已获|已修|实获)(?:总)?学分\s*[:：]?\s*(\d+(?:\.\d+)?)""")
            .find(textAll)?.groupValues?.get(1)?.toDoubleOrNull()
            ?.takeIf { it in 0.0..500.0 }

        // 只匹配明确的“总学分/毕业要求学分”，绝不把分类行的「要求学分」当总学分。
        val requiredTotal = listOf(
            "毕业要求总学分", "毕业要求学分", "要求总学分",
            "总学分要求", "应修总学分", "最低毕业学分", "毕业总学分"
        ).firstNotNullOfOrNull { label ->
            Regex(Regex.escape(label) + """\s*[:：]?\s*(\d+(?:\.\d+)?)""")
                .find(textAll)?.groupValues?.get(1)?.toDoubleOrNull()
                ?.takeIf { it in 0.0..500.0 }
        }

        val planMatch = Regex(
            """计划总课程\s*(\d+)\s*门[\s\S]{0,100}?通过\s*(\d+)\s*门[\s\S]{0,60}?未通过\s*(\d+)\s*门[\s\S]{0,60}?未修\s*(\d+)\s*门[\s\S]{0,60}?在读\s*(\d+)\s*门"""
        ).find(textAll)
        val planned = planMatch?.groupValues?.get(1)?.toIntOrNull()
        val passed = planMatch?.groupValues?.get(2)?.toIntOrNull()
        val failed = planMatch?.groupValues?.get(3)?.toIntOrNull()
        val unstudied = planMatch?.groupValues?.get(4)?.toIntOrNull()
        val studying = planMatch?.groupValues?.get(5)?.toIntOrNull()

        val categories = mutableListOf<Category>()

        // 优先解析页面文字里的分类行：
        // 通识课程 要求学分:1.0 获得学分:46.5 未获得学分:0.0 并且
        val categoryText = Regex(
            """^\s*([^\n]{1,60}?)\s*要求学分\s*[:：]\s*(\d+(?:\.\d+)?)\s*获得学分\s*[:：]\s*(\d+(?:\.\d+)?)"""
        )
        for (line in lines) {
            val m = categoryText.find(line) ?: continue
            val name = m.groupValues[1].trim().trimEnd('：', ':', ' ')
            val required = creditNumber(m.groupValues[2]) ?: continue
            val earned = creditNumber(m.groupValues[3]) ?: continue
            if (name.isEmpty() || name.length > 40) continue
            categories.add(Category(name, earned, required))
        }

        // 有些页面版本用表格列出要求学分/获得学分，文字里没有时再兜底。
        if (categories.isEmpty()) {
            for (i in normalizedRows.indices) {
                val header = normalizedRows[i]
                val iName = header.indexOfFirst { h ->
                    listOf("课程类别", "课程类型", "课程模块", "类别", "模块").any { h.contains(it) }
                }
                if (iName < 0) continue
                val iEarned = header.indexOfFirst { h ->
                    (h.contains("已获") || h.contains("获得") || h.contains("已修") || h.contains("实获")) && h.contains("学分")
                }
                val iRequired = header.indexOfFirst { h ->
                    (h.contains("要求") || h.contains("应修") || h.contains("最低")) && h.contains("学分")
                }
                if (iEarned < 0 && iRequired < 0) continue
                for (r in normalizedRows.drop(i + 1)) {
                    val name = r.getOrNull(iName).orEmpty().trim()
                    if (name.isEmpty()) continue
                    val earnedCell = if (iEarned >= 0) r.getOrNull(iEarned).orEmpty() else ""
                    val requiredCell = if (iRequired >= 0) r.getOrNull(iRequired).orEmpty() else ""
                    val earned = creditNumber(earnedCell)
                    val required = creditNumber(requiredCell)
                    if (earned == null && required == null) continue
                    if (Regex("合计|总计").containsMatchIn(name)) continue
                    categories.add(Category(name, earned ?: 0.0, required ?: 0.0))
                }
                if (categories.isNotEmpty()) break
            }
        }

        val unique = categories.distinctBy { Triple(it.name, it.earned, it.required) }
        return Summary(
            earnedTotal = earnedTotal,
            requiredTotal = requiredTotal,
            categories = unique,
            gpa = gpa,
            plannedCourses = planned,
            passedCourses = passed,
            failedCourses = failed,
            unstudiedCourses = unstudied,
            studyingCourses = studying
        )
    }
}
