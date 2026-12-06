/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.asr

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.osfans.trime.R
import com.osfans.trime.ime.core.TrimeInputMethodService
import com.osfans.trime.ui.main.MainActivity
import timber.log.Timber

/**
 * Connects the recognition controller with the input method service.
 *
 * The recogniser keeps re-sending the whole transcript and may later insert punctuation into a
 * sentence that was already shown. Released text therefore cannot be addressed by a plain
 * character offset: the anchor is the released text with punctuation and whitespace stripped.
 * Only the tail after that anchor stays in a composing region and can still be refined.
 *
 * Streaming results often carry no punctuation at all (the server adds it in a later pass), so a
 * terminator is appended whenever a tail is released without one. That is what keeps consecutive
 * released sentences separated instead of running into each other.
 *
 * While the editor is focused, [releasedText] and [draftText] are mirrored into the editor as
 * plain and composing text. When focus is lost, [detach] freezes the mirror at [cutoffPlainLength]
 * and later results only update the in-memory copy. The session keeps running (held up by
 * [AsrForegroundService]), and finishing it commits everything finalised after the cutoff into
 * whichever editor is focused at that moment.
 */
class AsrImeBridge(private val service: TrimeInputMethodService) {

    /** Whether a composing region currently holds the recogniser's draft. */
    private var hasComposingText = false

    /**
     * The editor this round was bound to. Callbacks may arrive after the user moved to another
     * field, so never route the transcript through [TrimeInputMethodService.currentInputConnection]
     * while the editor is attached.
     */
    private var targetConnection: InputConnection? = null

    /** Latest full transcript reported by the recogniser. */
    private var transcript: String = ""

    /** Text already released, either to the editor or (after [detach]) into the buffer only. */
    private var releasedText: String = ""

    /** Whether [releasedText] ends with punctuation, so a repeated one from the server is skipped. */
    private var releasedEndsWithBreak = false

    /** Exactly what the composing region currently holds, so releasing it never loses it. */
    private var draftText: String = ""

    /** True after the editor lost focus: results are buffered, never written to an editor. */
    private var bufferMode = false

    /** Plain-text length already present in an editor when focus was lost. */
    private var cutoffPlainLength = 0

    private val controller = AsrController(
        service.lifecycleScope,
        object : AsrController.Callback {
            override fun onStateChanged(state: AsrController.State) {
                Timber.d("ASR state: $state")
                service.setVoiceInputIndicator(state != AsrController.State.IDLE)
            }

            override fun onPartialText(text: String) {
                applyTranscript(text)
            }

            override fun onFinalText(text: String) {
                val full = text.ifEmpty { transcript }
                if (bufferMode) {
                    // Only the finals produced after the editor was left are committed; text
                    // that was already put into the previous editor is deliberately excluded.
                    val tail = tailAfterPlainCount(full, cutoffPlainLength, skipBreak = true)
                    if (tail.isNotEmpty()) {
                        runCatching { service.currentInputConnection?.commitText(tail, 1) }
                            .onFailure { Timber.w(it, "ASR: buffered commit failed") }
                    }
                } else {
                    val ic = targetConnection
                    if (ic != null) {
                        val tail = tailAfterReleased(full)
                        runCatching {
                            if (tail.isNotEmpty()) ic.setComposingText(ensureSentenceBreak(tail, '。'), 1)
                            ic.finishComposingText()
                        }
                    }
                }
                stopForeground()
                resetDraft()
            }

            override fun onError(message: String) {
                Timber.w("ASR failed: $message")
                closeDraft()
                stopForeground()
                resetDraft()
                Toast.makeText(service, message, Toast.LENGTH_SHORT).show()
            }
        },
    )

    val isActive: Boolean
        get() = controller.currentState != AsrController.State.IDLE

    /** Starts a recognition round, or stops the running one. */
    fun toggle() {
        when (controller.currentState) {
            AsrController.State.IDLE -> start()
            AsrController.State.CONNECTING -> cancel()
            AsrController.State.RECORDING -> finish()
            AsrController.State.FINALIZING -> Unit
        }
    }

    /**
     * Ends the running round and keeps whatever has been recognised so far. In buffer mode the
     * final transcript is committed at the current cursor; otherwise the draft is released into
     * the original editor right away.
     */
    fun finish() {
        if (!bufferMode) closeDraft()
        when (controller.currentState) {
            AsrController.State.RECORDING -> controller.stop()
            AsrController.State.CONNECTING -> cancel()
            else -> Unit
        }
    }

