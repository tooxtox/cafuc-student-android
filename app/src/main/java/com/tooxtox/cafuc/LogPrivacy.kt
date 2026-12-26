package com.tooxtox.cafuc

/** 日志脱敏：保留 URL 路径和查询参数名，去掉参数值。 */
object LogPrivacy {
    fun safeUrl(u: String): String {
        val q = u.indexOf('?')
        if (q < 0) return u.take(110)
        val names = u.substring(q + 1).split("&")
            .map { it.substringBefore('=') }
            .filter { it.isNotBlank() }
            .joinToString("&")
        return (u.substring(0, q) + "?" + names).take(110)
    }
}
