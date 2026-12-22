package dev.tyler.mailbox.ui

import com.thelightphone.sdk.EntryPoint
import com.thelightphone.sdk.LightEntryPoint
import com.thelightphone.sdk.shared.LightServerData
import kotlinx.coroutines.flow.StateFlow

/** Nothing is set up at launch and nothing arrives by itself: mail is fetched when CHECK is pressed. */
@EntryPoint
object ToolEntryPoint : LightEntryPoint {
    override suspend fun onToolCreate(serverData: StateFlow<LightServerData?>) = Unit
    override suspend fun onPushNotification(data: ByteArray) = Unit
}
