package dev.tyler.mailbox.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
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
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.designVerticalPxToSp
import com.thelightphone.sdk.ui.gridUnitsAsDp
import dev.tyler.mailbox.data.MailRepository
import dev.tyler.mailbox.data.openMail
import dev.tyler.mailbox.engine.mime.readMarks
import dev.tyler.mailbox.engine.sync.Change
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.stateIn
import java.time.Instant
import java.time.ZoneId

/** The message on screen, or that it is gone from the list. */
sealed interface Shown {
    data object Gone : Shown
    data class Here(val message: MessageState, val text: String?) : Shown
}

/** [uidValidity] says which mailbox [uid] is a number of: the one of the list this was opened from. */
class MessageViewModel(private val mail: MailRepository, private val id: Long, private val uidValidity: Long?, uid: Long) : LightViewModel<Unit>() {
    private val uid = MutableStateFlow(uid)

    val state: StateFlow<Shown?> = combine(mail.mailboxes.mapNotNull { all -> all.find { it.account.id == id } }, this.uid) { box, uid ->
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

class MessageScreen(sealedActivity: SealedLightActivity, private val id: Long, private val uidValidity: Long?, private val uid: Long) : LightScreen<Unit, MessageViewModel>(sealedActivity) {
    override val viewModelClass: Class<MessageViewModel> get() = MessageViewModel::class.java
    override fun createViewModel() = MessageViewModel(openMail(lightContext), id, uidValidity, uid)

    /** Kept here, since what is only remembered in the content is gone after a file was opened. Each message starts at its top. */
    private var place = uid to ScrollState(0)

    private fun placeIn(uid: Long): ScrollState {
        if (place.first != uid) place = uid to ScrollState(0)
        return place.second
    }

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
            if (here != null) Letter(here, placeIn(here.message.uid)) { row -> uidValidity?.let { validity -> navigateTo({ FileScreen(it, id, validity, here.message.uid, row) }) } }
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
private fun Letter(shown: Shown.Here, place: ScrollState, onOpen: (FileRow) -> Unit) {
    val message = shown.message
    LightScrollView(Modifier.fillMaxSize(), scrollState = place) {
        Column(Modifier.fillMaxWidth().padding(vertical = 0.6f.gridUnitsAsDp()), Arrangement.spacedBy(0.75f.gridUnitsAsDp())) {
            LightText(message.subject, LightTextVariant.Subheading)
            LightText(listOf(message.address, message.time).filter { it.isNotEmpty() }.joinToString("\n"), LightTextVariant.Detail, lighten = true)
            shown.text?.let { Words(it) }
            if (message.notes.isNotEmpty()) LightText(message.notes.joinToString("\n"), LightTextVariant.Detail, lighten = true)
            if (message.files.isNotEmpty()) Column { for (row in message.files) FileLine(row) { onOpen(row) } }
        }
    }
}

/** The text of a message in the SDK's own paragraph style. LightText has one weight, and this needs two. */
@Composable
private fun Words(text: String) {
    val marked = remember(text) { readMarks(text) }
    val styled = remember(marked) {
        buildAnnotatedString {
            append(marked.text)
            for (run in marked.runs) addStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = if (run.isHeading) HEADING_SIZE else TextUnit.Unspecified), run.start, run.end)
        }
    }
    val style = LightThemeTokens.typography.paragraph
    BasicText(
        styled,
        style = style.copy(
            color = LightThemeTokens.colors.content,
            fontSize = style.fontSize.value.designVerticalPxToSp(),
            lineHeight = style.lineHeight.value.designVerticalPxToSp(),
        ),
    )
}

private val HEADING_SIZE = 1.2.em
