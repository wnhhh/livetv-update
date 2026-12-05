package top.yogiczy.mytv.core.data.entities.git

/**
 * git版本信息
 */
data class GitRelease(
    val version: String = "0.0.0",
    val downloadUrl: String = "",
    val description: String = "",

    /** 安装包字节数，0 表示清单里没写（旧版清单） */
    val size: Long = 0L,

    /** 安装包 SHA-256，空表示清单里没写，跳过校验 */
    val sha256: String = "",

    /** 额外下载镜像（自建服务器），下载时优先于代理地址 */
    val mirrors: List<String> = emptyList(),
)