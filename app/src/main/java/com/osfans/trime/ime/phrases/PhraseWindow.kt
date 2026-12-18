/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.phrases

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.osfans.trime.R
import com.osfans.trime.data.theme.Theme
import com.osfans.trime.data.theme.ThemeScope
import com.osfans.trime.ime.bar.ui.ToolButton
import com.osfans.trime.ime.core.TrimeInputMethodService
import com.osfans.trime.ime.keyboard.KeyboardWindow
import com.osfans.trime.ime.phrases.sync.PhraseSyncManager
import com.osfans.trime.ime.phrases.sync.PhraseSyncManager.SyncResult
import com.osfans.trime.ime.window.BoardWindow
import com.osfans.trime.ime.window.BoardWindowManager
import com.osfans.trime.util.rippleDrawable
import org.kodein.di.DI
import org.kodein.di.instance
import splitties.dimensions.dp
import splitties.views.dsl.constraintlayout.before
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.core.add

/**
 * A small window opened from the candidate bar's "常用语" button. It lists the
 * user's common phrases top-to-bottom; tapping one commits it to the editor and
 * closes the window, long-pressing opens an edit / delete menu, and the "+"
 * button at the top-right opens a full-size editor to add a new phrase.
 */
class PhraseWindow(di: DI) : BoardWindow.BarBoardWindow(di) {
    private val service: TrimeInputMethodService by instance()
    private val scope: ThemeScope by instance()
    private val windowManager: BoardWindowManager by instance()
    private val keyboardWindow: KeyboardWindow by instance()
    private val theme: Theme get() = scope.theme

    override val showTitle: Boolean = true
    override val title: String get() = context.getString(R.string.phrase)

    private val previewLength = 10

    private var items: MutableList<String> = mutableListOf()
    private var popupMenu: PopupMenu? = null
    private var emptyView: TextView? = null
    private var statusView: TextView? = null
    private val statusHandler = Handler(Looper.getMainLooper())
    private val hideStatus = Runnable { statusView?.visibility = View.GONE }

    /**
     * 同步结果直接显示在面板内的文字上。部分 ROM（如华为）会拦截输入法进程的
     * Toast，导致用户完全看不到反馈；面板内的 TextView 则稳定可见。
     */
    private fun showStatus(text: String) {
        statusView?.apply {
            this.text = text
            visibility = View.VISIBLE
        }
        statusHandler.removeCallbacks(hideStatus)
        statusHandler.postDelayed(hideStatus, 5000)
    }

    private val addButton by lazy {
        ToolButton(context, R.drawable.ic_baseline_add_24, scope).apply {
            id = View.generateViewId()
            setOnClickListener { openEditor(null, -1) }
        }
    }

    /** 上传到云端：本地覆盖云端。 */
    private val uploadButton by lazy {
        ToolButton(context, R.drawable.ic_phrase_upload, scope).apply {
            id = View.generateViewId()
            setOnClickListener { startSync(upload = true) }
        }
    }

    /** 从云端下载：云端覆盖本地。 */
    private val downloadButton by lazy {
        ToolButton(context, R.drawable.ic_phrase_download, scope).apply {
            id = View.generateViewId()
            setOnClickListener { startSync(upload = false) }
        }
    }

    private fun startSync(upload: Boolean) {
        if (PhraseSyncManager.isRunning) {
            val msg = context.getString(R.string.phrase_sync_busy)
            showStatus(msg)
            toast(msg)
            return
        }
        val startMsg = context.getString(if (upload) R.string.phrase_sync_uploading else R.string.phrase_sync_downloading)
        showStatus(startMsg)
        toast(startMsg)
        val callback = PhraseSyncManager.Callback { result ->
            val message = when (result) {
                is SyncResult.Success -> {
                    if (!upload) {
                        // 下载覆盖了本地文件，刷新面板列表
                        items = PhraseManager.load(context)
                        refresh()
                    }
                    result.message
                }
                is SyncResult.Failure -> result.message
            }
            showStatus(message)
            toast(message)
        }
        if (upload) {
            PhraseSyncManager.upload(context, callback)
        } else {
            PhraseSyncManager.download(context, callback)
        }
    }

    private fun toast(message: String) {
        Toast.makeText(context.applicationContext, message, Toast.LENGTH_SHORT).show()
    }

    private fun toast(resId: Int) {
        Toast.makeText(context.applicationContext, resId, Toast.LENGTH_SHORT).show()
    }

    private val adapter =
        object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            inner class Holder(val row: LinearLayout, val text: TextView) :
                RecyclerView.ViewHolder(row)

