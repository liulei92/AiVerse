package com.aiverse.feature.agent.presentation.input

import android.content.Context
import com.aiverse.feature.agent.domain.session.ChatDraftPort
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * 输入框文本草稿存储：按会话持久化到磁盘，并让插件宿主等非 presentation 模块能直接读取当前内存草稿。
 * 逐字输入仍按防抖批量落盘，避免每次按键都写 SharedPreferences。
 */
@Singleton
class ChatDraftStore @Inject constructor(
    @param:ApplicationContext private val context: Context
) : ChatDraftPort {
    private companion object {
        const val PREFS_NAME = "agent_input_drafts"
        const val PERSIST_DEBOUNCE_MS = 400L
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val pending = mutableMapOf<String, String?>()
    private var persistJob: Job? = null

    private val _inputDrafts = MutableStateFlow<Map<String, String>>(
        prefs.all.mapNotNull { (k, v) ->
            (v as? String)?.takeIf { it.isNotEmpty() }?.let { k to it }
        }.toMap()
    )
    val inputDrafts: StateFlow<Map<String, String>> = _inputDrafts.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    fun inputDraft(currentSessionId: StateFlow<String?>): Flow<String> = currentSessionId
        .flatMapLatest { id ->
            if (id == null) flowOf("") else _inputDrafts.map { it[id].orEmpty() }
        }

    override fun getText(sessionId: String): String = _inputDrafts.value[sessionId].orEmpty()

    /** 更新内存草稿并安排防抖落盘。 */
    fun updateText(sessionId: String, text: String) {
        if (text.isEmpty()) {
            _inputDrafts.value = _inputDrafts.value - sessionId
        } else {
            _inputDrafts.value = _inputDrafts.value + (sessionId to text)
        }
        synchronized(lock) {
            pending[sessionId] = text.ifEmpty { null }
            persistJob?.cancel()
            persistJob = scope.launch {
                delay(PERSIST_DEBOUNCE_MS)
                flushPendingLocked()
            }
        }
    }

    /** 立即清空指定会话草稿并落盘。 */
    fun clearText(sessionId: String) {
        _inputDrafts.value = _inputDrafts.value - sessionId
        synchronized(lock) {
            pending.remove(sessionId)
            prefs.edit().remove(sessionId).apply()
        }
    }

    /** 把尚未落盘的草稿立即写入磁盘。 */
    fun flushPending() {
        synchronized(lock) {
            persistJob?.cancel()
            persistJob = null
            flushPendingLocked()
        }
    }

    private fun flushPendingLocked() {
        if (pending.isEmpty()) return
        val writes = pending.toMap()
        pending.clear()
        val editor = prefs.edit()
        writes.forEach { (id, text) ->
            if (text.isNullOrEmpty()) editor.remove(id) else editor.putString(id, text)
        }
        editor.apply()
    }
}
