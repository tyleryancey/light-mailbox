package dev.tyler.mailbox.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import dev.tyler.mailbox.data.Fetching
import dev.tyler.mailbox.data.MailRepository
import dev.tyler.mailbox.data.openMail
import dev.tyler.mailbox.engine.Limits
import dev.tyler.mailbox.engine.mime.Attached
import dev.tyler.mailbox.engine.mime.MessageText
import dev.tyler.mailbox.engine.mime.fileText
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface FileState {
    class Getting(val words: String) : FileState
    class Text(val text: MessageText) : FileState
    class Not(val sentence: String, val canRepeat: Boolean) : FileState
}

/** Fetches one file for as long as its screen is open, and deletes it afterwards. */
class FileViewModel(private val mail: MailRepository, private val id: Long, private val uidValidity: Long, private val uid: Long, private val file: Attached) : LightViewModel<Unit>() {
    private val now = MutableStateFlow<FileState>(FileState.Getting(progress(0, file.bytes)))
    val state: StateFlow<FileState> = now
    private var here: File? = null

    init {
        get()
    }

    fun get() {
        here?.delete()
        now.value = FileState.Getting(progress(0, file.bytes))
        viewModelScope.launch {
            val result = mail.fetch(id, uidValidity, uid, file) { now.value = FileState.Getting(progress(it, file.bytes)) }
            val stored = (result as? Fetching.Here)?.file
            here = stored
            now.value = if (stored == null) FileState.Not(sentence(result).orEmpty(), canRepeat(result)) else open(stored)
        }
    }

    private suspend fun open(stored: File): FileState = withContext(Dispatchers.IO) {
        try {
            // No letter takes more than four bytes.
            val bytes = stored.inputStream().use { it.readNBytes(Limits.FILE_CHARS * 4) }
            FileState.Text(fileText(bytes, file.charset, isWhole = bytes.size.toLong() == stored.length()))
        } catch (e: IOException) {
            FileState.Not(sentence(Fetching.NotStored).orEmpty(), canRepeat = true)
        }
    }

    override fun onCleared() {
        here?.delete()
    }
}

class FileScreen(sealedActivity: SealedLightActivity, private val id: Long, private val uidValidity: Long, private val uid: Long, private val row: FileRow) : LightScreen<Unit, FileViewModel>(sealedActivity) {
    override val viewModelClass: Class<FileViewModel> get() = FileViewModel::class.java
    override fun createViewModel() = FileViewModel(openMail(lightContext), id, uidValidity, uid, row.file)

    @Composable
    override fun Content() {
        val current by viewModel.state.collectAsState()
        val state = current
        Frame(
            LightTopBarCenter.Text(row.name), onBack = { goBack() },
            bar = when (state) {
                is FileState.Getting -> listOf(LightBarButton.Text("CANCEL", onClick = { goBack() }))
                is FileState.Not -> if (state.canRepeat) listOf(LightBarButton.Text("TRY AGAIN", onClick = viewModel::get)) else emptyList()
                is FileState.Text -> null
            },
        ) {
            val top = Modifier.padding(top = 1f.gridUnitsAsDp(), end = 1f.gridUnitsAsDp())
            when (state) {
                is FileState.Getting -> LightText(state.words, LightTextVariant.Copy, top)
                is FileState.Not -> LightText(state.sentence, LightTextVariant.Copy, top)
                is FileState.Text -> TextFile(state.text)
            }
        }
    }
}

@Composable
private fun TextFile(text: MessageText) {
    LightScrollView(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().padding(vertical = 0.6f.gridUnitsAsDp()), Arrangement.spacedBy(0.75f.gridUnitsAsDp())) {
            LightText(text.text.ifBlank { "There is nothing in this file." }, LightTextVariant.Paragraph)
            if (text.cut) LightText("This file continues on a computer.", LightTextVariant.Detail, lighten = true)
        }
    }
}

/** One file below a message. Only one that opens here can be pressed. */
@Composable
fun FileLine(row: FileRow, onOpen: () -> Unit) {
    Column((if (row.canOpen) Modifier.lightClickable(onClick = onOpen) else Modifier).fillMaxWidth().padding(vertical = 0.5f.gridUnitsAsDp())) {
        LightText(row.name, LightTextVariant.Copy, lighten = !row.canOpen, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (row.detail.isNotEmpty()) LightText(row.detail, LightTextVariant.Detail, lighten = true)
    }
}
