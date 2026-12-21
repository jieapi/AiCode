package com.aicode.feature.agent.domain.session.external

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

/**
 * 外部会话被动订阅的一条增量：稳定消息 ID 的完整快照（正文可以是累积中的内容），
 * [cursor] 是插件提供的顺序游标，仅用于断流重连，宿主不解释其结构。
 */
data class ExternalSessionWatchEvent(
    val message: ExternalSessionMessage,
    val cursor: JsonElement? = null
)

/** [ExternalSessionWatchState] 应用一条 upsert 的结果。 */
enum class ExternalSessionWatchApply {
    ADDED,
    UPDATED,
    DUPLICATE,
    /** 该 cursor 已应用过，丢弃重复事件，避免旧正文覆盖新正文。 */
    REPLAYED,
    /** 被动新增/正文累计超过预算，调用方应重新取快照并重接。 */
    OVER_BUDGET,
    /** 消息 ID 为空；订阅侧不允许用分页兜底 ID。 */
    INVALID,
    /** epoch 已过期（已取消、已切换会话或已重启订阅）。 */
    STALE
}

/**
 * 外部会话消息的有序窗口：快照、向前分页和被动 upsert 共用同一个 epoch 与同一份消息表。
 *
 * - 按首次出现顺序保存，同 ID 的 upsert 原位替换正文（允许累积中的快照）；
 * - 重复 ID 不会新增行，快照内重复 ID 以最后一次为准；
 * - 向前分页只把窗口中不存在的旧消息插到头部，已存在项保留被动流里的更新；
 * - 用户主动分页不受订阅预算影响；预算只约束两次快照之间的被动更新条数与累计正文，
 *   超限返回 [ExternalSessionWatchApply.OVER_BUDGET]，由调用方重取快照而不是静默淘汰历史。
 *
 * epoch 由 [beginEpoch] 产生，[invalidate] 后旧快照、旧分页与旧订阅块的迟到结果都会被拒绝，
 * 调用方不再只依赖“当前会话 ID 相同”判断结果归属。
 */
