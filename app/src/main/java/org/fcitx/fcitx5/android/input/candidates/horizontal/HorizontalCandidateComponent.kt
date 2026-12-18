/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input.candidates.horizontal

import android.content.res.Configuration
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.RectShape
import android.os.SystemClock
import android.view.inputmethod.EditorInfo
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.google.android.flexbox.FlexboxLayoutManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.core.CandidateWord
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.daemon.launchOnReady
import org.fcitx.fcitx5.android.data.InputFeedbacks
import org.fcitx.fcitx5.android.data.ai.RerankResult
import org.fcitx.fcitx5.android.data.ai.SmartLearningEngine
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.bar.ExpandButtonStateMachine.BooleanKey.ExpandedCandidatesEmpty
import org.fcitx.fcitx5.android.input.bar.ExpandButtonStateMachine.TransitionEvent.ExpandedCandidatesUpdated
import org.fcitx.fcitx5.android.input.bar.KawaiiBarComponent
import org.fcitx.fcitx5.android.input.broadcast.InputBroadcastReceiver
import org.fcitx.fcitx5.android.input.broadcast.PreeditEmptyStateComponent
import org.fcitx.fcitx5.android.input.candidates.CandidateViewHolder
import org.fcitx.fcitx5.android.input.candidates.expanded.decoration.FlexboxVerticalDecoration
import org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateMode.AlwaysFillWidth
import org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateMode.AutoFillWidth
import org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateMode.NeverFillWidth
import org.fcitx.fcitx5.android.input.dependency.UniqueViewComponent
import org.fcitx.fcitx5.android.input.dependency.context
import org.fcitx.fcitx5.android.input.dependency.fcitx
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.inputView
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.mechdancer.dependency.manager.must
import splitties.dimensions.dp
import kotlin.math.max
import kotlin.math.min