            override fun onCreateViewHolder(
                parent: ViewGroup,
                viewType: Int,
            ): RecyclerView.ViewHolder {
                val text =
                    TextView(context).apply {
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        setTextColor(scope.colors.candidateTextColor)
                        gravity = Gravity.CENTER_VERTICAL
                        layoutParams =
                            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                val row =
                    LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = context.dp(46)
                        setPadding(context.dp(16), context.dp(4), context.dp(12), context.dp(4))
                        background = rippleDrawable(scope.colors.hilitedCandidateBackColor)
                        addView(text)
                    }
                return Holder(row, text)
            }

            override fun onBindViewHolder(
                holder: RecyclerView.ViewHolder,
                position: Int,
            ) {
                holder as Holder
                val phrase = items[position]
                holder.text.text = previewOf(phrase)
                holder.text.setTextColor(scope.colors.candidateTextColor)
                holder.row.background = rippleDrawable(scope.colors.hilitedCandidateBackColor)
                holder.row.setOnClickListener {
                    val pos = holder.bindingAdapterPosition
                    if (pos != RecyclerView.NO_POSITION) commit(items[pos])
                }
                holder.row.setOnLongClickListener {
                    val pos = holder.bindingAdapterPosition
                    if (pos != RecyclerView.NO_POSITION) showItemMenu(holder.row, pos)
                    true
                }
            }

            override fun getItemCount(): Int = items.size
        }

    private val recycler =
        RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@PhraseWindow.adapter
            overScrollMode = View.OVER_SCROLL_NEVER
        }

    override fun onCreateBarView(): View {
        val size = context.dp(theme.style.run { candidateViewHeight + commentHeight })
        // 从左到右：上传 / 下载 / +
        return context.constraintLayout {
            add(addButton, lParams(size, size) { endOfParent() })
            add(downloadButton, lParams(size, size) { before(addButton) })
            add(uploadButton, lParams(size, size) { before(downloadButton) })
        }
    }

    override fun onCreateView(): View {
        val hint =
            TextView(context).apply {
                setText(R.string.phrase_hint)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                alpha = 0.7f
                setPadding(context.dp(16), context.dp(6), context.dp(16), context.dp(6))
                setTextColor(scope.colors.candidateTextColor)
            }
        val empty =
            TextView(context).apply {
                setText(R.string.phrase_empty)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                gravity = Gravity.CENTER
                setPadding(context.dp(16), context.dp(24), context.dp(16), context.dp(24))
                setTextColor(scope.colors.candidateTextColor)
                visibility = View.GONE
            }
        emptyView = empty
        val status =
            TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(scope.colors.candidateTextColor)
                setPadding(context.dp(16), context.dp(4), context.dp(16), context.dp(4))
                visibility = View.GONE
            }
        statusView = status
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(hint)
            addView(status)
            addView(empty)
            addView(
                recycler,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
    }

    override fun onAttached() {
        items = PhraseManager.load(context)
        refresh()
    }

    override fun onDetached() {
        popupMenu?.dismiss()
        popupMenu = null
    }

    override fun refreshColors() {
        // Rebind the list so colors follow a scheme switch.
        adapter.notifyDataSetChanged()
    }

    private fun refresh() {
        adapter.notifyDataSetChanged()
        emptyView?.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun previewOf(phrase: String): String {
        val flat = phrase.replace('\n', ' ')
        return if (flat.length <= previewLength) flat else flat.take(previewLength) + "…"
    }

    private fun commit(phrase: String) {
        service.commitText(phrase)
        windowManager.attachWindow(keyboardWindow)
    }

    private fun showItemMenu(anchor: View, position: Int) {
        popupMenu?.dismiss()
        val popup = PopupMenu(context, anchor)
        popup.menu.add(0, 0, 0, R.string.edit).setOnMenuItemClickListener {
            openEditor(items[position], position)
            true
        }
        popup.menu.add(0, 1, 0, R.string.delete).setOnMenuItemClickListener {
            items.removeAt(position)
            PhraseManager.save(context, items)
            refresh()
            true
        }
        popupMenu = popup
        popup.show()
    }

    /**
     * Opens the phrase editor as a small activity. [index] < 0 means "add a new
     * phrase"; otherwise it edits the phrase at [index]. A real activity owns a
     * valid window token, so the soft keyboard works normally and never covers it.
     */
    private fun openEditor(existing: String?, index: Int) {
        val intent =
            Intent(context, PhraseEditActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(PhraseEditActivity.EXTRA_INDEX, index)
                putExtra(PhraseEditActivity.EXTRA_TEXT, existing ?: "")
            }
        service.startActivity(intent)
    }
}
