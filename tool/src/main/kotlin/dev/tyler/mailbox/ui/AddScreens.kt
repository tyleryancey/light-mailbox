package dev.tyler.mailbox.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.LightQrCodeScanner
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.rememberKeyboardOptions
import com.thelightphone.sdk.textentry.LightTextEditResult
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextInputEditor
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import dev.tyler.mailbox.data.Account
import dev.tyler.mailbox.data.AddResult
import dev.tyler.mailbox.data.MailRepository
import dev.tyler.mailbox.data.openMail
import dev.tyler.mailbox.engine.Provider
import dev.tyler.mailbox.engine.account.AccountCode
import dev.tyler.mailbox.engine.account.cleanAddress
import dev.tyler.mailbox.engine.account.cleanPassword
import dev.tyler.mailbox.engine.account.parseAccountCode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * What an app password is and where to make one, then two ways to give it: typed, or in a code. With [account], it is
 * a new password for that one, and only the password is asked for. The result is that it worked.
 */
class HowScreen(sealedActivity: SealedLightActivity, private val provider: Provider, private val account: Account?) : SimpleLightScreen<Unit>(sealedActivity) {
    private var refusal by mutableStateOf<String?>(null)

    /** Kept while this screen is open, so that a mistyped password does not cost the address too. */
    private var address = account?.address.orEmpty()

    /**
     * What to open once this screen is back. The SDK's editor gives its result just before it closes, and what it then
     * closes is the topmost screen: one that was opened from the result itself would be gone at once.
     */
    private var next by mutableStateOf<(() -> Unit)?>(null)

    @Composable
    override fun Content() {
        LaunchedEffect(next) {
            val open = next ?: return@LaunchedEffect
            next = null
            open()
        }
        Frame(
            LightTopBarCenter.Text(if (account == null) "Add ${provider.shownName}" else account.address), onBack = { goBack() },
            bar = listOf(LightBarButton.Text("TYPE IT", onClick = ::type), LightBarButton.Text("SCAN CODE", onClick = { refusal = null; navigateTo(::ScanScreen, ::scanned) })),
        ) {
            LightScrollView(Modifier.fillMaxSize()) {
                val gap = Modifier.padding(top = 0.7f.gridUnitsAsDp())
                LightText("App password", LightTextVariant.Subheading, Modifier.padding(top = 0.6f.gridUnitsAsDp()))
                refusal?.let { LightText(it, LightTextVariant.Paragraph, gap) }
                for (paragraph in howTo(provider)) LightText(paragraph, LightTextVariant.Paragraph, gap, lighten = refusal != null)
            }
        }
    }

    private fun type() {
        refusal = null
        if (account != null) typePassword() else editText("${provider.shownName} address", address, singleLine = true, autoCapitalize = false, submitLabel = "NEXT") { result ->
            if (result !is LightTextEditResult.Submitted) return@editText
            address = result.text.trim()
            if (cleanAddress(address) == null) refusal = "That isn’t a mail address." else next = ::typePassword
        }
    }

    private fun typePassword() = navigateTo(::PasswordScreen) { text ->
        val password = cleanPassword(text)
        if (password == null) refusal = "That can’t be an app password." else next = { signIn(AccountCode(provider, cleanAddress(address) ?: address, password)) }
    }

    private fun scanned(text: String) {
        val code = parseAccountCode(text)
        when {
            code == null -> refusal = "That code isn’t from the Mailbox helper."
            account != null && (code.provider != account.provider || !code.address.equals(account.address, ignoreCase = true)) -> refusal = "That code is for another account."
            else -> next = { signIn(code) }
        }
    }

    private fun signIn(code: AccountCode) = navigateTo({ SignInScreen(it, code, account?.id) }) { goBack(Unit) }
}

/**
 * What was typed. The SDK's [editText] would do, but it keeps its text in the state that Android saves for the activity,
 * in plain form and outside this process. Here the text goes no further than the screen.
 */
class PasswordScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<String>(sealedActivity) {
    @Composable
    override fun Content() {
        val colors by LightThemeController.colors.collectAsState()
        val state = remember { TextFieldState() }
        val options = rememberKeyboardOptions()
        LightTheme(colors = colors) {
            LightTextInputEditor(
                title = "App password", state = state, onSubmit = { goBack(it.toString()) }, onBack = { goBack() },
                keyboardOptionsFlow = options, modifier = Modifier.background(LightThemeTokens.colors.background),
                submitLabel = "SIGN IN", autoCapitalize = false, password = true,
            )
        }
    }
}

/** Gives the text of the first code it sees, whatever it is. */
class ScanScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<String>(sealedActivity) {
    @Composable
    override fun Content() {
        val colors by LightThemeController.colors.collectAsState()
        var seen by remember { mutableStateOf<String?>(null) }
        // Not from the scanner's own callback, which runs while the camera is still busy with this screen.
        LaunchedEffect(seen) { seen?.let { goBack(it) } }
        LightTheme(colors = colors) {
            LightQrCodeScanner(title = "Scan the code", onBack = { goBack() }, onScanned = { if (seen == null) seen = it })
        }
    }
}

class SignInViewModel(private val mail: MailRepository, private val code: AccountCode, private val id: Long?) : LightViewModel<Unit>() {
    private val ended = MutableStateFlow<AddResult?>(null)

    /** Null while signing in. */
    val result: StateFlow<AddResult?> = ended

    init {
        signIn()
    }

    /** In this screen's own scope: leaving it gives up, closes the connection and keeps nothing. */
    fun signIn() {
        ended.value = null
        viewModelScope.launch { ended.value = if (id == null) mail.add(code.provider, code.address, code.password) else mail.changePassword(id, code.password) }
    }
}

/** Tries the password before anything is kept. */
class SignInScreen(sealedActivity: SealedLightActivity, private val code: AccountCode, private val id: Long?) : LightScreen<Unit, SignInViewModel>(sealedActivity) {
    override val viewModelClass: Class<SignInViewModel> get() = SignInViewModel::class.java
    override fun createViewModel() = SignInViewModel(openMail(lightContext), code, id)

    @Composable
    override fun Content() {
        val result by viewModel.result.collectAsState()
        LaunchedEffect(result) { if (result is AddResult.Added) goBack(Unit) }
        val problem = result?.let(::sentence)
        Frame(
            LightTopBarCenter.Text(code.address), onBack = { goBack() },
            bar = listOfNotNull(LightBarButton.Text("TRY AGAIN", onClick = viewModel::signIn).takeIf { result?.let(::canRepeat) == true }),
        ) {
            LightText(problem ?: "Signing in…", LightTextVariant.Copy, Modifier.padding(top = 1f.gridUnitsAsDp(), end = 1f.gridUnitsAsDp()))
        }
    }
}