    /** Ends the running round and drops the partial transcript of the current draft. */
    fun cancel() {
        controller.cancel()
        if (!bufferMode && hasComposingText) {
            targetConnection?.let { ic ->
                runCatching {
                    ic.setComposingText("", 1)
                    ic.finishComposingText()
                }
            }
        }
        stopForeground()
        resetDraft()
    }

    /**
     * Called when the editor loses focus (keyboard hidden, field switched, app backgrounded).
     *
     * The draft that was still underlined is released into that editor first, then the amount of
     * text already on screen is recorded. From this point on the recogniser keeps feeding the
     * in-memory mirror only; no more text is written to any editor until the round is finished.
     */
    fun detach() {
        if (controller.currentState == AsrController.State.IDLE || bufferMode) return
        closeDraft()
        cutoffPlainLength = plainOf(releasedText).length
        bufferMode = true
        targetConnection = null
        hasComposingText = false
        Timber.d("ASR: editor detached, mirror continues from $cutoffPlainLength plain chars")
    }

    private fun start() {
        if (!hasMicrophonePermission()) {
            Toast.makeText(service, R.string.asr_microphone_permission_required, Toast.LENGTH_LONG).show()
            service.startActivity(
                Intent(service, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(MainActivity.EXTRA_REQUEST_MIC_PERMISSION, true),
            )
            return
        }
        resetDraft()
        AsrForegroundService.start(service)
        targetConnection = service.currentInputConnection
        // The recogniser owns the composing region while it runs.
        service.postRimeJob { clearComposition() }
        controller.start(buildContext())
    }

    private fun resetDraft() {
        transcript = ""
        releasedText = ""
        releasedEndsWithBreak = false
        draftText = ""
        hasComposingText = false
        targetConnection = null
        bufferMode = false
        cutoffPlainLength = 0
    }

    private fun stopForeground() = AsrForegroundService.stop(service)

    /**
     * Writes the newest transcript into the mirror and, while an editor is attached, into that
     * editor. Only the part that is not released yet stays as composing text, so the recogniser
     * can still refine it. Once a sentence ends (or the draft grows too long) the newest tail is
     * released first, given a terminator if needed, and then turned into plain text.
     */
    private fun applyTranscript(text: String) {
        if (text.isEmpty()) return
        transcript = text

        val tail = tailAfterReleased(text)
        if (tail.isEmpty()) {
            if (hasComposingText || draftText.isNotEmpty()) {
                // The server shortened the transcript; release whatever is still held as draft.
                val released = ensureSentenceBreak(draftText, '。')
                writeToEditor(released, finish = true, composing = released != draftText)
                releasedText += released
                releasedEndsWithBreak = endsWithSentenceBreak(releasedText)
                hasComposingText = false
                draftText = ""
            }
            return
        }

        val plainLength = plainOf(tail).length
        val sentenceFinished = endsWithSentenceBreak(tail)
        val shouldRelease = (sentenceFinished && plainLength >= RELEASE_MIN_CHARS) ||
            plainLength >= RELEASE_HARD_CHARS
        if (shouldRelease) {
            // Always write the newest tail before ending the composing region. Ending it without
            // this write would release the previous result and drop everything added by this one.
            val mark = if (sentenceFinished) '。' else '，'
            val released = ensureSentenceBreak(tail, mark)
            writeToEditor(released, finish = true, composing = true)
            hasComposingText = false
            draftText = ""
            releasedText += released
            releasedEndsWithBreak = endsWithSentenceBreak(releasedText)
            return
        }

        writeToEditor(tail, finish = false, composing = true)
        draftText = tail
        hasComposingText = !bufferMode
    }

    /** Applies a mirror update to the attached editor; a no-op once [bufferMode] is set. */
    private fun writeToEditor(
        text: String,
        finish: Boolean,
        composing: Boolean,
    ) {
        if (bufferMode) return
        val ic = targetConnection ?: return
        runCatching {
            if (composing && text.isNotEmpty()) ic.setComposingText(text, 1)
            if (finish) ic.finishComposingText()
        }
    }

    /**
     * Releases the current draft as plain text and keeps [releasedText] in sync with the editor,
     * so a later final result only appends what is genuinely missing.
     */
    private fun closeDraft() {
        if (hasComposingText || draftText.isNotEmpty()) {
            val tail = tailAfterReleased(transcript)
            val released = if (tail.isEmpty()) "" else ensureSentenceBreak(tail, '。')
            writeToEditor(released, finish = true, composing = released.isNotEmpty())
            releasedText += released
            releasedEndsWithBreak = endsWithSentenceBreak(releasedText)
        }
        hasComposingText = false
        draftText = ""
    }

    /** Returns the part of [full] that has not been released yet. */
    private fun tailAfterReleased(full: String): String =
        tailAfterPlainCount(full, plainOf(releasedText).length, releasedEndsWithBreak)

    /**
     * Skips [count] letters/digits (and, when [skipBreak], any punctuation right after them) and
     * returns the rest. Counting letters/digits instead of raw characters keeps the anchor stable
     * when the server inserts punctuation into an already released sentence.
     */
    private fun tailAfterPlainCount(
        full: String,
        count: Int,
        skipBreak: Boolean,
    ): String {
        if (count <= 0) return full
        var seen = 0
        for (index in full.indices) {
            if (!full[index].isLetterOrDigit()) continue
            seen++
            if (seen == count) {
                var start = index + 1
                if (skipBreak) {
                    while (start < full.length && !full[start].isLetterOrDigit()) start++
                }
                return full.substring(start)
            }
        }
        return ""
    }

    /** The recogniser's text without punctuation or whitespace, used only for alignment. */
    private fun plainOf(text: String): String = text.filter { it.isLetterOrDigit() }

    /** True when [text] ends with a terminator, ignoring trailing quotes/brackets. */
    private fun endsWithSentenceBreak(text: String): Boolean {
        var index = text.length - 1
        while (index >= 0 && text[index] in TRAILING_CHARS) index--
        return index >= 0 && text[index] in SENTENCE_BREAKS
    }

    /** Appends [mark] when [text] does not already end with punctuation. */
    private fun ensureSentenceBreak(text: String, mark: Char): String {
        val trimmed = text.trimEnd()
        if (trimmed.isEmpty()) return text
        var index = trimmed.length - 1
        while (index >= 0 && trimmed[index] in TRAILING_CHARS) index--
        if (index < 0) return text
        return if (trimmed[index] in SENTENCE_BREAKS) trimmed else "$trimmed$mark"
    }

    private fun buildContext(): AsrConfig.Context {
        val editorInfo: EditorInfo? = service.currentInputEditorInfo
        val before = runCatching {
            targetConnection?.getTextBeforeCursor(CONTEXT_LENGTH, 0)?.toString()
        }.getOrNull().orEmpty()
        return AsrConfig.Context(
            appPackage = editorInfo?.packageName?.toString() ?: service.packageName,
            textBeforeCursor = before,
            cursorPosition = before.length,
            inputType = editorInfo?.inputType?.let { inputTypeName(it) } ?: "TYPE_CLASS_TEXT",
        )
    }

    private fun hasMicrophonePermission(): Boolean = ContextCompat.checkSelfPermission(
        service,
        Manifest.permission.RECORD_AUDIO,
    ) == PackageManager.PERMISSION_GRANTED

    private fun inputTypeName(inputType: Int): String = when (inputType and android.text.InputType.TYPE_MASK_CLASS) {
        android.text.InputType.TYPE_CLASS_TEXT -> "TYPE_CLASS_TEXT"
        android.text.InputType.TYPE_CLASS_NUMBER -> "TYPE_CLASS_NUMBER"
        android.text.InputType.TYPE_CLASS_PHONE -> "TYPE_CLASS_PHONE"
        else -> "TYPE_CLASS_TEXT"
    }

    private companion object {
        const val CONTEXT_LENGTH = 200

        /** Release a finished sentence only after the draft has at least this many characters. */
        const val RELEASE_MIN_CHARS = 8

        /** Without any sentence break, release the draft at this size to bound it. */
        const val RELEASE_HARD_CHARS = 60

        /** Terminators and short pauses that allow a draft to be released. */
        val SENTENCE_BREAKS = charArrayOf(
            '。', '！', '？', '；', '…', '，', '、', '：', '\n',
            '.', '!', '?', ';', ',', ':',
        )

        /** Characters that may follow a terminator, e.g. closing quotes. */
        val TRAILING_CHARS = charArrayOf('”', '’', '」', '』', '）', ')', '】', ']', '"', '\'', ' ')
    }
}
