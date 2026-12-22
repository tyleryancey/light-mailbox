package dev.tyler.mailbox.ui

import android.graphics.ImageDecoder
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.audio.DefaultLightAudio
import com.thelightphone.sdk.audio.LightAudio
import com.thelightphone.sdk.audio.LightAudioPlayer
import com.thelightphone.sdk.audio.LightPlaybackState
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBarItem
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightProgressBar
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightThemeColors
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import dev.tyler.mailbox.data.Fetching
import dev.tyler.mailbox.data.MailRepository
import dev.tyler.mailbox.data.openMail
import dev.tyler.mailbox.engine.Limits
import dev.tyler.mailbox.engine.mime.Attached
import dev.tyler.mailbox.engine.mime.FileKind
import dev.tyler.mailbox.engine.mime.MessageText
import dev.tyler.mailbox.engine.mime.SoundIn
import dev.tyler.mailbox.engine.mime.fileText
import dev.tyler.mailbox.engine.mime.soundIn
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface FileState {
    class Getting(val words: String) : FileState
    class Text(val text: MessageText) : FileState
    class Picture(val image: ImageBitmap) : FileState
    class Sound(val player: LightAudioPlayer, val canJump: Boolean) : FileState
    class Not(val sentence: String, val canRepeat: Boolean) : FileState
}

/** Upright, and as sharp as is of use here. Null when this phone cannot read it. */
private fun picture(stored: File): ImageBitmap? = try {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(stored)) { decoder, info, _ ->
        decoder.setTargetSampleSize(everyNth(info.size.width, info.size.height) ?: throw IllegalStateException("too large"))
    }.asImageBitmap()
} catch (e: IOException) {
    null
} catch (e: RuntimeException) {
    null
} catch (e: OutOfMemoryError) {
    null
}

/** Reading a picture cannot be stopped, and can take much memory. So one at a time, also when its screen has closed. */
private val reading = Mutex()

private fun sound(stored: File): SoundIn? = try {
    RandomAccessFile(stored, "r").use { file ->
        soundIn(file.length()) { at, count ->
            if (at >= file.length()) return@soundIn ByteArray(0)
            file.seek(at)
            ByteArray(minOf(count.toLong(), file.length() - at).toInt()).also(file::readFully)
        }
    }
} catch (e: IOException) {
    null
}

private class SdkPlayer(private val made: LightAudioPlayer) : Player {
    override val position get() = made.positionMs.value
    override val duration get() = made.durationMs.value
    override val isPlaying get() = made.isPlaying.value
    override val hasEnded get() = made.playbackState.value == LightPlaybackState.Ended
    override fun play() = made.play()
    override fun pause() = made.pause()
    override fun seekTo(ms: Long) = made.seekTo(ms)
    override fun release() = made.release()
}

/** Fetches one file for as long as its screen is open, and deletes it afterwards. */
class FileViewModel(private val mail: MailRepository, private val id: Long, private val uidValidity: Long, private val uid: Long, private val file: Attached, private val audio: LightAudio) : LightViewModel<Unit>() {
    private val now = MutableStateFlow<FileState>(FileState.Getting(progress(0, file.bytes)))
    val state: StateFlow<FileState> = now
    private val opened = Opened.next()
    private var getting: Job? = null

    init {
        get()
    }

    fun get() {
        if (getting?.isActive == true) return
        now.value = FileState.Getting(progress(0, file.bytes))
        getting = viewModelScope.launch {
            val result = mail.fetch(id, uidValidity, uid, file) { now.value = FileState.Getting(progress(it, file.bytes)) }
            val stored = (result as? Fetching.Here)?.file
            stored?.let(opened::keep)
            now.value = if (stored == null) FileState.Not(sentence(result).orEmpty(), canRepeat(result)) else open(stored)
        }
    }

    private suspend fun open(stored: File): FileState = when (file.kind) {
        FileKind.SOUND -> withContext(Dispatchers.IO) { sound(stored) }?.let { FileState.Sound(player(stored), it.canJump) } ?: FileState.Not(cannotOpen(FileKind.SOUND), canRepeat = false)
        FileKind.PICTURE -> withContext(Dispatchers.IO) { reading.withLock { picture(stored) }?.let(FileState::Picture) ?: FileState.Not(cannotOpen(FileKind.PICTURE), canRepeat = false) }
        else -> withContext(Dispatchers.IO) {
            try {
                // No letter takes more than four bytes.
                val bytes = stored.inputStream().use { it.readNBytes(Limits.FILE_CHARS * 4) }
                FileState.Text(fileText(bytes, file.charset, isWhole = bytes.size.toLong() == stored.length()))
            } catch (e: IOException) {
                FileState.Not(sentence(Fetching.NotStored).orEmpty(), canRepeat = true)
            }
        }
    }

    /** Ready to be played, but silent until it is asked for. */
    private fun player(stored: File): LightAudioPlayer = audio.newPlayer().also { made ->
        opened.keep(SdkPlayer(made))
        made.setSource(stored)
        viewModelScope.launch {
            made.error.first { it != null }
            now.value = FileState.Not(cannotOpen(FileKind.SOUND), canRepeat = false)
        }
    }

    /** Leaving the tool, or a display that goes dark, looks the same from here. */
    override fun onAppPause() = opened.pause()

