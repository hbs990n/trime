/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.phrases.sync

import android.content.Context
import com.osfans.trime.ime.phrases.PhraseManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 常用语云端备份的上传/下载。语义是单向整表覆盖，不做版本/时间比较：
 *  - 上传：本地 phrases.json 原文当附件发一封新邮件，成功后删掉文件夹里的旧邮件；
 *  - 下载：取文件夹里最新一封的附件，直接覆盖本地 phrases.json。
 *
 * 想加词条就先从云端拉下来（本地被重置成云端），加完再传上去。全程用户手动触发。
 */
object PhraseSyncManager {
    sealed interface SyncResult {
        data class Success(val message: String) : SyncResult
        data class Failure(val message: String) : SyncResult
    }

    fun interface Callback {
        fun onResult(result: SyncResult)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)

    val isRunning: Boolean get() = running.get()

    fun upload(context: Context, callback: Callback) {
        if (!running.compareAndSet(false, true)) {
            callback.onResult(SyncResult.Failure("已有同步任务在进行"))
            return
        }
        scope.launch {
            var client: PhraseImapClient? = null
            try {
                val bytes = PhraseManager.readRaw(context)
                    ?: throw IllegalStateException("本地还没有常用语可上传")

                val config = PhraseSyncConfig.load(context)
                if (!config.isUsable) throw IllegalStateException("邮箱账号没配置")

                client = PhraseImapClient(config)
                client.connect()
                client.openPhraseFolder()

                // 1. 记下旧邮件 UID，传完再删（保证云端始终只有最新一封）
                val existing = client.fetchAll().mapNotNull { client.uidOf(it) }.toSet()

                // 2. 追加一封新备份
                val msg = PhraseMailer.toMessage(client.session, config.username, bytes)
                client.append(msg)
                Timber.i("PhraseSync: 新备份已追加")

                // 3. 重连后确认刚传的附件确实在，且和本地一致；通过才删旧的
                client.reconnectAndRefresh()
                val newest = client.fetchAll().firstOrNull()
                    ?: throw IllegalStateException("上传后读不到备份邮件")
                val got = PhraseMailer.attachmentOf(newest)
                // 邮件网关（163）可能改写 transfer encoding 等，逐字节比对不可靠；
                // 改为按「解析出的词条内容一致」校验。
                val localList = PhraseManager.parseRaw(bytes)
                val cloudList = got?.let { PhraseManager.parseRaw(it) }
                if (localList == null || cloudList == null || localList != cloudList) {
                    Timber.w(
                        "PhraseSync: 上传校验未通过 本地=${bytes.size}B/${localList?.size}条 " +
                            "云端=${got?.size ?: -1}B/${cloudList?.size}条，保留云端旧邮件",
                    )
                    dispatch(callback, SyncResult.Failure("上传后校验未通过，为安全起见没有删除云端旧备份"))
                    return@launch
                }
                Timber.i("PhraseSync: 上传校验通过（内容一致），清理云端旧备份")
                client.deleteByUid(existing)

                Timber.i("PhraseSync: 上传完成，覆盖云端旧备份")
                dispatch(callback, SyncResult.Success("已上传 ${localList.size} 条常用语，云端备份已更新"))
            } catch (e: Exception) {
                Timber.w(e, "PhraseSync: 上传失败")
                dispatch(callback, SyncResult.Failure(describe(e)))
            } finally {
                client?.close()
                running.set(false)
            }
        }
    }

    fun download(context: Context, callback: Callback) {
        if (!running.compareAndSet(false, true)) {
            callback.onResult(SyncResult.Failure("已有同步任务在进行"))
            return
        }
        scope.launch {
            var client: PhraseImapClient? = null
            try {
                val config = PhraseSyncConfig.load(context)
                if (!config.isUsable) throw IllegalStateException("邮箱账号没配置")

                client = PhraseImapClient(config)
                client.connect()
                client.openPhraseFolder()

                // 取最新一封的附件
                val newest = client.fetchAll().firstOrNull()
                    ?: throw IllegalStateException("云端还没有备份")
                val bytes = PhraseMailer.attachmentOf(newest)
                    ?: throw IllegalStateException("最新一封邮件里没有有效附件")

                val count = PhraseManager.restoreRaw(context, bytes)
                    ?: throw IllegalStateException("云端附件不是有效的常用语备份")

                Timber.i("PhraseSync: 下载完成，恢复 $count 条常用语")
                dispatch(callback, SyncResult.Success("已从云端恢复 $count 条常用语，本地已覆盖"))
            } catch (e: Exception) {
                Timber.w(e, "PhraseSync: 下载失败")
                dispatch(callback, SyncResult.Failure(describe(e)))
            } finally {
                client?.close()
                running.set(false)
            }
        }
    }

    private suspend fun dispatch(callback: Callback, result: SyncResult) {
        withContext(Dispatchers.Main) { callback.onResult(result) }
    }

    private fun describe(e: Exception): String {
        val raw = e.message?.trim().orEmpty()
        return when {
            raw.isEmpty() -> e.javaClass.simpleName
            e is java.net.UnknownHostException -> "连不上服务器，请检查服务器地址和网络"
            e is java.net.SocketTimeoutException -> "连接超时，请检查网络"
            e is javax.mail.AuthenticationFailedException -> "账号或授权码错误"
            else -> raw
        }.take(120)
    }
}
