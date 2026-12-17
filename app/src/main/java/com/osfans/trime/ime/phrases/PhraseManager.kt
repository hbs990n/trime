/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.phrases

import android.content.Context
import kotlinx.serialization.json.Json
import java.io.IOException

/**
 * Persists the user's common-phrase list. Everything is kept in the app's
 * internal (private) storage only — never on external storage — so the phrases
 * stay confidential and are removed together with the app.
 */
object PhraseManager {
    const val FILE_NAME = "phrases.json"
    private val json = Json { ignoreUnknownKeys = true }

    /** Loads the saved phrases, or an empty list when none exist / on error. */
    fun load(context: Context): MutableList<String> {
        return try {
            context.openFileInput(FILE_NAME).bufferedReader().use { reader ->
                val raw = reader.readText()
                if (raw.isBlank()) {
                    mutableListOf()
                } else {
                    runCatching { json.decodeFromString<List<String>>(raw) }
                        .getOrDefault(emptyList())
                        .toMutableList()
                }
            }
        } catch (_: IOException) {
            mutableListOf()
        }
    }

    /** Replaces the saved phrases with [phrases] and writes them to disk. */
    fun save(context: Context, phrases: List<String>) {
        runCatching {
            context.openFileOutput(FILE_NAME, Context.MODE_PRIVATE).use { stream ->
                stream.write(json.encodeToString(phrases).toByteArray())
            }
        }
    }

    /** 备份用：读出 phrases.json 的原始字节，原样当附件上传。文件不存在返回 null。 */
    fun readRaw(context: Context): ByteArray? =
        try {
            context.openFileInput(FILE_NAME).use { it.readBytes() }
        } catch (_: IOException) {
            null
        }

    /**
     * 解析备份字节为词条列表，非法返回 null。供上传后的内容校验使用。
     * 邮件网关会改写 MIME（如 transfer encoding），不能逐字节比对，
     * 但解析出的词条列表必须一致。
     */
    fun parseRaw(bytes: ByteArray): List<String>? =
        runCatching { json.decodeFromString<List<String>>(String(bytes, Charsets.UTF_8)) }.getOrNull()

    /**
     * 恢复用：把云端附件的原始字节直接覆盖本地 phrases.json。
     * 先解析校验是字符串数组，避免坏数据把本地文件写废。
     * @return 恢复后的词条数量，数据非法返回 null（本地文件不动）。
     */
    fun restoreRaw(context: Context, bytes: ByteArray): Int? {
        val text = try {
            String(bytes, Charsets.UTF_8)
        } catch (e: Exception) {
            return null
        }
        val parsed = runCatching { json.decodeFromString<List<String>>(text) }.getOrNull() ?: return null
        return runCatching {
            context.openFileOutput(FILE_NAME, Context.MODE_PRIVATE).use { it.write(bytes) }
            parsed.size
        }.getOrNull()
    }
}
