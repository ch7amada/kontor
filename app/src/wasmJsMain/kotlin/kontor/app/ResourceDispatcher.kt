package kontor.app

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

internal actual val resourceDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate
