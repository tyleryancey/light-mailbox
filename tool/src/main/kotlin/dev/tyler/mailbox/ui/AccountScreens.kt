package dev.tyler.mailbox.ui

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import dev.tyler.mailbox.data.Account
import dev.tyler.mailbox.data.openMail
import dev.tyler.mailbox.engine.Provider

class AccountsScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Unit>(sealedActivity) {
    private val mail = openMail(lightContext)

    @Composable
    override fun Content() {
        val boxes by remember { mail.mailboxes }.collectAsState(null)
        Frame(LightTopBarCenter.Text("Accounts"), onBack = { goBack() }, bar = listOf(LightBarButton.Text("ADD ACCOUNT", onClick = { navigateTo(::AddScreen) }))) {
            LightScrollView(Modifier.fillMaxSize()) {
                for (box in boxes.orEmpty()) LightText(
                    box.account.address, LightTextVariant.Copy, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().lightClickable { navigateTo({ AccountScreen(it, box.account) }) }.padding(vertical = 1f.gridUnitsAsDp()),
                )
            }
        }
    }
}

/** What can be done with one account: give it a new app password, or take it off the phone. */
class AccountScreen(sealedActivity: SealedLightActivity, private val account: Account) : SimpleLightScreen<Unit>(sealedActivity) {
    @Composable
    override fun Content() {
        Frame(LightTopBarCenter.Text(account.address), onBack = { goBack() }) {
            Choice("New password") { navigateTo({ HowScreen(it, account.provider, account) }) { goBack(Unit) } }
            Choice("Remove") { navigateTo({ RemoveScreen(it, account) }) { goBack(Unit) } }
        }
    }
}

class RemoveScreen(sealedActivity: SealedLightActivity, private val account: Account) : SimpleLightScreen<Unit>(sealedActivity) {
    private val mail = openMail(lightContext)

    @Composable
    override fun Content() {
        Frame(
            LightTopBarCenter.Text(account.address), onBack = { goBack() },
            bar = listOf(
                LightBarButton.Text("REMOVE", onClick = { val id = account.id; mail.act { remove(id) }; goBack(Unit) }),
                LightBarButton.Text("KEEP", onClick = { goBack() }),
            ),
        ) {
            LightText("Remove this account from this phone? Mail stays on the server.", LightTextVariant.Copy, Modifier.padding(top = 1f.gridUnitsAsDp(), end = 1f.gridUnitsAsDp()))
        }
    }
}

class AddScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Unit>(sealedActivity) {
    @Composable
    override fun Content() {
        Frame(LightTopBarCenter.Text("Add account"), onBack = { goBack() }) {
            ProviderChoice(null) { provider -> navigateTo({ HowScreen(it, provider, null) }) { goBack(Unit) } }
        }
    }
}

/** Two providers, by name. There is nowhere to give another server. */
@Composable
fun ColumnScope.ProviderChoice(intro: String?, onChoose: (Provider) -> Unit) {
    if (intro != null) LightText(intro, LightTextVariant.Paragraph, Modifier.padding(top = 1.2f.gridUnitsAsDp(), bottom = 0.8f.gridUnitsAsDp()), lighten = true)
    Choice(Provider.GMAIL.shownName) { onChoose(Provider.GMAIL) }
    Choice(Provider.ICLOUD.shownName) { onChoose(Provider.ICLOUD) }
    LightText("You will need an app password, made on a computer.", LightTextVariant.Detail, Modifier.padding(top = 0.8f.gridUnitsAsDp()), lighten = true)
}

val Provider.shownName: String get() = when (this) {
    Provider.GMAIL -> "Gmail"
    Provider.ICLOUD -> "iCloud"
}
