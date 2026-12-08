package com.whitebear.emby.ui.nav

object Routes {
    const val SERVERS = "servers"

    /**
     * 连接页（添加服务器）的目的地；`add=true` 表示"用户主动点了「添加服务器」"。
     *
     * 这个标记专门用来区分"添加服务器"和"冷启动落到连接页"：连接页里有一条"已登录就直接进首页"的
     * 自动跳转（会话存在时立刻回调 onAlreadyLoggedIn），而「添加服务器」恰恰是在**已有会话**时点的
     * ——没有这个标记，用户一点就被弹回首页外的当前服务器，看起来像"添加服务器"被解析成了"选中当前
     * 服务器"。
     */
    const val CONNECT = "connect?add={add}"

    /** 连接页的裸路径：不带参数时由 [CONNECT] 的默认值兜住（`add=false`）。 */
    private const val CONNECT_NO_ARG = "connect"

    /**
     * 连接页路由；[adding] = true（默认）表示"用户主动添加服务器"。
     * 默认值就是「添加服务器」按钮要的那一支，见 [CONNECT]。
     */
    fun connect(adding: Boolean = true): String = if (adding) "$CONNECT_NO_ARG?add=true" else CONNECT_NO_ARG

    const val LOGIN = "login?address={address}&user={user}&pass={pass}"
    const val HOME = "home"
    const val FAVORITES = "favorites"
    const val SEARCH = "search"
    const val SETTINGS = "settings"
    const val LIBRARY = "library/{libraryId}?title={title}&collectionType={collectionType}"

    /**
     * 详情页路由；`episodeId` 是"从哪一集进来的"（可空）。
     *
     * 继续观看那一行点的是**某一集**，而详情页只拿到 seriesId —— 于是详情页只能按"默认季"猜，
     * 曾经因此把 S1E1 播成 S0E1（S0 特别篇 indexNumber=0，永远排第一）。带上这一集的 id
     * 之后详情页可以按该集的 seasonId 定季、并把播放目标定成该集。
     *
     * 写成可选 Query 参数：老路径 `detail/{itemId}` 仍能匹配（缺省空串），不会让旧调用点失效。
     */
    const val DETAIL = "detail/{itemId}?episodeId={episodeId}"
    const val PERSON = "person/{personId}?name={name}"
    const val PLAYER = "player/{itemId}?resumeTicks={resumeTicks}"

    /**
     * @param username optional credentials carried back from a QR code; omitted from the route when
     *   blank, so the plain "type the address yourself" path is byte-for-byte what it always was.
     */
    fun login(address: String, username: String = "", password: String = ""): String = buildString {
        append("login?address=").append(java.net.URLEncoder.encode(address, "UTF-8"))
        if (username.isNotEmpty()) append("&user=").append(java.net.URLEncoder.encode(username, "UTF-8"))
        if (password.isNotEmpty()) append("&pass=").append(java.net.URLEncoder.encode(password, "UTF-8"))
    }

    fun library(libraryId: String, title: String, collectionType: String?): String =
        "library/$libraryId?title=${java.net.URLEncoder.encode(title, "UTF-8")}&collectionType=${collectionType ?: ""}"

    /** 不带 `episodeId` 时与改前逐字节相同（老调用点 / 老深链原样可用）。 */
    fun detail(itemId: String, episodeId: String? = null): String =
        if (episodeId.isNullOrBlank()) {
            "detail/$itemId"
        } else {
            "detail/$itemId?episodeId=" + java.net.URLEncoder.encode(episodeId, "UTF-8")
        }

    fun person(personId: String, name: String): String =
        "person/$personId?name=${java.net.URLEncoder.encode(name, "UTF-8")}"

    fun player(itemId: String, resumeTicks: Long): String = "player/$itemId?resumeTicks=$resumeTicks"
}