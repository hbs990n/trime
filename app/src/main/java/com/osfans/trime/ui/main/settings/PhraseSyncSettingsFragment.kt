/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ui.main.settings

import android.os.Bundle
import android.widget.Toast
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.PreferenceGroup
import com.osfans.trime.R
import com.osfans.trime.ime.phrases.sync.MailSecurity
import com.osfans.trime.ime.phrases.sync.PhraseSyncConfig
import com.osfans.trime.ime.phrases.sync.PhraseSyncManager
import com.osfans.trime.ime.phrases.sync.PhraseSyncManager.SyncResult
import com.osfans.trime.ui.common.PaddingPreferenceFragment
import com.osfans.trime.util.addCategory
import com.osfans.trime.util.addPreference

/**
 * 常用语云端备份设置。
 *
 * 邮箱账号默认硬编码（本人自用），这里填了任意字段就覆盖对应默认值，
 * 留空则继续走硬编码。上传=本地覆盖云端，下载=云端覆盖本地，均手动触发。
 */
class PhraseSyncSettingsFragment : PaddingPreferenceFragment() {

    override fun onCreatePreferences(
        savedInstanceState: Bundle?,
        rootKey: String?,
    ) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
            addCategory(R.string.phrase_sync_account) {
                editText(
                    PhraseSyncConfig.PREF_KEY_SERVER,
                    R.string.phrase_sync_server,
                    PhraseSyncConfig.DEFAULT_SERVER,
                )
                editText(
                    PhraseSyncConfig.PREF_KEY_PORT,
                    R.string.phrase_sync_port,
                    PhraseSyncConfig.DEFAULT_PORT.toString(),
                )
                editText(
                    PhraseSyncConfig.PREF_KEY_USER,
                    R.string.phrase_sync_user,
                    PhraseSyncConfig.DEFAULT_USER,
                )
                editText(
                    PhraseSyncConfig.PREF_KEY_PASSWORD,
                    R.string.phrase_sync_password,
                    PhraseSyncConfig.DEFAULT_PASSWORD,
                )
                securityList()
            }

            addCategory(R.string.phrase_sync_action) {
                addPreference(
                    R.string.phrase_sync_upload,
                    R.string.phrase_sync_upload_summary,
                    icon = R.drawable.ic_phrase_upload,
                ) { runSync(upload = true) }
                addPreference(
                    R.string.phrase_sync_download,
                    R.string.phrase_sync_download_summary,
                    icon = R.drawable.ic_phrase_download,
                ) { runSync(upload = false) }
            }
        }
    }

    private fun PreferenceGroup.editText(
        key: String,
        titleRes: Int,
        default: String,
    ) {
        addPreference(
            EditTextPreference(requireContext()).apply {
                this.key = key
                setTitle(titleRes)
                setDefaultValue(default)
                summaryProvider = EditTextPreference.SimpleSummaryProvider.getInstance()
            },
        )
    }

    private fun PreferenceGroup.securityList() {
        addPreference(
            ListPreference(requireContext()).apply {
                key = PhraseSyncConfig.PREF_KEY_SECURITY
                setTitle(R.string.phrase_sync_security)
                entryValues = MailSecurity.entries.map { it.name }.toTypedArray()
                entries = MailSecurity.entries.map { getString(it.labelResId()) }.toTypedArray()
                setDefaultValue(PhraseSyncConfig.DEFAULT_SECURITY.name)
                summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
            },
        )
    }

    private fun MailSecurity.labelResId(): Int =
        when (this) {
            MailSecurity.SSL_TLS -> R.string.phrase_sync_security_ssl
            MailSecurity.STARTTLS -> R.string.phrase_sync_security_starttls
            MailSecurity.NONE -> R.string.phrase_sync_security_none
        }

    private fun runSync(upload: Boolean) {
        if (PhraseSyncManager.isRunning) {
            toast(R.string.phrase_sync_busy)
            return
        }
        toast(if (upload) R.string.phrase_sync_uploading else R.string.phrase_sync_downloading)
        val callback = PhraseSyncManager.Callback { result ->
            when (result) {
                is SyncResult.Success -> toast(result.message)
                is SyncResult.Failure -> toast(result.message)
            }
        }
        if (upload) {
            PhraseSyncManager.upload(requireContext(), callback)
        } else {
            PhraseSyncManager.download(requireContext(), callback)
        }
    }

    private fun toast(message: String) {
        Toast.makeText(requireContext().applicationContext, message, Toast.LENGTH_SHORT).show()
    }

    private fun toast(resId: Int) {
        Toast.makeText(requireContext().applicationContext, resId, Toast.LENGTH_SHORT).show()
    }
}