    override fun onScreenHide(screen: SimpleLightScreen<Unit>) = opened.pause()

    override fun onCleared() = opened.end()

    fun press() = opened.press()

    fun jump(by: Long) = opened.jump(by)
}

class FileScreen(private val sealedActivity: SealedLightActivity, private val id: Long, private val uidValidity: Long, private val uid: Long, private val row: FileRow) : LightScreen<Unit, FileViewModel>(sealedActivity) {
    override val viewModelClass: Class<FileViewModel> get() = FileViewModel::class.java
    override fun createViewModel() = FileViewModel(openMail(lightContext), id, uidValidity, uid, row.file, DefaultLightAudio(sealedActivity))

    @Composable
    override fun Content() {
        val current by viewModel.state.collectAsState()
        val state = current
        Frame(
            LightTopBarCenter.Text(row.name), onBack = { goBack() },
            bar = when (state) {
                is FileState.Getting -> listOf(LightBarButton.Text("CANCEL", onClick = { goBack() }))
                is FileState.Not -> if (state.canRepeat) listOf(LightBarButton.Text("TRY AGAIN", onClick = viewModel::get)) else emptyList()
                is FileState.Sound -> soundBar(state, viewModel)
                is FileState.Text, is FileState.Picture -> null
            },
        ) {
            val top = Modifier.padding(top = 1f.gridUnitsAsDp(), end = 1f.gridUnitsAsDp())
            when (state) {
                is FileState.Getting -> LightText(state.words, LightTextVariant.Copy, top)
                is FileState.Not -> LightText(state.sentence, LightTextVariant.Copy, top)
                is FileState.Text -> TextFile(state.text)
                is FileState.Picture -> PictureFile(state.image, row.name)
                is FileState.Sound -> SoundFile(state.player)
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

/** Whole at first. Two fingers, or two taps, make it larger. */
@Composable
private fun PictureFile(image: ImageBitmap, name: String) {
    BoxWithConstraints(Modifier.fillMaxSize().padding(top = 0.4f.gridUnitsAsDp(), end = 1f.gridUnitsAsDp(), bottom = 1f.gridUnitsAsDp()).clipToBounds(), Alignment.Center) {
        val placeWidth = constraints.maxWidth.toFloat()
        val placeHeight = constraints.maxHeight.toFloat()
        val (width, height) = fitted(image.width, image.height, placeWidth, placeHeight)
        var zoom by remember(image, placeWidth, placeHeight) { mutableStateOf(Zoom(placeWidth, placeHeight, width, height)) }
        Box(
            Modifier.fillMaxSize()
                .pointerInput(placeWidth, placeHeight) { detectTransformGestures { at, move, factor, _ -> zoom = zoom.by(factor, at.x, at.y, move.x, move.y) } }
                .pointerInput(placeWidth, placeHeight) { detectTapGestures(onDoubleTap = { zoom = zoom.tapped(it.x, it.y) }) },
            Alignment.Center,
        ) {
            val size = with(LocalDensity.current) { DpSize(width.toDp(), height.toDp()) }
            Image(
                image, name,
                Modifier.size(size).graphicsLayer {
                    scaleX = zoom.scale
                    scaleY = zoom.scale
                    translationX = zoom.x
                    translationY = zoom.y
                }.background(PAPER),
                contentScale = ContentScale.FillBounds,
            )
        }
    }
}

/** What a picture with clear places was made to lie on. On a black screen its black ink would be gone. */
private val PAPER = LightThemeColors.Light.background

@Composable
private fun SoundFile(player: LightAudioPlayer) {
    val at by player.positionMs.collectAsState()
    val of by player.durationMs.collectAsState()
    Column(Modifier.fillMaxWidth().padding(top = 1f.gridUnitsAsDp(), end = 1f.gridUnitsAsDp()), Arrangement.spacedBy(1.2f.gridUnitsAsDp())) {
        LightText(soundPlace(at, of), LightTextVariant.Copy)
        if (of > 0) LightProgressBar(LightThemeTokens.colors, at.toFloat() / of)
    }
}

@Composable
private fun soundBar(sound: FileState.Sound, viewModel: FileViewModel): List<LightBottomBarItem?> {
    val isPlaying by sound.player.isPlaying.collectAsState()
    return listOf(
        LightBarButton.LightIcon(LightIcons.SKIP_BACKWARD_FIFTEEN, { viewModel.jump(-15_000) }, "Back 15 seconds").takeIf { sound.canJump },
        LightBarButton.LightIcon(if (isPlaying) LightIcons.PAUSE else LightIcons.PLAY, viewModel::press, if (isPlaying) "Pause" else "Play"),
        LightBarButton.LightIcon(LightIcons.SKIP_FORWARD_FIFTEEN, { viewModel.jump(15_000) }, "Forward 15 seconds").takeIf { sound.canJump },
    )
}

/** One file below a message. Only one that opens here can be pressed. */
@Composable
fun FileLine(row: FileRow, onOpen: () -> Unit) {
    Column((if (row.canOpen) Modifier.lightClickable(onClick = onOpen) else Modifier).fillMaxWidth().padding(vertical = 0.5f.gridUnitsAsDp())) {
        LightText(row.name, LightTextVariant.Copy, lighten = !row.canOpen, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (row.detail.isNotEmpty()) LightText(row.detail, LightTextVariant.Detail, lighten = true)
    }
}
