/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.phrases.sync

import timber.log.Timber
import java.util.Date
import javax.mail.Flags
import javax.mail.Message
import javax.mail.MessagingException
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeBodyPart
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeMultipart
import javax.mail.util.ByteArrayDataSource

/**
 * 常用语备份邮件 <-> 附件互转。一封邮件一个附件，附件就是本地 phrases.json 的原文。
 * 不加密、不打包、不写版本——用户手动「传上去覆盖云端 / 拉下来覆盖本地」。
 *
 * 主题固定、正文固定、附件名固定，邮件里除了附件内容本身不含别的常用语信息。
 */
object PhraseMailer {
    private const val BODY_TEXT = "常用语备份附件。"
    private const val ATTACH_CONTENT_TYPE = "application/octet-stream"

    /** 构造备份邮件：把 phrases.json 原文作为附件。 */
    fun toMessage(
        session: Session,
        username: String,
        jsonBytes: ByteArray,
    ): MimeMessage {
        val msg = MimeMessage(session)
        msg.setFlag(Flags.Flag.SEEN, true)
        val address = address(username)
        msg.setFrom(address)
        msg.setRecipients(Message.RecipientType.TO, arrayOf(address))
        msg.setSubject(PhraseSyncConfig.SUBJECT, "utf-8")
        msg.setSentDate(Date())

        val multipart = MimeMultipart()
        multipart.addBodyPart(
            MimeBodyPart().apply {
                setText(BODY_TEXT, "utf-8")
                setHeader("Content-Type", "text/plain; charset=utf-8")
            },
        )
        multipart.addBodyPart(
            MimeBodyPart().apply {
                setDataHandler(javax.activation.DataHandler(ByteArrayDataSource(jsonBytes, ATTACH_CONTENT_TYPE)))
                setFileName(PhraseSyncConfig.ATTACH_NAME)
                setHeader("Content-Disposition", "attachment; filename=\"${PhraseSyncConfig.ATTACH_NAME}\"")
            },
        )
        msg.setContent(multipart)
        Timber.i("PhraseSync: 构造备份邮件，附件 ${jsonBytes.size} 字节")
        return msg
    }

    /**
     * 从邮件里取出附件字节。没有可读附件返回 null。
     * 163 有时改写 content-type，放宽成「非文本且有文件名」也算附件。
     */
    fun attachmentOf(msg: Message): ByteArray? =
        try {
            walk(msg.content)
        } catch (e: Exception) {
            Timber.w(e, "PhraseSync: 读附件失败")
            null
        }

    private fun walk(content: Any?): ByteArray? {
        when (content) {
            is Multipart -> {
                for (i in 0 until content.count) {
                    val found = walk(content.getBodyPart(i).content)
                    if (found != null) return found
                }
                for (i in 0 until content.count) {
                    val found = drainIfAttachment(content.getBodyPart(i))
                    if (found != null) return found
                }
                return null
            }
            is Part -> return drainIfAttachment(content)
            else -> return null
        }
    }

    private fun drainIfAttachment(part: Part): ByteArray? {
        if (part.isMimeType("text/*")) return null
        val named = runCatching { part.fileName }.getOrNull()?.isNotBlank() == true
        if (!part.isMimeType(ATTACH_CONTENT_TYPE) && !named) return null
        return drain(part.inputStream)
    }

    private fun drain(input: java.io.InputStream?): ByteArray? =
        try {
            input?.use { it.readBytes() }
        } catch (e: Exception) {
            Timber.w(e, "PhraseSync: 读附件流失败")
            null
        }

    private fun address(username: String): InternetAddress {
        val mail = if (username.contains("@")) username else "$username@localhost"
        return InternetAddress(mail)
    }
}
