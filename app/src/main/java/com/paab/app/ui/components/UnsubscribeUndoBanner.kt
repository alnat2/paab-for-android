package com.paab.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
fun UnsubscribeUndoBanner(
    podcastTitle: String,
    secondsRemaining: Int,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier,
    onDismiss: (() -> Unit)? = null
) {
    val normalizedTitle = podcastTitle.trim()
    val subject = if (normalizedTitle.startsWith("The ", ignoreCase = true)) {
        normalizedTitle
    } else {
        "The $normalizedTitle"
    }
    PaabStatusBanner(
        message = "$subject podcast will be unsubscribed in $secondsRemaining sec",
        type = StatusBannerType.Info,
        actionLabel = "Undo",
        onAction = onUndo,
        onDismiss = onDismiss,
        modifier = modifier
    )
}
