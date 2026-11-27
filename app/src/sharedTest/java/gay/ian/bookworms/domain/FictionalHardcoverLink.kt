package gay.ian.bookworms.domain

import kotlinx.coroutines.awaitCancellation

/** A fictional device-link service that never approves its code, so the sign-in card stays on it. */
object FictionalHardcoverLink : HardcoverLinkGateway {
    override suspend fun requestCode() = LinkCode("fictional-device-code", "BOOK-WORM", 5)
    override suspend fun poll(deviceCode: String): LinkPoll = awaitCancellation()
}
