package com.xyecoc.mail.ui.screens.inbox

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import com.xyecoc.mail.data.model.MailPreview
import kotlin.math.roundToInt

internal enum class ArrivalMotion { NONE, REVEAL, SCROLL }

// Folder previews are sorted by descending mail ID. Edits and older pages
// therefore never count as arrivals.
internal fun arrivalMotion(
    previous: MailPreview?,
    latest: MailPreview?,
    folder: String,
    previousVisible: Boolean,
): ArrivalMotion {
    if (previous == null || latest == null || latest.id <= previous.id) return ArrivalMotion.NONE
    if (previous.folder != folder || latest.folder != folder) return ArrivalMotion.NONE
    return if (previousVisible) ArrivalMotion.REVEAL else ArrivalMotion.SCROLL
}

internal class MailArrival(val previousId: Long, val motion: ArrivalMotion) {
    val progress = Animatable(0f)
}

internal data class InboxRows(val mails: List<MailPreview>, val arrival: MailArrival? = null)

@Composable
internal fun rememberInboxRows(
    mails: List<MailPreview>,
    folder: String,
    enabled: Boolean,
    unreadOnly: Boolean,
    listState: LazyListState,
    firstMailIndex: Int,
): InboxRows {
    var rows by remember(folder, enabled, unreadOnly) { mutableStateOf(InboxRows(mails)) }
    // Read the old layout before passing the new rows to LazyColumn. Otherwise
    // Compose can anchor the old first item and leave new mail above the screen.
    LaunchedEffect(mails) {
        val previous = rows.mails.firstOrNull()
        val layout = listState.layoutInfo
        val wasVisible = previous != null && layout.visibleItemsInfo.any {
            it.key == previous.id && it.offset < layout.viewportEndOffset &&
                it.offset + it.size > layout.viewportStartOffset
        }
        val motion = if (enabled) arrivalMotion(previous, mails.firstOrNull(), folder, wasVisible)
            else ArrivalMotion.NONE
        if (motion == ArrivalMotion.NONE) {
            rows = rows.copy(mails = mails)
        } else {
            rows = InboxRows(mails, MailArrival(requireNotNull(previous).id, motion))
            if (motion == ArrivalMotion.REVEAL) {
                listState.requestScrollToItem(if (listState.canScrollBackward) firstMailIndex else 0)
            }
        }
    }
    LaunchedEffect(rows.arrival) {
        val arrival = rows.arrival ?: return@LaunchedEffect
        when (arrival.motion) {
            ArrivalMotion.REVEAL -> arrival.progress.animateTo(
                1f, tween(340, easing = FastOutSlowInEasing),
            )
            ArrivalMotion.SCROLL -> listState.animateScrollToItem(firstMailIndex)
            ArrivalMotion.NONE -> Unit
        }
        if (rows.arrival === arrival) rows = rows.copy(arrival = null)
    }
    return rows
}

internal fun Modifier.revealNewMail(id: Long, arrival: MailArrival?): Modifier {
    if (arrival?.motion != ArrivalMotion.REVEAL || id <= arrival.previousId) return this
    return clipToBounds().layout { measurable, constraints ->
        val card = measurable.measure(constraints)
        val height = (card.height * arrival.progress.value).roundToInt().coerceAtLeast(1)
        layout(card.width, height) { card.placeRelative(0, height - card.height) }
    }.graphicsLayer { alpha = arrival.progress.value }
}
