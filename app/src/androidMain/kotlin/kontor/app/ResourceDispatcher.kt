package kontor.app

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

// Keep synchronous cache access serialized when several resources refresh together.
internal actual val resourceDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)