class HorizontalCandidateComponent :
    UniqueViewComponent<HorizontalCandidateComponent, RecyclerView>(), InputBroadcastReceiver {

    private val context by manager.context()
    private val fcitx by manager.fcitx()
    private val theme by manager.theme()
    private val service by manager.inputMethodService()
    private val inputView by manager.inputView()
    private val bar: KawaiiBarComponent by manager.must()
    private val preeditState: PreeditEmptyStateComponent by manager.must()
    private val windowManager: InputWindowManager by manager.must()

    var isPredictionMode: Boolean = false
        private set

    var topPromotedNativeIndex: Int = 0
        private set

    private var hasRealRimeCandidates: Boolean = false
    private var pendingPredictions: List<String> = emptyList()
    private var pendingPredictionsAtMs: Long = 0L
    private var latestRerankResult: RerankResult = RerankResult(emptyArray(), IntArray(0))
    private var candidateUpdateGeneration: Int = 0
    private var deepRecallJob: Job? = null

    val hasActivePendingPredictions: Boolean
        get() = pendingPredictions.isNotEmpty() &&
            (SystemClock.uptimeMillis() - pendingPredictionsAtMs) <= PENDING_PREDICTION_TTL_MS

    private val stalePredictionCleanupRunnable = Runnable {
        if (isPredictionMode && preeditState.isEmpty && !hasRealRimeCandidates) {
            dismissPredictions()
        }
    }

    fun getRerankedSnapshot(): Array<CandidateWord> =
        if (isPredictionMode) emptyArray() else latestRerankResult.words

    fun mapDisplayIndexToNative(displayIdx: Int): Int =
        if (!isPredictionMode && displayIdx in latestRerankResult.nativeIndices.indices) {
            latestRerankResult.nativeIndices[displayIdx]
        } else {
            displayIdx
        }

    private val fillStyle by AppPrefs.getInstance().keyboard.horizontalCandidateStyle
    private val maxSpanCountPref by lazy {
        AppPrefs.getInstance().keyboard.run {
            if (context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT)
                expandedCandidateGridSpanCount
            else
                expandedCandidateGridSpanCountLandscape
        }
    }

    private var layoutMinWidth = 0
    private var layoutFlexGrow = 1f

    /**
     * (for [HorizontalCandidateMode.AutoFillWidth] only)
     * Second layout pass is needed when:
     * [^1] total candidates count < maxSpanCount && [^2] RecyclerView cannot display all of them
     * In that case, displayed candidates should be stretched evenly (by setting flexGrow to 1.0f).
     */
    private var secondLayoutPassNeeded = false
    private var secondLayoutPassDone = false

    // Since expanded candidate window is created once the expand button was clicked,
    // we need to replay the last offset
    private val _expandedCandidateOffset = MutableSharedFlow<Int>(
        replay = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    val expandedCandidateOffset = _expandedCandidateOffset.asSharedFlow()

    private fun refreshExpanded(childCount: Int) {
        if (isPredictionMode) {
            _expandedCandidateOffset.tryEmit(0)
            bar.expandButtonStateMachine.push(
                ExpandedCandidatesUpdated,
                ExpandedCandidatesEmpty to true
            )
            return
        }
        _expandedCandidateOffset.tryEmit(childCount)
        bar.expandButtonStateMachine.push(
            ExpandedCandidatesUpdated,
            ExpandedCandidatesEmpty to (adapter.total == childCount)
        )
    }

    val adapter: HorizontalCandidateViewAdapter by lazy {
        object : HorizontalCandidateViewAdapter(theme) {
            override fun onBindViewHolder(holder: CandidateViewHolder, position: Int) {
                super.onBindViewHolder(holder, position)
                holder.itemView.updateLayoutParams<FlexboxLayoutManager.LayoutParams> {
                    minWidth = layoutMinWidth
                    flexGrow = layoutFlexGrow
                }
                holder.itemView.setOnClickListener {
                    if (this@HorizontalCandidateComponent.isPredictionMode) {
                        val word = holder.candidate.text
                        if (word.isNotEmpty()) {
                            InputFeedbacks.hapticFeedback(holder.itemView)
                            service.commitText(word)
                            val chained = SmartLearningEngine.onTextCommittedAndPredict(
                                committedRaw = word,
                                preeditEmptyAfterCommit = true
                            )
                            if (chained.isNotEmpty()) {
                                showPredictions(chained)
                            } else {
                                dismissPredictions()
                            }
                        } else {
                            dismissPredictions()
                        }
                    } else {
                        val displayPos = holder.bindingAdapterPosition
                        SmartLearningEngine.onCandidateExplicitlyTapped(
                            displayPosition = if (displayPos > 0) max(displayPos, holder.idx) else 0,
                            chosenText = holder.candidate.text,
                            displayedTopText = candidates.firstOrNull()?.text
                        )
                        fcitx.launchOnReady { it.select(holder.idx) }
                    }
                }
                holder.itemView.setOnLongClickListener {
                    if (this@HorizontalCandidateComponent.isPredictionMode) {
                        dismissPredictions()
                        true
                    } else {
                        inputView.showCandidateActionMenu(holder.idx, holder.candidate.text, holder.ui.root)
                        true
                    }
                }
            }

            override fun onViewRecycled(holder: CandidateViewHolder) {
                holder.itemView.setOnClickListener(null)
                holder.itemView.setOnLongClickListener(null)
                super.onViewRecycled(holder)
            }
        }
    }

    val layoutManager: FlexboxLayoutManager by lazy {
        object : FlexboxLayoutManager(context) {
            override fun canScrollVertically() = false
            override fun canScrollHorizontally() = false
            override fun onLayoutCompleted(state: RecyclerView.State) {
                super.onLayoutCompleted(state)
                val cnt = this.childCount
                if (secondLayoutPassNeeded) {
                    if (cnt < adapter.candidates.size) {
                        // [^2] RecyclerView can't display all candidates
                        // update LayoutParams in onLayoutCompleted would trigger another
                        // onLayoutCompleted, skip the second one to avoid infinite loop
                        if (secondLayoutPassDone) return
                        secondLayoutPassDone = true
                        for (i in 0 until cnt) {
                            getChildAt(i)!!.updateLayoutParams<LayoutParams> {
                                flexGrow = 1f
                            }
                        }
                    } else {
                        secondLayoutPassNeeded = false
                    }
                }
                refreshExpanded(cnt)
            }
            // no need to override `generate{,Default}LayoutParams`, because HorizontalCandidateViewAdapter
            // guarantees ViewHolder's layoutParams to be `FlexboxLayoutManager.LayoutParams`
        }
    }

    private val dividerDrawable by lazy {
        ShapeDrawable(RectShape()).apply {
            val intrinsicSize = max(1, context.dp(1))
            intrinsicWidth = intrinsicSize
            intrinsicHeight = intrinsicSize
            paint.color = theme.dividerColor
        }
    }

    override val view by lazy {
        object : RecyclerView(context) {
            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                super.onSizeChanged(w, h, oldw, oldh)
                if (fillStyle == AutoFillWidth) {
                    val maxSpanCount = maxSpanCountPref.getValue()
                    layoutMinWidth = w / maxSpanCount - dividerDrawable.intrinsicWidth
                }
            }
        }.apply {
            id = R.id.candidate_view
            itemAnimator = null
            adapter = this@HorizontalCandidateComponent.adapter
            layoutManager = this@HorizontalCandidateComponent.layoutManager
            if (ThemeManager.prefs.showCandidateDivider.getValue()) {
                addItemDecoration(FlexboxVerticalDecoration(dividerDrawable))
            }
        }
    }

    override fun onStartInput(info: EditorInfo, capFlags: CapabilityFlags) {
        dismissPredictions()
    }

    override fun onWindowAttached(window: InputWindow) {
        if (window is InputWindow.ExtendedInputWindow<*>) {
            dismissPredictions()
        }
    }

    fun onTextCommitted(text: String) {
        view.removeCallbacks(stalePredictionCleanupRunnable)
        val preds = SmartLearningEngine.onTextCommittedAndPredict(
            committedRaw = text,
            preeditEmptyAfterCommit = true
        )
        if (preds.isNotEmpty()) {
            pendingPredictions = preds
            pendingPredictionsAtMs = SystemClock.uptimeMillis()
            if (preeditState.isEmpty && !hasRealRimeCandidates) {
                tryShowPendingPredictions()
            } else {
                view.post { tryShowPendingPredictions() }
            }
        } else {
            pendingPredictions = emptyList()
            pendingPredictionsAtMs = 0L
            if (isPredictionMode) {
                dismissPredictions()
            }
        }
    }

    private fun tryShowPendingPredictions() {
        val preds = pendingPredictions
        if (preds.isEmpty()) return
        if (SystemClock.uptimeMillis() - pendingPredictionsAtMs > PENDING_PREDICTION_TTL_MS) {
            pendingPredictions = emptyList()
            pendingPredictionsAtMs = 0L
            return
        }
        val kbdWindow = runCatching { windowManager.getEssentialWindow(KeyboardWindow) }.getOrNull()
        val keyboardVisible = kbdWindow == null || windowManager.isAttached(kbdWindow)
        if (!keyboardVisible) {
            pendingPredictions = emptyList()
            pendingPredictionsAtMs = 0L
            return
        }
        // Do NOT clear pendingPredictions yet if Rime's post-commit empty CandidateListEvent or
        // empty InputPanelEvent is still in flight; onCandidateUpdate / onPreeditEmptyStateUpdate
        // will immediately invoke tryShowPendingPredictions() as soon as both clear!
        if (!preeditState.isEmpty || hasRealRimeCandidates) {
            return
        }
        pendingPredictions = emptyList()
        pendingPredictionsAtMs = 0L
        showPredictions(preds)
    }

    override fun onPreeditEmptyStateUpdate(empty: Boolean) {
        if (empty && !hasRealRimeCandidates && pendingPredictions.isNotEmpty()) {
            tryShowPendingPredictions()
        }
    }

    fun showPredictions(words: List<String>) {
        view.removeCallbacks(stalePredictionCleanupRunnable)
        candidateUpdateGeneration++
        deepRecallJob?.cancel()
        deepRecallJob = null
        if (words.isEmpty()) {
            dismissPredictions()
            return
        }
        isPredictionMode = true
        topPromotedNativeIndex = 0
        latestRerankResult = RerankResult(emptyArray(), IntArray(0))
        layoutMinWidth = 0
        layoutFlexGrow = 0f
        secondLayoutPassNeeded = false
        secondLayoutPassDone = false
        val pillCandidates = Array(words.size) { idx ->
            CandidateWord(label = "", text = words[idx], comment = "", spaceBetweenComment = false)
        }
        adapter.updateCandidatesWithMapping(
            data = pillCandidates,
            total = -1,
            nativeIndices = IntArray(pillCandidates.size) { it },
            predictionMode = true
        )
        refreshExpanded(0)
        bar.notifyPredictionCandidatesChanged(true)
    }

    /**
     * Called on letter keystroke ([FcitxKeyAction]): avoids flashing `Candidate -> Idle -> Candidate`
     * toolbar transition while Rime computes the first syllable's candidates on the background JNI thread,
     * with a 45 ms safety fallback in case the keystroke produced neither candidates nor a commit.
     */
    fun prepareForIncomingKeystroke() {
        pendingPredictions = emptyList()
        pendingPredictionsAtMs = 0L
        if (!isPredictionMode) return
        view.removeCallbacks(stalePredictionCleanupRunnable)
        view.postDelayed(stalePredictionCleanupRunnable, 45L)
    }

    fun dismissPredictions() {
        view.removeCallbacks(stalePredictionCleanupRunnable)
        candidateUpdateGeneration++
        deepRecallJob?.cancel()
        deepRecallJob = null
        pendingPredictions = emptyList()
        pendingPredictionsAtMs = 0L
        if (!isPredictionMode) return
        isPredictionMode = false
        topPromotedNativeIndex = 0
        adapter.updateCandidates(emptyArray(), -1)
        refreshExpanded(0)
        bar.notifyPredictionCandidatesChanged(false)
    }

    override fun onCandidateUpdate(data: FcitxEvent.CandidateListEvent.Data) {
        view.removeCallbacks(stalePredictionCleanupRunnable)
        candidateUpdateGeneration++
        deepRecallJob?.cancel()
        deepRecallJob = null

        val rawCandidates = data.candidates
        val total = data.total
        hasRealRimeCandidates = rawCandidates.isNotEmpty()
        if (rawCandidates.isEmpty()) {
            latestRerankResult = RerankResult(emptyArray(), IntArray(0))
            topPromotedNativeIndex = 0
            if (hasActivePendingPredictions) {
                if (preeditState.isEmpty) {
                    tryShowPendingPredictions()
                } else {
                    view.post { tryShowPendingPredictions() }
                }
                return
            }
            isPredictionMode = false
            adapter.updateCandidates(rawCandidates, total)
            refreshExpanded(0)
            return
        }

        pendingPredictions = emptyList()
        pendingPredictionsAtMs = 0L
        isPredictionMode = false
        val reranked = SmartLearningEngine.rerankCandidates(rawCandidates)
        applyRerankedCandidates(reranked, total)

        // Targeted Deep Personal Candidate Recall: if the user has a learned word for this exact
        // Pinyin or Jianpin that Rime buried deeper than the initial 64-candidate batch, fetch up
        // to index 255 asynchronously and promote it directly to #0!
        if ((total < 0 || total > rawCandidates.size) &&
            rawCandidates.size >= HORIZONTAL_BAR_MAX_ITEMS &&
            SmartLearningEngine.hasUnseenLearnedCandidate(rawCandidates)
        ) {
            val expectedGen = candidateUpdateGeneration
            val expectedPreedit = SmartLearningEngine.peekLivePreedit()
            deepRecallJob = service.lifecycleScope.launch {
                val extra = runCatching {
                    fcitx.runOnReady { getCandidates(rawCandidates.size, DEEP_RECALL_EXTRA_LIMIT) }
                }.getOrDefault(emptyArray())
                if (extra.isNotEmpty() &&
                    expectedGen == candidateUpdateGeneration &&
                    !isPredictionMode &&
                    hasRealRimeCandidates &&
                    SmartLearningEngine.peekLivePreedit() == expectedPreedit
                ) {
                    val combined = rawCandidates + extra
                    val resolvedTotal = if (total < 0 && extra.size < DEEP_RECALL_EXTRA_LIMIT) {
                        combined.size
                    } else {
                        total
                    }
                    val deepReranked = SmartLearningEngine.rerankCandidates(combined)
                    applyRerankedCandidates(deepReranked, resolvedTotal)
                }
            }
        }
    }

    private fun applyRerankedCandidates(reranked: RerankResult, total: Int) {
        latestRerankResult = reranked
        topPromotedNativeIndex = reranked.topNativeIndex
        val barSize = min(reranked.words.size, HORIZONTAL_BAR_MAX_ITEMS)
        val barCandidates = if (barSize == reranked.words.size) {
            reranked.words
        } else {
            reranked.words.copyOfRange(0, barSize)
        }
        val barNativeIndices = if (barSize == reranked.nativeIndices.size) {
            reranked.nativeIndices
        } else {
            reranked.nativeIndices.copyOfRange(0, barSize)
        }
        val maxSpanCount = maxSpanCountPref.getValue()
        when (fillStyle) {
            NeverFillWidth -> {
                layoutMinWidth = 0
                layoutFlexGrow = 0f
                secondLayoutPassNeeded = false
            }
            AutoFillWidth -> {
                layoutMinWidth = view.width / maxSpanCount - dividerDrawable.intrinsicWidth
                layoutFlexGrow = if (barCandidates.size < maxSpanCount) 0f else 1f
                // [^1] total candidates count < maxSpanCount
                secondLayoutPassNeeded = barCandidates.size < maxSpanCount
                secondLayoutPassDone = false
            }
            AlwaysFillWidth -> {
                layoutMinWidth = 0
                layoutFlexGrow = 1f
                secondLayoutPassNeeded = false
            }
        }
        adapter.updateCandidatesWithMapping(
            data = barCandidates,
            total = total,
            nativeIndices = barNativeIndices,
            predictionMode = false
        )
    }

    companion object {
        private const val PENDING_PREDICTION_TTL_MS = 450L
        private const val HORIZONTAL_BAR_MAX_ITEMS = 16
        private const val DEEP_RECALL_EXTRA_LIMIT = 192
    }
}
