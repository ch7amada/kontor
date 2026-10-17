package kontor.app

import kontor.shared.CacheStore
import kotlinx.browser.localStorage

/** Offline read cache on the web: `localStorage` of the app's origin. Failures (quota, blocked storage) are the caller's to ignore. */
class LocalStorageCacheStore : CacheStore {
    override fun get(key: String): String? = localStorage.getItem(key)

    override fun put(key: String, value: String) = localStorage.setItem(key, value)
}
