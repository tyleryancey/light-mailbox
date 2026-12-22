package dev.tyler.mailbox.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBarItem
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import dev.tyler.mailbox.data.MailRepository
import dev.tyler.mailbox.data.openMail
import dev.tyler.mailbox.engine.sync.Change
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.stateIn

/** The message on screen, or that it is gone from the list. */
sealed interface Shown {
    data object Gone : Shown
    data class Here(val message: MessageState, val text: String?) : Shown
}

class MessageViewModel(private val mail: MailRepository, private val id: Long, uid: Long) : LightViewModel<Unit>() {
    private val uid = MutableStateFlow(uid)

    /** The mailbox that [uid] is a number of: the one of the list this was opened from. */
    private var uidValidity: Long? = null

    val state: StateFlow<Shown?> = combine(mail.mailboxes.mapNotNull { all -> all.find { it.account.id == id } }, this.uid) { box, uid ->
        if (uidValidity == null) uidValidity = box.account.uidValidity
        val message = messageState(box, uid, ZoneId.systemDefault(), Instant.now()).takeIf { box.account.uidValidity == uidValidity }
        if (message == null) Shown.Gone else Shown.Here(message, if (message.hasText) mail.text(id, uid) else null)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun tap(message: MessageState, change: Change) {
        val id = id
        val uidValidity = uidValidity ?: return
        mail.act { tap(id, uidValidity, message.uid, change) }
    }

    fun show(next: Long) {
        uid.value = next
    }
}

class MessageScreen(sealedActivity: SealedLightActivity, private val id: Long, private val uid: Long) : LightScreen<Unit, MessageViewModel>(sealedActivity) {
    override val viewModelClass: Class<MessageViewModel> get() = MessageViewModel::class.java
    override fun createViewModel() = MessageViewModel(openMail(lightContext), id, uid)

    @Composable
    override fun Content() {
        val state by viewModel.state.collectAsState()
        val here = state as? Shown.Here
        // An archive or a move to Trash returns to the list, and so does a check that finds the message gone.
        LaunchedEffect(state) { if (state == Shown.Gone) goBack() }
        Frame(
            center = LightTopBarCenter.Text(here?.message?.sender.orEmpty()),
            onBack = { goBack() },
            bar = here?.message?.let { bar(it) } ?: emptyList(),
        ) {
            if (here != null) Letter(here)
        }
    }

    /** One that cannot be used leaves its place empty, so that the others stay where they are. */
    @Composable
    private fun bar(message: MessageState): List<LightBottomBarItem?> = listOf(
        LightBarButton.Icon(readStatePainter(message.seen), { viewModel.tap(message, if (message.seen) Change.MARK_UNREAD else Change.MARK_READ) }, if (message.seen) "Mark unread" else "Mark read"),
        LightBarButton.LightIcon(
            if (message.flagged) LightIcons.STAR else LightIcons.STAR_OUTLINE,
            { viewModel.tap(message, if (message.flagged) Change.UNFLAG else Change.FLAG) }, if (message.flagged) "Remove flag" else "Flag",
        ),
        LightBarButton.Icon(archivePainter(), { viewModel.tap(message, Change.ARCHIVE) }, "Archive").takeIf { message.canArchive },
        LightBarButton.LightIcon(LightIcons.TRASH, { viewModel.tap(message, Change.TRASH) }, "Move to Trash").takeIf { message.canTrash },
        message.next?.let { next -> LightBarButton.LightIcon(LightIcons.DOWN, { viewModel.show(next) }, "Next message") },
    )
}

@Composable
private fun Letter(shown: Shown.Here) {
    val message = shown.message
    // Each message starts at its top.
    val scroll = remember(message.uid) { ScrollState(0) }
    LightScrollView(Modifier.fillMaxSize(), scrollState = scroll) {
        Column(Modifier.fillMaxWidth().padding(vertical = 0.6f.gridUnitsAsDp()), Arrangement.spacedBy(0.75f.gridUnitsAsDp())) {
            LightText(message.subject, LightTextVariant.Subheading)
            LightText(listOf(message.address, message.time).filter { it.isNotEmpty() }.joinToString("\n"), LightTextVariant.Detail, lighten = true)
            shown.text?.let { LightText(it, LightTextVariant.Paragraph) }
            if (message.notes.isNotEmpty()) LightText(message.notes.joinToString("\n"), LightTextVariant.Detail, lighten = true)
        }
    }
}
