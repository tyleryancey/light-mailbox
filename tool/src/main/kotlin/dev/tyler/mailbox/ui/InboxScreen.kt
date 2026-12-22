package dev.tyler.mailbox.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightGrid
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightLazyScrollView
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import dev.tyler.mailbox.data.MailRepository
import dev.tyler.mailbox.data.Mailbox
import dev.tyler.mailbox.data.openMail
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

class InboxViewModel(private val mail: MailRepository, private val id: Long) : LightViewModel<Unit>() {
    private val shows = MutableStateFlow(0)
    private val box = mail.mailboxes.mapNotNull { all -> all.find { it.account.id == id } }

    val state: StateFlow<InboxState?> = combine(box, mail.loading, mail.checking, shows) { box: Mailbox, loading, checking, _ -> Triple(box, loading[id], checking) }
        .shownAs(InboxState::changesAt) { (box, loading, checking), now -> inboxState(box, loading, checking, now, ZoneId.systemDefault()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) = shows.update { it + 1 }

    /** Opening a message and leaving the list both end the offer to undo. */
    override fun onScreenHide(screen: SimpleLightScreen<Unit>) {
        val id = id
        mail.act { release(id) }
    }

    fun loadMore() {
        val id = id
        mail.act { loadMore(id) }
    }

    fun undo(uid: Long) {
        val id = id
        mail.act { undo(id, uid) }
    }
}

class InboxScreen(sealedActivity: SealedLightActivity, private val id: Long) : LightScreen<Unit, InboxViewModel>(sealedActivity) {
    override val viewModelClass: Class<InboxViewModel> get() = InboxViewModel::class.java
    override fun createViewModel() = InboxViewModel(openMail(lightContext), id)

    /** Kept here, since what is only remembered in the content is gone after a message was opened. */
    private val place = LazyListState()

    @Composable
    override fun Content() {
        val current by viewModel.state.collectAsState()
        val state = current
        Frame(
            center = LightTopBarCenter.TwoLineDetail(state?.title.orEmpty(), state?.detail.orEmpty()),
            onBack = { goBack() },
            bar = state?.undo?.let { listOf(LightBarButton.Text(it.label, onClick = { viewModel.undo(it.uid) })) },
        ) {
            // The SDK leaves room at the edge only for its scroll bar, which a short list does not have.
            val room = LightGrid.HEIGHT - TOP_BAR - if (state?.undo != null) BOTTOM_BAR else 0f
            val margin = if (state != null && (state.rows.size + 1) * ROW_HEIGHT <= room) Modifier.padding(end = 1f.gridUnitsAsDp()) else Modifier
            if (state != null) LightLazyScrollView(margin.fillMaxSize(), listState = place, uniformItemHeightGridUnits = ROW_HEIGHT) {
                items(state.rows, key = { it.uid }) { row -> MessageLine(row) { navigateTo({ MessageScreen(it, id, state.uidValidity, row.uid) }) } }
                item { Ending(state.end, state.more, viewModel::loadMore) }
            }
        }
    }
}

@Composable
private fun MessageLine(row: InboxRow, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(ROW_HEIGHT.gridUnitsAsDp()).lightClickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(MARK_WIDTH.gridUnitsAsDp())) { if (row.unread) Dot(Modifier.semantics { contentDescription = "Unread" }) }
                LightText(row.sender, LightTextVariant.Copy, Modifier.weight(1f), lighten = !row.unread, maxLines = 1, overflow = TextOverflow.Ellipsis)
                LightText(row.time, LightTextVariant.Detail, Modifier.padding(start = 0.6f.gridUnitsAsDp()), lighten = true)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                LightText(row.subject, LightTextVariant.Paragraph, Modifier.padding(start = MARK_WIDTH.gridUnitsAsDp()).weight(1f), lighten = true, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (row.flagged) LightIcon(LightIcons.STAR, size = 1.2f, contentDescription = "Flagged")
            }
        }
    }
}

/** The list ends in a sentence, and at most one thing to press. */
@Composable
private fun Ending(end: String, more: LoadMore?, onLoad: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(start = MARK_WIDTH.gridUnitsAsDp(), top = 0.9f.gridUnitsAsDp(), bottom = 0.9f.gridUnitsAsDp()), Arrangement.Top) {
        LightText(end, LightTextVariant.Detail, lighten = true)
        when (more) {
            LoadMore.OFFERED -> LightText("LOAD 25 MORE", LightTextVariant.Button, Modifier.fillMaxWidth().lightClickable(onClick = onLoad).padding(vertical = 1.2f.gridUnitsAsDp()))
            LoadMore.RUNNING -> LightText("Loading…", LightTextVariant.Copy, Modifier.padding(vertical = 1.2f.gridUnitsAsDp()), lighten = true)
            null -> Unit
        }
    }
}

private const val ROW_HEIGHT = 4.5f

/** The heights of the SDK's bars, which it keeps to itself. */
private const val TOP_BAR = 3f
private const val BOTTOM_BAR = 4f
