package me.bmax.apatch.dsh

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList

/**
 * 一条下载记录（v3.5.0 #13）。
 *
 * @property downloadId DownloadManager 的 id；blob:/data: 那条路没有它，为 -1
 * @property fileName 文件名（只取 basename，不含目录）
 * @property url 来源地址；blob: 下载记 `blob:<mime>` 这样的可读描述
 * @property mime MIME 类型
 * @property createdAt 入队/写入时刻（毫秒）
 * @property state 进行中 / 已完成 / 失败
 * @property localUri 完成后的 content:// URI（可直接交给系统打开）；未完成为空串
 */
data class DownloadRecord(
    val downloadId: Long,
    val fileName: String,
    val url: String,
    val mime: String,
    val createdAt: Long,
    val state: State,
    val localUri: String = "",
) {
    enum class State(val id: String) {
        RUNNING("running"),
        DONE("done"),
        FAILED("failed");

        companion object {
            fun of(id: String?): State = entries.firstOrNull { it.id == id } ?: RUNNING
        }
    }
}

/**
 * 下载记录存储（v3.5.0 #13）。
 *
 * ## 为什么需要它
 *
 * 改造前：startHttpDownload() 把请求交给系统 DownloadManager，弹一句 toast，**就结束了**。
 * blob: 那条路更彻底 —— 文件写完直接跳系统分享，什么痕迹都不留。
 * 于是用户在应用里**看不到自己下过什么**，只能去文件管理器翻 Download/DSH-Folk。
 *
 * ## 为什么自己记一份，而不是只查 DownloadManager
 *
 * DownloadManager 里**没有 blob:/data: 下载**：那类内容不进网络栈，是我们自己写盘的。
 * 而 #13 明确要求「与 blob:/data: 下载写同一数据源」。所以必须有一份自己的记录，
 * 把两条路汇到一起。
 *
 * ## 为什么用内存 + 快照列表，不落盘
 *
 * 下载记录是**会话级**的辅助信息：用户真正要的文件在 Download/DSH-Folk 里，
 * 不依赖这份记录存在。落盘会带来「记录说下过、文件已被删」的幽灵态，
 * 还要处理迁移与清理。当前需求（下载记录页实时可见）用内存足够。
 *
 * 若要跨进程/跨启动保留，把 records 换成持久化实现即可 —— 调用方只依赖下面几个函数。
 */
object DownloadRecordStore {

    /**
     * 全部记录，**新的在前**。
     *
     * 用 SnapshotStateList：下载记录页要随增删实时重组（用户停在那一页时
     * 正好下完一个文件，列表必须自己更新）。
     */
    val records: SnapshotStateList<DownloadRecord> = mutableStateListOf()

    /**
     * 记一条「已入队」的下载。
     *
     * 由 startHttpDownload() 在 enqueue **成功后**调用 —— 失败的不记，
     * 否则列表里会出现一条永远不动的「进行中」。
     */
    fun addRunning(
        downloadId: Long,
        fileName: String,
        url: String,
        mime: String,
    ) {
        records.add(
            0,
            DownloadRecord(
                downloadId = downloadId,
                fileName = fileName,
                url = url,
                mime = mime,
                createdAt = System.currentTimeMillis(),
                state = DownloadRecord.State.RUNNING,
            ),
        )
    }

    /**
     * 回写完成状态。
     *
     * 按 downloadId 找 —— **不要按文件名**：用户可能连点两次同一个链接，
     * 文件名相同但 downloadId 不同，按名字找会把第一条的状态改错。
     *
     * @param localUri DownloadManager 给的 content:// URI（可交给系统打开）
     */
    fun markDone(downloadId: Long, localUri: String) {
        updateByDownloadId(downloadId) {
            it.copy(state = DownloadRecord.State.DONE, localUri = localUri)
        }
    }

    /** 回写失败状态。 */
    fun markFailed(downloadId: Long) {
        updateByDownloadId(downloadId) { it.copy(state = DownloadRecord.State.FAILED) }
    }

    /**
     * 记一条 blob:/data: 下载（没有 downloadId）。
     *
     * 这类下载是同步写盘，写完就是完成态 —— 不存在「进行中」。
     */
    fun addLocalDone(fileName: String, mime: String, localUri: String) {
        records.add(
            0,
            DownloadRecord(
                downloadId = -1L,
                fileName = fileName,
                url = "blob:" + mime,
                mime = mime,
                createdAt = System.currentTimeMillis(),
                state = DownloadRecord.State.DONE,
                localUri = localUri,
            ),
        )
    }

    /** 清空（设置页的「清除下载记录」用；不删文件）。 */
    fun clear() {
        records.clear()
    }

    private inline fun updateByDownloadId(
        downloadId: Long,
        crossinline transform: (DownloadRecord) -> DownloadRecord,
    ) {
        val i = records.indexOfFirst { it.downloadId == downloadId }
        if (i < 0) return
        records[i] = transform(records[i])
    }
}