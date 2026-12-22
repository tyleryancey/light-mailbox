package dev.tyler.mailbox.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.dp
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightBottomBarItem
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarButton
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.transformLatest

/** Every screen: a bar above, a bar below, and one thing between them. The lower bar keeps its place when it is empty. */
@Composable
fun Frame(
    center: LightTopBarCenter,
    onBack: (() -> Unit)?,
    right: LightTopBarButton? = null,
    bar: List<LightBottomBarItem?>? = emptyList(),
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors by LightThemeController.colors.collectAsState()
    LightTheme(colors = colors) {
        Column(Modifier.fillMaxSize().background(LightThemeTokens.colors.background)) {
            LightTopBar(
                leftButton = onBack?.let { LightBarButton.LightIcon(LightIcons.BACK, onClick = it, contentDescription = "Back") },
                center = center,
                rightButton = right,
            )
            Column(Modifier.weight(1f).fillMaxWidth().padding(start = 1f.gridUnitsAsDp()), content = content)
            if (bar != null) LightBottomBar(bar)
        }
    }
}

/** A line to press, as large as the SDK's own lists set them. */
@Composable
fun Choice(text: String, onClick: () -> Unit) {
    LightText(
        text, LightTextVariant.Subtitle,
        modifier = Modifier.fillMaxWidth().lightClickable(onClick = onClick).padding(vertical = 0.8f.gridUnitsAsDp()),
    )
}

/** The unread mark. The SDK's CIRCLE is a ring, so the dot is drawn here. */
@Composable
fun Dot(modifier: Modifier = Modifier) {
    Box(modifier.size(0.5f.gridUnitsAsDp()).clip(CircleShape).background(LightThemeTokens.colors.content))
}

/** The dot of the list, for the bar: full while unread, a ring of the same size once read. */
@Composable
fun readStatePainter(seen: Boolean): Painter = drawn(filled = !seen) {
    moveTo(7f, 12f)
    arcToRelative(5f, 5f, 0f, isMoreThanHalf = true, isPositiveArc = true, dx1 = 10f, dy1 = 0f)
    arcToRelative(5f, 5f, 0f, isMoreThanHalf = true, isPositiveArc = true, dx1 = -10f, dy1 = 0f)
    close()
}

/** A box with a lid, in the weight of the SDK's own icons, which have none for this. */
@Composable
fun archivePainter(): Painter = drawn(filled = false) {
    moveTo(3.5f, 5f); horizontalLineToRelative(17f); verticalLineToRelative(3.5f); horizontalLineToRelative(-17f); close()
    moveTo(5f, 8.5f); verticalLineTo(19.5f); horizontalLineToRelative(14f); verticalLineTo(8.5f)
    moveTo(10f, 12.5f); horizontalLineToRelative(4f)
}

@Composable
private fun drawn(filled: Boolean, shape: PathBuilder.() -> Unit): Painter {
    val ink = SolidColor(LightThemeTokens.colors.content)
    return rememberVectorPainter(
        ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .path(fill = ink.takeIf { filled }, stroke = ink, strokeLineWidth = 1.2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round, pathBuilder = shape)
            .build(),
    )
}

/** What a screen shows for the latest input, worked out again at the moment when time alone changes it. */
@OptIn(ExperimentalCoroutinesApi::class)
fun <T, S> Flow<T>.shownAs(changesAt: (S) -> Instant?, state: (T, Instant) -> S): Flow<S> = transformLatest { input ->
    while (true) {
        val now = Instant.now()
        val shown = state(input, now)
        emit(shown)
        val next = changesAt(shown) ?: return@transformLatest
        delay(Duration.between(now, next).toMillis().coerceAtLeast(0) + 50)
    }
}
