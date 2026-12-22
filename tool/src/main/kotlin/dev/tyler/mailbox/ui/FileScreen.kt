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
import dev.tyler.mailbox.engine.mime.fileText
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface FileState {
    class Getting(val words: String) : FileState
    class Text(val text: MessageText) : FileState
    class Picture(val image: ImageBitmap) : FileState
    class Sound(val player: LightAudioPlayer) : FileState
    class Not(val sentence: String, val canRepeat: Boolean) : FileState
}

/**
 * As large as is of use on this screen, and upright. Null when this phone cannot read it, or when it is so large that
 * reading it could end the tool.
 */
private fun picture(stored: File): ImageBitmap? = try {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(stored)) { decoder, info, _ ->
        val (width, height) = info.size.width to info.size.height
        if (width.toLong() * height > MOST_PIXELS) throw IllegalStateException("too large")
        val longer = maxOf(width, height)
        if (longer > SHARP) decoder.setTargetSampleSize((longer + SHARP - 1) / SHARP)
    }.asImageBitmap()
} catch (e: IOException) {
    null
} catch (e: RuntimeException) {
    null
}

/** The longer side of a decoded picture: twice the screen, for looking closer. */
private const val SHARP = 2_400
private const val MOST_PIXELS = 150_000_000L

/** Fetches one file for as long as its screen is open, and deletes it afterwards. */
class FileViewModel(private val mail: MailRepository, private val id: Long, private val uidValidity: Long, private val uid: Long, private val file: Attached, private val audio: LightAudio) : LightViewModel<Unit>() {
    private val now = MutableStateFlow<FileState>(FileState.Getting(progress(0, file.bytes)))
    val state: StateFlow<FileState> = now
    private var here: File? = null
    private var player: LightAudioPlayer? = null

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

    private suspend fun open(stored: File): FileState = when (file.kind) {
        FileKind.SOUND -> FileState.Sound(play(stored))
        FileKind.PICTURE -> withContext(Dispatchers.IO) { picture(stored)?.let(FileState::Picture) ?: FileState.Not(cannotOpen(FileKind.PICTURE), canRepeat = false) }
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
    private fun play(stored: File): LightAudioPlayer = audio.newPlayer().also { made ->
        player = made
        made.setSource(stored)
        viewModelScope.launch {
            made.error.first { it != null }
            now.value = FileState.Not(cannotOpen(FileKind.SOUND), canRepeat = false)
        }
    }

    /** Leaving the tool, or a display that goes dark, looks the same from here. */
    override fun onAppPause() {
        player?.pause()
    }

    override fun onScreenHide(screen: SimpleLightScreen<Unit>) {
        player?.pause()
    }

    override fun onCleared() {
        player?.release()
        here?.delete()
    }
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
                is FileState.Sound -> soundBar(state.player, row.file.canJump)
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
private fun soundBar(player: LightAudioPlayer, canJump: Boolean): List<LightBottomBarItem?> {
    val isPlaying by player.isPlaying.collectAsState()
    fun jump(by: Long) = player.seekTo((player.positionMs.value + by).coerceIn(0, maxOf(0, player.durationMs.value)))
    val press = {
        // At its end it starts over.
        if (!isPlaying && player.playbackState.value == LightPlaybackState.Ended) player.seekTo(0)
        if (isPlaying) player.pause() else player.play()
    }
    return listOf(
        LightBarButton.LightIcon(LightIcons.SKIP_BACKWARD_FIFTEEN, { jump(-15_000) }, "Back 15 seconds").takeIf { canJump },
        LightBarButton.LightIcon(if (isPlaying) LightIcons.PAUSE else LightIcons.PLAY, press, if (isPlaying) "Pause" else "Play"),
        LightBarButton.LightIcon(LightIcons.SKIP_FORWARD_FIFTEEN, { jump(15_000) }, "Forward 15 seconds").takeIf { canJump },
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
