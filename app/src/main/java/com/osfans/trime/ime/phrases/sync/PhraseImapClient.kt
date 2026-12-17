/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.phrases.sync

import com.sun.mail.imap.IMAPFolder
import com.sun.mail.imap.IMAPStore
import com.sun.mail.util.MailSSLSocketFactory
import timber.log.Timber
import java.util.Properties
import javax.mail.Flags
import javax.mail.Folder
import javax.mail.Message
import javax.mail.MessagingException
import javax.mail.Session
import javax.mail.Store

/**
 * IMAP 连接封装。逻辑参照笔记项目的 ImapClient：
 * 连接 -> 发 ID 命令（163 强制）-> 打开专用文件夹 ime_phrases。
 *
 * 日志里不出现授权码；用户名也只留前后各两位。
 */
class PhraseImapClient(private val config: PhraseMailConfig) {
    private var store: Store? = null
    private var folder: IMAPFolder? = null
    private var openedName: String = "?"

    val session: Session by lazy { buildSession() }

    @Throws(MessagingException::class)
    fun connect() {
        val st = session.getStore(config.security.protocol)
        st.connect(config.server, config.username, config.password)
        store = st
        Timber.i("PhraseSync: 已连接 ${config.server}:${config.port} 用户=${mask(config.username)}")
        sendImapClientId(st)
    }

    private fun mask(s: String): String =
        if (s.length <= 2) "**" else s.take(2) + "***" + s.takeLast(1)

    private fun buildSession(): Session {
        val props = Properties()
        val proto = config.security.protocol
        props.setProperty("mail.$proto.host", config.server)
        props.setProperty("mail.$proto.port", config.port.toString())
        props.setProperty("mail.store.protocol", proto)
        props.setProperty("mail.$proto.connectiontimeout", "15000")
        props.setProperty("mail.$proto.timeout", "30000")

        when (config.security) {
            MailSecurity.SSL_TLS -> {
                val sf = MailSSLSocketFactory()
                sf.setTrustedHosts(config.server)
                props["mail.imaps.socketFactory"] = sf
            }
            MailSecurity.STARTTLS -> {
                props.setProperty("mail.imap.ssl.checkserveridentity", "true")
                props.setProperty("mail.imap.starttls.enable", "true")
            }
            MailSecurity.NONE -> Unit
        }
        return Session.getInstance(props, null)
    }

    /**
     * 163 强制要求：登录后立刻发 ID 命令，
     * 否则所有文件夹操作报 NO SELECT Unsafe Login。
     */
    private fun sendImapClientId(st: Store) {
        try {
            if (st !is IMAPStore || !st.hasCapability("ID")) return
            val id = HashMap<String, String>()
            id["name"] = "TrimePhrase"
            id["version"] = "1.0"
            id["vendor"] = "com.osfans.trime"
            st.id(id)
        } catch (e: Exception) {
            // ID 只是部分服务器需要，失败不阻断
            Timber.d(e, "PhraseSync: IMAP ID 命令未生效（可忽略）")
        }
    }

    /** 打开常用语备份文件夹，不存在则创建。 */
    @Throws(MessagingException::class)
    fun openPhraseFolder() {
        val st = store ?: throw MessagingException("尚未连接")
        val root: IMAPFolder =
            try {
                (st.personalNamespaces.firstOrNull() as? IMAPFolder) ?: (st.defaultFolder as IMAPFolder)
            } catch (e: Exception) {
                st.defaultFolder as IMAPFolder
            }

        var name = PhraseSyncConfig.MAILBOX
        if (root.fullName.isNotEmpty()) {
            name = root.fullName + root.separator + PhraseSyncConfig.MAILBOX
        }

        val f = st.getFolder(name) as IMAPFolder
        if (!f.exists()) {
            if (!f.create(Folder.HOLDS_MESSAGES)) {
                throw MessagingException("邮箱文件夹「$name」不存在且无法创建")
            }
            runCatching { f.setSubscribed(true) }
        }
        openedName = name
        f.open(Folder.READ_WRITE)
        folder = f
        Timber.i("PhraseSync: 文件夹已打开 $name，服务器邮件数=${f.messageCount}")
    }

    /** 全部邮件，按发送时间倒序。 */
    @Throws(MessagingException::class)
    fun fetchAll(): List<Message> {
        val f = folder ?: throw MessagingException("文件夹未打开")
        val total = f.messageCount
        if (total <= 0) return emptyList()
        val list = ArrayList<Message>(total)
        list.addAll(f.getMessages(1, total))
        list.sortByDescending { runCatching { it.sentDate?.time ?: 0L }.getOrDefault(0L) }
        return list
    }

    fun uidOf(msg: Message): Long? =
        folder?.let { f ->
            try {
                f.getUID(msg)
            } catch (e: Exception) {
                null
            }
        }

    @Throws(MessagingException::class)
    fun append(message: Message) {
        val f = folder ?: throw MessagingException("文件夹未打开")
        f.appendMessages(arrayOf(message))
    }

    /** 按 UID 标记删除并 expunge。 */
    @Throws(MessagingException::class)
    fun deleteByUid(uids: Collection<Long>) {
        if (uids.isEmpty()) return
        val f = folder ?: throw MessagingException("文件夹未打开")
        val range = f.getMessagesByUID(uids.min(), uids.max())
        val hit = ArrayList<Message>(uids.size)
        for (i in range.indices) {
            val m = range[i] ?: continue
            val uid = uidOf(m)
            if (uid != null && uid in uids) hit.add(m)
        }
        hit.forEach { it.setFlag(Flags.Flag.DELETED, true) }
        if (hit.isNotEmpty()) f.expunge()
    }

    /**
     * APPEND 后重连，避免 163 在已 SELECT 的会话里看不到刚传上去的邮件。
     * 我们这里下载靠「取最新一封」，重连能保证拿到刚传的。
     */
    @Throws(MessagingException::class)
    fun reconnectAndRefresh() {
        close()
        connect()
        openPhraseFolder()
    }

    fun close() {
        try {
            folder?.close(false)
        } catch (_: Exception) {
        }
        try {
            store?.close()
        } catch (_: Exception) {
        }
        folder = null
        store = null
    }
}
