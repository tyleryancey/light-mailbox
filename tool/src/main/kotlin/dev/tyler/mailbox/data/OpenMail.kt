package dev.tyler.mailbox.data

import android.util.Log
import com.thelightphone.sdk.SealedLightContext
import com.thelightphone.sdk.buildDatabase
import dev.tyler.mailbox.engine.net.Dialer
import java.io.File
import java.time.Clock
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

private val lock = Any()

@Volatile
private var opened: MailRepository? = null

/** The one repository of this process. Two would mean two connections at once. */
fun openMail(context: SealedLightContext): MailRepository = opened ?: synchronized(lock) {
    opened ?: MailRepository(
        store = RoomStore(context.buildDatabase(MailDatabase::class.java, "mail.db") { addMigrations(*MailDatabase.STEPS) }),
        secrets = SecretStore(PhoneKeys()),
        dial = Dialer()::dial,
        shelf = Shelf(File(context.filesDir, "opened")).apply { clear() },
        clock = Clock.systemUTC(),
        // One write that fails, on a full disk for instance, must not end the tool or what comes after it. Its text is
        // left out of the log, since it could name what was being stored.
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, _ -> Log.w("Mailbox", "something could not be stored") }),
        io = Dispatchers.IO,
    ).also { opened = it }
}
