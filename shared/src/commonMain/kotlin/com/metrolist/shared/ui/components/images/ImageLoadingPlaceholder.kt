package com.metrolist.shared.ui.components.images

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics

@Composable
internal fun ImageLoadingPlaceholder(
    modifier: Modifier = Modifier,
    @Suppress("UNUSED_PARAMETER") animated: Boolean = true,
) {
    Box(
        modifier =
            modifier
                .clearAndSetSemantics { }
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
    )
}
