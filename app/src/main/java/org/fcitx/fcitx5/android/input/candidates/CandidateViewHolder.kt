/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2024-2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input.candidates

import androidx.recyclerview.widget.RecyclerView
import org.fcitx.fcitx5.android.core.CandidateWord

class CandidateViewHolder(val ui: CandidateItemUi) : RecyclerView.ViewHolder(ui.root) {
    var idx = -1
        private set

    var candidate: CandidateWord = CandidateWord.Empty
        private set

    private var highlighted = false
    private var prediction = false
    private var primaryPrediction = false

    fun update(
        newIndex: Int,
        newCandidate: CandidateWord,
        isHighlighted: Boolean = false,
        isPrediction: Boolean = false,
        isPrimaryPrediction: Boolean = false
    ) {
        idx = newIndex
        if (candidate != newCandidate ||
            highlighted != isHighlighted ||
            prediction != isPrediction ||
            primaryPrediction != isPrimaryPrediction
        ) {
            candidate = newCandidate
            highlighted = isHighlighted
            prediction = isPrediction
            primaryPrediction = isPrimaryPrediction
            ui.updateCandidate(newCandidate, isHighlighted, isPrediction, isPrimaryPrediction)
        }
    }

    fun clear() {
        update(-1, CandidateWord.Empty, false, false, false)
    }
}
