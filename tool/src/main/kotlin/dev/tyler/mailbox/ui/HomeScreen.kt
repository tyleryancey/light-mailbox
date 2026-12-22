package dev.tyler.mailbox.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.InitialScreen
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import dev.tyler.mailbox.data.MailRepository
import dev.tyler.mailbox.data.openMail
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

class HomeViewModel(private val mail: MailRepository) : LightViewModel<Unit>() {
    /** Counts the times the screen came up, since the clock has moved on by then. */
    private val shows = MutableStateFlow(0)

    /** Null for the moment before the store is read. */
    val state: StateFlow<HomeState?> = combine(mail.mailboxes, mail.checking, mail.connectedTo, shows) { boxes, checking, sending, _ -> Triple(boxes, checking, sending) }
        .shownAs(HomeState::changesAt) { (boxes, checking, sending), now -> homeState(boxes, checking, sending, now, ZoneId.systemDefault()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) = shows.update { it + 1 }

    fun check() = mail.act { check() }
}

@InitialScreen
class HomeScreen(sealedActivity: SealedLightActivity) : LightScreen<Unit, HomeViewModel>(sealedActivity) {
    override val viewModelClass: Class<HomeViewModel> get() = HomeViewModel::class.java
    override fun createViewModel(): HomeViewModel {
        Opened.endLast()
        return HomeViewModel(openMail(lightContext).apply { dropFiles() })
    }

    @Composable
    override fun Content() {
        val state by viewModel.state.collectAsState()
        val rows = state?.rows
        Frame(
            center = LightTopBarCenter.Text("Mailbox"),
            onBack = null,
            right = LightBarButton.LightIcon(LightIcons.SETTINGS, onClick = { navigateTo(::AccountsScreen) }, contentDescription = "Accounts").takeIf { !rows.isNullOrEmpty() },
            bar = listOfNotNull(state?.button?.let { LightBarButton.Text(it.label, enabled = it.enabled, onClick = viewModel::check) }),
        ) {
            when {
                rows == null -> Unit
                rows.isEmpty() -> ProviderChoice("Add an account to read its mail here.") { provider -> navigateTo({ HowScreen(it, provider, null) }) }
                else -> LightScrollView(Modifier.fillMaxSize()) {
                    for (row in rows) AccountRow(row) { navigateTo({ InboxScreen(it, row.id) }) }
                }
            }
        }
    }
}

@Composable
private fun AccountRow(row: HomeRow, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().lightClickable(onClick = onClick).heightIn(min = 4.5f.gridUnitsAsDp()).padding(vertical = 0.35f.gridUnitsAsDp()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(MARK_WIDTH.gridUnitsAsDp())) { if (row.dot) Dot() }
                LightText(row.address, LightTextVariant.Copy, Modifier.weight(1f), lighten = !row.bright, maxLines = 1, overflow = TextOverflow.Ellipsis)
                row.time?.let { LightText(it, LightTextVariant.Detail, Modifier.padding(start = 0.6f.gridUnitsAsDp()), lighten = true) }
            }
            val indent = Modifier.padding(start = MARK_WIDTH.gridUnitsAsDp())
            LightText(row.line, LightTextVariant.Paragraph, indent, lighten = !row.bright)
            row.note?.let { LightText(it, LightTextVariant.Detail, indent, lighten = true) }
        }
    }
}

/** The column that the unread dot stands in. */
const val MARK_WIDTH = 1.25f
