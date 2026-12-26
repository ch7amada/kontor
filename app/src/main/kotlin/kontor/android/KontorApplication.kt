package kontor.android

import android.app.Application

class KontorApplication : Application() {
    val container: KontorContainer by lazy { KontorContainer(this) }
}
