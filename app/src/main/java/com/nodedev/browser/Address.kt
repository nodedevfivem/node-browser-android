package com.nodedev.browser

import java.net.URLEncoder

/** Turns what was typed into an address or a search. Plain Kotlin, so it can be unit tested. */
object Address {
    private val link = Regex("""(?<![\w@])(?:https?://|www\.)[^\s<>"'\[\]{}]+""", RegexOption.IGNORE_CASE)

    fun links(text: String): List<String> = link.findAll(text).map { it.value.trimEnd('.', ',', ';', ':', '!', '?', ')') }
        .map { if (it.startsWith("www.", true)) "https://$it" else it }.filter { Address.toUrl(it) != null }.distinct().take(12).toList()

    const val HOME = "node:home"

    class Engine(val id: String, val name: String, val query: String)

    val engines = listOf(
        Engine("google", "Google", "https://www.google.com/search?q="),
        Engine("bing", "Bing", "https://www.bing.com/search?q="),
        Engine("duckduckgo", "DuckDuckGo", "https://duckduckgo.com/?q="),
        Engine("brave", "Brave Search", "https://search.brave.com/search?q="),
    )

    private val ipv4 = Regex("""(\d{1,3}\.){3}\d{1,3}""")
    private val hostName = Regex("""([\p{L}\p{N}_]([\p{L}\p{N}_-]*[\p{L}\p{N}_])?\.)+([\p{L}]{2,}|xn--[a-zA-Z0-9-]+)\.?""")

    /** Endings people search for ("node.js", "server.lua") that are not real web endings. */
    private val fileEndings = setOf(
        "js", "ts", "lua", "cpp", "css", "html", "htm", "php", "json", "xml", "txt", "exe", "dll",
        "apk", "jar", "java", "kt", "cfg", "ini", "yml", "yaml", "log", "bat", "jpg", "jpeg", "png", "gif", "pdf", "docx", "xlsx",
    )

    /** The web address for this text, or null when it should be searched instead. */
    fun toUrl(input: String): String? {
        val text = input.trim()
        if (text.isEmpty() || text.any { it.isWhitespace() }) return null
        val lower = text.lowercase()
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return if (text.substringAfter("://").trimStart('/').isEmpty()) null else text
        }
        if (lower == "about:blank") return "about:blank"
        val authority = text.substringBefore('/').substringBefore('?').substringBefore('#')
        if ('@' in authority) return null // an email address, not a site
        val host = authority.substringBefore(':')
        val port = authority.substringAfter(':', "")
        if (':' in authority && (port.isEmpty() || port.length > 5 || port.any { !it.isDigit() } || port.toInt() !in 1..65535)) return null
        if (host.equals("localhost", true)) return "http://$text"
        if (ipv4.matches(host)) return if (host.split('.').all { it.toInt() <= 255 }) "http://$text" else null
        if (!hostName.matches(host)) return null
        val ending = host.trimEnd('.').substringAfterLast('.').lowercase()
        if (ending in fileEndings && authority == text) return null
        return "https://$text"
    }

    fun search(text: String, engineId: String): String {
        val engine = engines.firstOrNull { it.id == engineId } ?: engines[0]
        return engine.query + URLEncoder.encode(text.trim(), "UTF-8")
    }

    fun resolve(input: String, engineId: String) = toUrl(input) ?: search(input, engineId)

    /** Short host shown in the address bar. */
    fun host(url: String): String {
        val rest = url.substringAfter("://", "")
        if (rest.isEmpty()) return url
        return rest.substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@').removePrefix("www.")
    }

    /** The site without its port, which is how NODE Shield knows it. */
    fun site(url: String): String {
        val h = host(url).lowercase()
        return if (h.startsWith("[")) h.substringBefore(']') + "]" else h.substringBefore(':')
    }

    /** What the address bar shows for this page. */
    fun shown(url: String) = if (url.startsWith("moz-extension:")) "Extension page" else host(url)

    fun isWeb(url: String?) = url != null && (url.startsWith("http://", true) || url.startsWith("https://", true))
}

/** Picks a safe file name for a download. */
object FileNames {
    private val star = Regex("""filename\*\s*=\s*([\w-]+)'[^']*'([^;\s]+)""", RegexOption.IGNORE_CASE)
    private val quoted = Regex("""filename\s*=\s*"((?:\\.|[^"\\])*)"""", RegexOption.IGNORE_CASE)
    private val plain = Regex("""filename\s*=\s*([^;"]+)""", RegexOption.IGNORE_CASE)

    fun fromDisposition(header: String?): String? {
        if (header.isNullOrBlank()) return null
        star.find(header)?.let { m ->
            runCatching { java.net.URLDecoder.decode(m.groupValues[2].replace("+", "%2B"), m.groupValues[1]) }
                .getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
        }
        quoted.find(header)?.let { return it.groupValues[1].replace(Regex("""\\(.)"""), "$1") }
        return plain.find(header)?.groupValues?.get(1)?.trim()
    }

    fun fromUrl(url: String): String? {
        if (!Address.isWeb(url)) return null
        val path = url.substringAfter("://").substringBefore('?').substringBefore('#')
        if ('/' !in path) return null
        val last = path.substringAfterLast('/')
        return runCatching { java.net.URLDecoder.decode(last.replace("+", "%2B"), "UTF-8") }.getOrDefault(last).ifBlank { null }
    }

    fun clean(name: String?): String {
        var n = (name ?: "").replace('\\', '/').substringAfterLast('/')
        n = n.filter { it.code >= 32 && it.code != 127 && it !in ":*?\"<>|" && it !in '\u202A'..'\u202E' && it !in '\u2066'..'\u2069' }
        n = n.trim().trimStart('.').trimEnd('.', ' ')
        if (n.length > 120) {
            val dot = n.lastIndexOf('.')
            val ext = if (dot > 0 && n.length - dot <= 12) n.substring(dot) else ""
            n = n.take(120 - ext.length) + ext
        }
        return n.ifBlank { "download" }
    }

    fun choose(disposition: String?, url: String, extensionFor: (String) -> String?, mime: String?): String {
        val name = clean(fromDisposition(disposition) ?: fromUrl(url))
        if ('.' in name || mime.isNullOrBlank()) return name
        val ext = extensionFor(mime.substringBefore(';').trim().lowercase()) ?: return name
        return "$name.$ext"
    }
}
