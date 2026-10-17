package kontor.app

import kontor.shared.CacheStore
import java.io.File

/** Offline read cache on Android: one file per entry in [dir] (the app's private files directory). */
class FileCacheStore(private val dir: File) : CacheStore {
    override fun get(key: String): String? = runCatching { file(key).takeIf { it.isFile }?.readText() }.getOrNull()

    override fun put(key: String, value: String) {
        dir.mkdirs()
        val target = file(key)
        // Write beside, then rename, so a crash never leaves a half-written entry.
        val tmp = File(dir, target.name + ".tmp")
        tmp.writeText(value)
        if (!tmp.renameTo(target)) {
            target.delete()
            tmp.renameTo(target)
        }
    }

    private fun file(key: String) = File(dir, key.map { c -> if (c.isLetterOrDigit() && c.code < 128 || c == '-') "$c" else "_" + c.code.toString(16) + "_" }.joinToString("") + ".json")
}
