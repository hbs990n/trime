/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.phrases.sync

import android.content.Context
import androidx.preference.PreferenceManager

/** 邮箱连接的安全方式。protocol 决定用 imaps 还是 imap。 */
enum class MailSecurity(val label: String) {
    SSL_TLS("SSL/TLS"),
    STARTTLS("STARTTLS"),
    NONE("无加密");

    val protocol: String get() = if (this == NONE) "imap" else "imaps"

    companion object {
        fun fromName(name: String?, fallback: MailSecurity): MailSecurity =
            entries.firstOrNull { it.name == name } ?: fallback
    }
}

/** 一份邮箱配置。自己不碰磁盘，落盘由 [PhraseSyncConfig] 负责。 */
data class PhraseMailConfig(
    val server: String,
    val port: Int,
    val username: String,
    val password: String,
    val security: MailSecurity,
) {
    val isUsable: Boolean
        get() = server.isNotBlank() && username.isNotBlank() && password.isNotBlank()
}

/**
 * 常用语云端备份的邮箱配置。
 *
 * 默认账号是硬编码的私人账号（本人自用，授权码进 APK 可接受）。
 * 用户在设置页填了自定义值就覆盖默认值，没填的字段继续走默认。
 * 用默认 SharedPreferences 存储，key 统一加前缀，不碰 AppPrefs 那套结构。
 */
object PhraseSyncConfig {
    private const val KEY_SERVER = "phrase_sync_server"
    private const val KEY_PORT = "phrase_sync_port"
    private const val KEY_USER = "phrase_sync_username"
    private const val KEY_PASSWORD = "phrase_sync_password"
    private const val KEY_SECURITY = "phrase_sync_security"

    const val DEFAULT_SERVER = "imap.163.com"
    const val DEFAULT_PORT = 993
    const val DEFAULT_USER = "qweqweasd098@163.com"
    const val DEFAULT_PASSWORD = "CPvHuVwCEYjG9PP6"
    val DEFAULT_SECURITY = MailSecurity.SSL_TLS

    /** 邮箱里专门放常用语备份的文件夹，和笔记项目的 enote 分开。 */
    const val MAILBOX = "ime_phrases"

    /** 备份邮件固定主题，不含任何常用语内容。 */
    const val SUBJECT = "常用语备份"

    /** 附件固定文件名。 */
    const val ATTACH_NAME = "phrases.json"

    private fun prefs(context: Context) = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)

    /** 读取配置：每个字段缺失/空白就回退到硬编码默认值。 */
    fun load(context: Context): PhraseMailConfig {
        val p = prefs(context)
        val server = p.getString(KEY_SERVER, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_SERVER
        val port = p.getString(KEY_PORT, null)?.toIntOrNull() ?: DEFAULT_PORT
        val username = p.getString(KEY_USER, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_USER
        val password = p.getString(KEY_PASSWORD, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_PASSWORD
        val security = MailSecurity.fromName(p.getString(KEY_SECURITY, null), DEFAULT_SECURITY)
        return PhraseMailConfig(server, port, username, password, security)
    }

    /** 这些 key 供设置页的 EditTextPreference 直接使用。 */
    const val PREF_KEY_SERVER = KEY_SERVER
    const val PREF_KEY_PORT = KEY_PORT
    const val PREF_KEY_USER = KEY_USER
    const val PREF_KEY_PASSWORD = KEY_PASSWORD
    const val PREF_KEY_SECURITY = KEY_SECURITY
}
