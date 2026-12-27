package kontor.android

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class KontorApplication : Application() {
    private val lazyContainer = lazy { KontorContainer(this) }

    /** Opens the database on first access, so only touch it off the main thread; see [containerIfReady]. */
    val container: KontorContainer by lazyContainer

    /** The [container] if it is already open, without blocking. */
    val containerIfReady: KontorContainer? get() = if (lazyContainer.isInitialized()) lazyContainer.value else null

    override fun onCreate() {
        super.onCreate()
        // Opening the database, checking its schema and decrypting the Mailbox password would block the first frame.
        CoroutineScope(Dispatchers.IO).launch { container }
    }
}
