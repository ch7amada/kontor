package kontor.server

import kontor.shared.MailboxStatusDto
import kontor.shared.PullResultDto
import io.ktor.server.application.Application
import org.jetbrains.exposed.v1.jdbc.Database
import kotlin.time.Clock

class PullService(private val db: Database, private val mailbox: Mailbox, private val clock: Clock) {
    suspend fun pull(): PullResultDto = PullResultDto()
    fun status(): MailboxStatusDto = MailboxStatusDto(configured = true)
    fun startSchedule(app: Application, schedule: PullSchedule) {}
}