class ExternalSessionWatchState(
    val sourceKey: String,
    val sessionId: String,
    private val maxPassiveUpdates: Int = DEFAULT_MAX_PASSIVE_UPDATES,
    private val maxPassiveChars: Int = DEFAULT_MAX_PASSIVE_CHARS
) {

    init {
        require(maxPassiveUpdates > 0) { "maxPassiveUpdates must be positive" }
        require(maxPassiveChars > 0) { "maxPassiveChars must be positive" }
    }

    val id: String = ExternalSessionSummary.compositeId(sourceKey, sessionId)

    private val lock = Any()
    private val order = ArrayList<String>()
    private val messagesById = LinkedHashMap<String, ExternalSessionMessage>()
    private val seenCursors = LinkedHashSet<String>()
    private val watchUpdatedIds = HashSet<String>()
    private var lastCursor: JsonElement? = null
    private var epoch: Long = 0L
    private var passiveUpdates: Int = 0
    private var passiveChars: Int = 0

    /** 开始一轮快照/分页/订阅更新；此前发出的 epoch 全部失效。 */
    fun beginEpoch(): Long = synchronized(lock) {
        epoch += 1
        watchUpdatedIds.clear()
        epoch
    }

    /** 取消当前会话的全部在途更新，并让已发出的 epoch 失效。 */
    fun invalidate() {
        synchronized(lock) {
            epoch += 1
            watchUpdatedIds.clear()
        }
    }

    fun isCurrent(epoch: Long): Boolean = synchronized(lock) { this.epoch == epoch }

    fun currentEpoch(): Long = synchronized(lock) { epoch }

    fun lastCursor(): JsonElement? = synchronized(lock) { lastCursor }

    fun messages(): List<ExternalSessionMessage> = synchronized(lock) {
        order.mapNotNull { messagesById[it] }
    }

    /**
     * 用最新历史快照更新窗口。首次打开时 [preserveExisting] 为 false，整体替换；
     * 重连/本机轮次结束后的补拉使用 true，保留用户已向前翻得的更早页面，并且不覆盖
     * 快照读取期间已由被动流更新过的同 ID 正文。
     * 快照未给出 `watchCursor` 时清空旧游标，避免拿过期游标盲目续接；返回 false 表示
     * epoch 已过期，调用方应丢弃结果。
     */
    fun applySnapshot(
        epoch: Long,
        messages: List<ExternalSessionMessage>,
        watchCursor: JsonElement? = null,
        preserveExisting: Boolean = false
    ): Boolean = synchronized(lock) {
        if (this.epoch != epoch) return false
        if (!preserveExisting) {
            order.clear()
            messagesById.clear()
            seenCursors.clear()
        }
        passiveUpdates = 0
        passiveChars = 0
        messages.forEach { message ->
            if (message.id.isBlank()) return@forEach
            if (preserveExisting && message.id in watchUpdatedIds) return@forEach
            putLocked(message)
        }
        watchUpdatedIds.clear()
        lastCursor = watchCursor?.takeUnless { it is JsonNull }
        lastCursor?.let { rememberCursor(it.toString()) }
        true
    }

    /** 本地消息编辑/删除/回滚后的乐观窗口替换；保留当前 epoch 与游标。 */
    fun applyLocalReplace(epoch: Long, messages: List<ExternalSessionMessage>): Boolean = synchronized(lock) {
        if (this.epoch != epoch) return false
        val nextOrder = ArrayList<String>(messages.size)
        val nextById = LinkedHashMap<String, ExternalSessionMessage>()
        for (message in messages) {
            if (message.id.isBlank()) continue
            if (!nextById.containsKey(message.id)) nextOrder.add(message.id)
            nextById[message.id] = message
        }
        order.clear()
        order.addAll(nextOrder)
        messagesById.clear()
        messagesById.putAll(nextById)
        true
    }

    /** 合并更早的一页历史；已存在的 ID 保留窗口中的较新正文。 */
    fun applyOlderPage(epoch: Long, messages: List<ExternalSessionMessage>): Boolean =
        synchronized(lock) {
            if (this.epoch != epoch) return false
            val unknownIds = ArrayList<String>(messages.size)
            messages.forEach { message ->
                if (message.id.isBlank() || messagesById.containsKey(message.id)) return@forEach
                messagesById[message.id] = message
                unknownIds += message.id
            }
            if (unknownIds.isNotEmpty()) {
                order.addAll(0, unknownIds)
            }
            true
        }

    /** upsert 一条消息；正文允许是累积中的快照，同 ID 原位更新。 */
    fun applyUpsert(epoch: Long, event: ExternalSessionWatchEvent): ExternalSessionWatchApply =
        synchronized(lock) {
            if (this.epoch != epoch) return ExternalSessionWatchApply.STALE
            val message = event.message
            if (message.id.isBlank()) return ExternalSessionWatchApply.INVALID
            val cursor = event.cursor?.takeUnless { it is JsonNull }
            val cursorKey = cursor?.toString()
            val previous = messagesById[message.id]

            if (previous != null && cursorKey != null && cursorKey in seenCursors) {
                return if (previous == message) {
                    ExternalSessionWatchApply.DUPLICATE
                } else {
                    ExternalSessionWatchApply.REPLAYED
                }
            }

            val result = when {
                previous == null -> ExternalSessionWatchApply.ADDED
                previous == message -> ExternalSessionWatchApply.DUPLICATE
                else -> ExternalSessionWatchApply.UPDATED
            }
            val countsTowardBudget = result == ExternalSessionWatchApply.ADDED ||
                result == ExternalSessionWatchApply.UPDATED
            val messageChars = message.toString().length
            if (countsTowardBudget &&
                (passiveUpdates + 1 > maxPassiveUpdates ||
                    passiveChars + messageChars > maxPassiveChars)
            ) {
                return ExternalSessionWatchApply.OVER_BUDGET
            }

            when (result) {
                ExternalSessionWatchApply.ADDED -> {
                    messagesById[message.id] = message
                    order += message.id
                }
                ExternalSessionWatchApply.UPDATED -> messagesById[message.id] = message
                else -> Unit
            }
            if (countsTowardBudget) {
                passiveUpdates += 1
                passiveChars += messageChars
                watchUpdatedIds += message.id
            }
            if (cursor != null) {
                lastCursor = cursor
                if (cursorKey != null) rememberCursor(cursorKey)
            }
            result
        }

    private fun putLocked(message: ExternalSessionMessage) {
        if (messagesById.put(message.id, message) == null) {
            order += message.id
        }
    }

    private fun rememberCursor(cursorKey: String) {
        seenCursors += cursorKey
        while (seenCursors.size > MAX_SEEN_CURSORS) {
            seenCursors.remove(seenCursors.first())
        }
    }

    companion object {
        const val DEFAULT_MAX_PASSIVE_UPDATES = 2048
        const val DEFAULT_MAX_PASSIVE_CHARS = 4 * 1024 * 1024
        const val MAX_SEEN_CURSORS = 8192
    }
}
