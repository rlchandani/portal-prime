/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private const val STATUS_FILL_ALPHA = .22f

/**
 * A new feature's status label and sentence, inside its switch row. The label is written out in the
 * normal text colour on a tint, so it reads the same without colour vision and in both themes.
 */
@Composable
internal fun FeatureStatusNote(status: FeatureStatus, modifier: Modifier = Modifier) {
    Column(modifier) {
        FeatureStageLabel(status.stage)
        Text(status.detail, color = IosSecondary, fontSize = Sizes.rowSub, lineHeight = 28.sp,
            modifier = Modifier.padding(top = 6.dp))
    }
}

/** The label alone, where the sentence has no room (the "Add a widget" tile, which speaks it). */
@Composable
internal fun FeatureStageLabel(stage: FeatureStage, modifier: Modifier = Modifier) {
    val tint: Color = when (stage) {
        FeatureStage.EXPERIMENTAL -> AdvancedBadgeColor
        FeatureStage.TESTING -> IosBlue
        FeatureStage.STABLE -> IosGreen
    }
    Text(stage.label, color = IosLabel, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold,
        modifier = modifier.semantics { contentDescription = "Status: ${stage.label}" }
            .background(tint.copy(alpha = STATUS_FILL_ALPHA), RoundedCornerShape(7.dp))
            .padding(horizontal = 9.dp, vertical = 3.dp))
}
