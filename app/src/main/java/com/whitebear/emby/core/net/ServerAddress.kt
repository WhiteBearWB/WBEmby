package com.whitebear.emby.core.net

import com.whitebear.emby.core.data.EmbyException

/**
 * Address normalisation and probe planning for the connect screen.
 *
 * Users type things like `192.168.1.12`, `media.example.com`, `192.168.1.12:8096/`, `http://nas/emby`
 * or `  https://media.example.com  `; every one of them has to become a usable API base.
 */
internal object ServerAddress {
    const val DEFAULT_PORT = 8096
    const val INVALID_SERVER_MESSAGE = "这不是有效的 Emby 服务器地址（未找到 System/Info/Public）"

    /** Parsed pieces of what the user typed; [bareHost] records that we filled in *everything*. */
    private data class Parsed(
        val scheme: String,
        val host: String,
        val path: String,
        val bareHost: Boolean,
    )

    private fun parse(raw: String): Parsed {
        var text = raw.trim()
        if (text.isEmpty()) throw EmbyException("请输入服务器地址")
        val hadScheme = text.contains("://")
        if (!hadScheme) text = "http://$text"
        val scheme = text.substringBefore("://").lowercase()
        if (scheme != "http" && scheme != "https") throw EmbyException("服务器地址只支持 http 或 https")
        val rest = text.substringAfter("://").replace('\\', '/').trimStart('/')
        if (rest.isEmpty()) throw EmbyException(INVALID_SERVER_MESSAGE)

        val slash = rest.indexOf('/')
        val authority = if (slash >= 0) rest.substring(0, slash) else rest
        if (authority.isEmpty()) throw EmbyException(INVALID_SERVER_MESSAGE)
        val path = if (slash >= 0) rest.substring(slash + 1).trim('/') else ""
        val explicitPort = hasExplicitPort(authority)
        return Parsed(scheme, authority, path, bareHost = !hadScheme && !explicitPort)
    }

    private fun render(parsed: Parsed): String {
        // Port written by the user wins. Otherwise: bare host already became http, http gets Emby's
        // 8096, and https keeps 443 -- a reverse proxy in front of Emby is never on 8096.
        val hostPart = when {
            hasExplicitPort(parsed.host) -> parsed.host
            parsed.scheme == "https" -> parsed.host
            else -> "${parsed.host}:$DEFAULT_PORT"
        }
        return buildString {
            append(parsed.scheme).append("://").append(hostPart)
            if (parsed.path.isNotEmpty()) append('/').append(parsed.path)
        }
    }

    /** Adds a scheme, the default port and normalises the trailing slash / sub path. */
    fun normalize(raw: String): String = render(parse(raw))

    /** `/System/Info/Public` lives either at the root or behind the classic `/emby` prefix. */
    fun candidates(normalized: String): List<String> {
        val root = normalized.trimEnd('/')
        val list = mutableListOf(root)
        if (!root.endsWith("/emby", ignoreCase = true)) list.add("$root/emby")
        return list
    }

    /**
     * The full probe chain.
     *
     * A bare host (`media.example.com`: no scheme, no port) may well be an https server behind a reverse
     * proxy, so after the `http://host:8096` pair we also try 443. Anything the user actually spelled
     * out -- a scheme or a port -- is never cross-tried: their address must not be second-guessed and we
     * will not burn requests on origins they did not ask for.
     */
    fun probeCandidates(raw: String): List<String> {
        val parsed = parse(raw)
        if (!parsed.bareHost) return candidates(render(parsed))

        // https leads: a bare public host is far more often a reverse proxy on 443 than a LAN box on
        // 8096. A LAN box still answers on candidate 3/4, which is cheap thanks to the per-candidate
        // timeout in the transport.
        val chain = candidates(render(parsed.copy(scheme = "https"))).toMutableList()
        for (candidate in candidates(render(parsed))) {
            if (candidate !in chain) chain.add(candidate)
        }
        return chain
    }

    private fun hasExplicitPort(authority: String): Boolean {
        val colon = authority.lastIndexOf(':')
        if (colon < 0) return false
        if (authority.contains('[')) return colon > authority.lastIndexOf(']')
        return authority.substring(colon + 1).toIntOrNull() != null
    }
}
