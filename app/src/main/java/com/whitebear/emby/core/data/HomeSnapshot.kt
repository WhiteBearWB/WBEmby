package com.whitebear.emby.core.data

import com.whitebear.emby.core.model.ItemDto
import java.io.File
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 快照格式版本：盘上版本对不上就整份丢弃，绝不按老格式硬解一份半成品画面。 */
const val HOME_SNAPSHOT_VERSION = 1

/** 落盘上限：200KB。超过这个体积的快照不写，也不读。 */
const val HOME_SNAPSHOT_MAX_BYTES = 200 * 1024

/** 快照文件名（放在 app 的 filesDir 下，跟着卸载一起消失）。 */
const val HOME_SNAPSHOT_FILE_NAME = "home_snapshot.json"

private const val HOME_SNAPSHOT_TEMP_SUFFIX = ".tmp"

private val homeSnapshotJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = false
}

/**
 * 一个库的内容行：库本身存在 [HomeSnapshot.libraries] 里，这里只留库 id + 行内容，
 * 同一个库不重复序列化一遍（快照体积因此只有一半）。
 */
@Serializable
data class HomeSnapshotRow(
    @SerialName("libraryId") val libraryId: String,
    @SerialName("items") val items: List<ItemDto> = emptyList(),
)

/**
 * 首页首屏快照（C1）：继续观看 / 我的媒体（库卡行）/ 最新添加 + 各库内容行。
 *
 * 只装"首屏要画的东西"：冷启动时先用它渲染，再让 HomeScreen 照旧后台刷新，
 * 于是首帧不再是骨架行、焦点有锚点，网络回包只决定"要不要换内容"。
 *
 * 纯数据 + 不可变列表 → 两份快照可以直接用 == 判断"内容没变"（沿首页现有的"相等不重写"）。
 * 不依赖任何 Android 类型，盘上读写与编解码都在这里，能在纯 JVM 单测里钉住。
 */
@Serializable
data class HomeSnapshot(
    @SerialName("version") val version: Int = HOME_SNAPSHOT_VERSION,
    /** 快照归属（见 [homeSnapshotOwner]）：换了账号 / 服务器就不认这份快照。 */
    @SerialName("owner") val owner: String = "",
    @SerialName("libraries") val libraries: List<ItemDto> = emptyList(),
    @SerialName("resume") val resume: List<ItemDto> = emptyList(),
    @SerialName("latest") val latest: List<ItemDto> = emptyList(),
    @SerialName("rows") val rows: List<HomeSnapshotRow> = emptyList(),
)

/** 快照在 [dir] 下的文件。 */
fun homeSnapshotFile(dir: File): File = File(dir, HOME_SNAPSHOT_FILE_NAME)

/**
 * 快照归属：`<apiBase>|<userId>`。
 *
 * 换服务器 / 换账号之后上一份快照必须作废：冷启动把**上一个账号**的继续观看和最新添加画在屏幕上，
 * 比闪一次骨架糟得多。空 session（还没登录）给空串，配上一个空串的快照本来就是"没有内容"。
 */
fun homeSnapshotOwner(session: Session?): String =
    if (session == null) "" else session.apiBase + "|" + session.userId

/**
 * 三块基础行 + 各库内容行 → 一份快照。
 *
 * 空行不写（和 [com.whitebear.emby.ui.screens.home.buildHomeRows] 里"空行不生成"同一个口径），
 * 库里那么多空行只会把 200KB 的额度白吃掉。
 */
fun homeSnapshotOf(
    libraries: List<ItemDto>,
    resume: List<ItemDto>,
    latest: List<ItemDto>,
    libraryRows: List<Pair<ItemDto, List<ItemDto>>>,
    owner: String = "",
): HomeSnapshot = HomeSnapshot(
    owner = owner,
    libraries = libraries,
    resume = resume,
    latest = latest,
    rows = libraryRows
        .filter { it.second.isNotEmpty() }
        .map { HomeSnapshotRow(libraryId = it.first.id, items = it.second) },
)

/**
 * 快照 → 库内容行：按 libraryId 回连 [HomeSnapshot.libraries] 里那个库。
 *
 * 连不上的行（库被删了 / 服务器换了）整行丢掉：行模型要的是"库 + 内容"成对出现，
 * 只剩内容的话首页会多出一行没有来源、也没有"查看全部"目标的孤儿行。
 */
fun libraryRowsOf(snapshot: HomeSnapshot): List<Pair<ItemDto, List<ItemDto>>> {
    if (snapshot.rows.isEmpty()) return emptyList()
    val byId = HashMap<String, ItemDto>(snapshot.libraries.size)
    for (library in snapshot.libraries) byId[library.id] = library
    val rows = ArrayList<Pair<ItemDto, List<ItemDto>>>(snapshot.rows.size)
    for (row in snapshot.rows) {
        if (row.items.isEmpty()) continue
        val library = byId[row.libraryId] ?: continue
        rows += library to row.items
    }
    return rows
}

/** 编码成 JSON 字节；超过 [HOME_SNAPSHOT_MAX_BYTES] 返回 null（宁可不写，也不写一份读不回来的文件）。 */
fun encodeHomeSnapshot(snapshot: HomeSnapshot): ByteArray? {
    val text = runCatching { homeSnapshotJson.encodeToString(snapshot) }.getOrNull() ?: return null
    val bytes = text.encodeToByteArray()
    return if (bytes.size > HOME_SNAPSHOT_MAX_BYTES) null else bytes
}

/**
 * 解码；坏 JSON / 版本对不上 / 超过上限一律 null。
 *
 * 调用方的语义是"没有快照就用骨架"：给 null 比给半份数据安全——半份数据会让首页画出
 * 一半有内容、一半空白的布局，用户还得再看一次刷新把它填满。
 */
fun decodeHomeSnapshot(bytes: ByteArray): HomeSnapshot? {
    if (bytes.isEmpty() || bytes.size > HOME_SNAPSHOT_MAX_BYTES) return null
    val snapshot = runCatching { homeSnapshotJson.decodeFromString<HomeSnapshot>(bytes.decodeToString()) }
        .getOrNull() ?: return null
    if (snapshot.version != HOME_SNAPSHOT_VERSION) return null
    return snapshot
}

/** 读盘；文件不存在 / 超上限 / 读失败 → null。 */
fun readHomeSnapshot(file: File): HomeSnapshot? {
    val length = runCatching { file.length() }.getOrDefault(0L)
    if (length <= 0L || length > HOME_SNAPSHOT_MAX_BYTES) return null
    val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
    return decodeHomeSnapshot(bytes)
}

/**
 * 落盘（IO 线程调用）。先写同目录的临时文件再改名：进程在下写途中被杀，
 * 盘上要么是上一份完整快照、要么没有，不会出现一份截断的 JSON 被当成快照读回来。
 *
 * @return 是否真的写成功了（超上限 / 磁盘满 / 改名失败都是 false，调用方不需要区别对待）。
 */
fun writeHomeSnapshot(file: File, snapshot: HomeSnapshot): Boolean {
    val bytes = encodeHomeSnapshot(snapshot) ?: return false
    val temp = File(file.parentFile, file.name + HOME_SNAPSHOT_TEMP_SUFFIX)
    val ok = runCatching {
        file.parentFile?.mkdirs()
        temp.writeBytes(bytes)
        // 目标已存在时 renameTo 在部分文件系统上直接失败，先删掉旧的再接手这个名字。
        if (file.exists()) file.delete()
        temp.renameTo(file)
    }.getOrDefault(false)
    if (!ok) runCatching { temp.delete() }
    return ok
}
