package com.whitebear.emby.core.data

import java.io.File
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 搜索历史最多记这么多条（去重后，最新的在最前）。 */
const val SEARCH_HISTORY_MAX = 20

/** 历史文件上限：20 条查询连 8KB 都用不到，留 32KB 是给"有人手改过这个文件"的余量。 */
const val SEARCH_HISTORY_MAX_BYTES = 32 * 1024

/** 历史文件名（filesDir 下，跟卸载一起消失）。 */
const val SEARCH_HISTORY_FILE_NAME = "search_history.json"

private const val SEARCH_HISTORY_VERSION = 1
private const val SEARCH_HISTORY_TEMP_SUFFIX = ".tmp"

private val searchHistoryJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = false
}

@Serializable
private data class SearchHistoryFileDto(
    @SerialName("version") val version: Int = SEARCH_HISTORY_VERSION,
    @SerialName("terms") val terms: List<String> = emptyList(),
)

/**
 * 去重键：去掉首尾空白 + 忽略大小写。
 *
 * 中文查询没差别，拉丁字母上"avatar"/"Avatar"算同一条——否则用户改个大小写重搜一次，
 * 历史里就多出一条看起来一模一样的记录。
 */
private fun historyKey(term: String): String = term.trim().lowercase()

/**
 * 规整：去空、按 [historyKey] 去重（保留最先出现的那一个的写法）、最多 [max] 条。
 * 顺序就是展示顺序（最新的在最前），这里不再重排。
 */
fun sanitizeSearchHistory(terms: List<String>, max: Int = SEARCH_HISTORY_MAX): List<String> {
    if (max <= 0) return emptyList()
    val out = ArrayList<String>(minOf(terms.size, max))
    val seen = HashSet<String>(terms.size)
    for (raw in terms) {
        val term = raw.trim()
        if (term.isEmpty()) continue
        if (!seen.add(historyKey(term))) continue
        out += term
        if (out.size >= max) break
    }
    return out
}

/**
 * 记一条查询：放到最前、同一条只留最新那次、上限 [max] 条。
 *
 * 空白查询不记（用户按「确定」时输入框可能是空的）；写入后仍然是"最新在前"。
 */
fun pushSearchHistory(terms: List<String>, term: String, max: Int = SEARCH_HISTORY_MAX): List<String> {
    val trimmed = term.trim()
    if (trimmed.isEmpty()) return sanitizeSearchHistory(terms, max)
    return sanitizeSearchHistory(listOf(trimmed) + terms, max)
}

/** 删一条：同一个 key 的记录一起删（大小写不同也算同一条）。 */
fun removeSearchHistoryEntry(terms: List<String>, term: String): List<String> {
    val key = historyKey(term)
    return terms.filter { historyKey(it) != key }
}

/** 编码成 JSON 文本（写盘前先规整一次，盘上永远不会出现超过 [SEARCH_HISTORY_MAX] 条）。 */
fun encodeSearchHistory(terms: List<String>): String =
    searchHistoryJson.encodeToString(SearchHistoryFileDto(terms = sanitizeSearchHistory(terms)))

/** 解码：空文本 / 坏 JSON / 版本对不上 → 空历史（宁可没有历史，也不显示一堆脏查询）。 */
fun decodeSearchHistory(text: String): List<String> {
    if (text.isBlank()) return emptyList()
    val dto = runCatching { searchHistoryJson.decodeFromString<SearchHistoryFileDto>(text) }.getOrNull()
        ?: return emptyList()
    if (dto.version != SEARCH_HISTORY_VERSION) return emptyList()
    return sanitizeSearchHistory(dto.terms)
}

/** 历史文件在 [dir] 下的位置。 */
fun searchHistoryFile(dir: File): File = File(dir, SEARCH_HISTORY_FILE_NAME)

/** 读盘；文件不存在 / 超上限 / 读失败 → 空历史。 */
fun readSearchHistory(file: File): List<String> {
    val length = runCatching { file.length() }.getOrDefault(0L)
    if (length <= 0L || length > SEARCH_HISTORY_MAX_BYTES) return emptyList()
    val text = runCatching { file.readText() }.getOrNull() ?: return emptyList()
    return decodeSearchHistory(text)
}

/**
 * 写盘（IO 线程调用）。先写临时文件再改名：写一半被杀不会留下半份历史。
 *
 * @return 是否真的写成功了；调用方不需要区别对待（历史保存失败只影响下次启动时的列表）。
 */
fun writeSearchHistory(file: File, terms: List<String>): Boolean {
    val text = encodeSearchHistory(terms)
    val bytes = text.encodeToByteArray()
    if (bytes.isEmpty() || bytes.size > SEARCH_HISTORY_MAX_BYTES) return false
    val temp = File(file.parentFile, file.name + SEARCH_HISTORY_TEMP_SUFFIX)
    val ok = runCatching {
        file.parentFile?.mkdirs()
        temp.writeBytes(bytes)
        if (file.exists()) file.delete()
        temp.renameTo(file)
    }.getOrDefault(false)
    if (!ok) runCatching { temp.delete() }
    return ok
}

/**
 * 搜索历史的**进程内**快照（C3）。
 *
 * 搜索页一离开组合，它自己 remember 的那份列表就没了；再进来时若直接读盘，会有一个
 * "刚记的那条还没落盘"的空窗（IO 线程写+这一页重建只差几毫秒）。所以进程内先留一份：
 * 页面每次进入读这里，只有本进程第一次进入才真的读盘。
 *
 * 持久化仍然只有 [writeSearchHistory] 一条路；这里不负责写盘。
 */
object SearchHistoryCache {
    private var terms: List<String> = emptyList()
    private var loaded = false

    /** 本进程第一次调用时读盘，之后直接回内存里的那份。 */
    @Synchronized
    fun snapshot(file: File?): List<String> {
        if (!loaded) {
            terms = file?.let { readSearchHistory(it) } ?: emptyList()
            loaded = true
        }
        return terms
    }

    /** 用新的列表替换内存里那份（去重 / 单条删除 / 清空都走这里）。 */
    @Synchronized
    fun replace(next: List<String>): List<String> {
        terms = next
        loaded = true
        return terms
    }
}
