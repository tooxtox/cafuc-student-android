package com.tooxtox.cafuc

import java.net.URI

/** 把教务内网链接改写到当前使用的教务网关，保留路径和查询参数。 */
object JwptUrl {
    fun accessible(url: String, base: String): String {
        return try {
            val u = URI(url)
            val host = u.host.orEmpty().lowercase()
            if (host != "jwpt.cafuc.edu.cn" && !host.startsWith("jwpt-")) return url
            val gateway = URI(base)
            val port = if (gateway.port > 0) ":${gateway.port}" else ""
            buildString {
                append(gateway.scheme).append("://").append(gateway.host).append(port)
                append(u.rawPath.orEmpty())
                u.rawQuery?.let { append('?').append(it) }
                u.rawFragment?.let { append('#').append(it) }
            }
        } catch (_: Exception) {
            url
        }
    }
}
