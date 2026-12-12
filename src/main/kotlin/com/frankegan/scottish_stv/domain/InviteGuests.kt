package com.frankegan.scottish_stv.domain

import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.data.EmailSender
import com.frankegan.scottish_stv.data.OutgoingEmail
import com.frankegan.scottish_stv.model.Election
import com.frankegan.scottish_stv.model.GuestVoter

/**
 * Emails guests their voting links and records which ones were sent.
 *
 * @param webUrl The web app's address, e.g. `https://elections.frankegan.com`, that links point to.
 */
class EmailGuestLinks(
    private val electionsDataSource: ElectionsDataSource,
    private val emailSender: EmailSender?,
    private val webUrl: String,
) {
    val isConfigured: Boolean get() = emailSender != null

    /** Emails each guest with an address their link, and returns the guests with [GuestVoter.emailed] updated. */
    suspend operator fun invoke(election: Election, guests: List<GuestVoter>): List<GuestVoter> {
        val sender = emailSender ?: throw EmailNotConfigured()
        val toEmail = guests.filter { it.email != null && !it.hasVoted }
        if (toEmail.isEmpty()) return guests
        val results = sender.send(toEmail.map { invitation(election, it) })
        val sentIds = toEmail.zip(results).filter { (_, sent) -> sent }.map { (guest, _) -> guest.id }.toSet()
        for (id in sentIds) electionsDataSource.markGuestEmailed(id).getOrThrow()
        return guests.map { if (it.id in sentIds) it.copy(emailed = true) else it }
    }

    internal fun invitation(election: Election, guest: GuestVoter): OutgoingEmail {
        val link = guestVotingLink(webUrl, guest)
        val name = election.name
        return OutgoingEmail(
            to = guest.email!!,
            subject = "You're invited to vote: $name",
            text = """
                |Hi ${guest.label},
                |
                |You're invited to vote in "$name". Rank the candidates in order of preference:
                |
                |$link
                |
                |This link is just for you and can be used once. You don't need an account.
            """.trimMargin(),
            html = """
                |<p>Hi ${guest.label.escapeHtml()},</p>
                |<p>You're invited to vote in <strong>${name.escapeHtml()}</strong>. Rank the candidates in order of preference.</p>
                |<p><a href="${link.escapeHtml()}" style="display:inline-block;padding:10px 24px;border-radius:20px;background:#3755c3;color:#ffffff;text-decoration:none;font-weight:500">Vote now</a></p>
                |<p style="color:#5f6368;font-size:13px">This link is just for you and can be used once. You don't need an account.<br>${link.escapeHtml()}</p>
            """.trimMargin(),
        )
    }
}

/** The voting link for one guest. */
internal fun guestVotingLink(webUrl: String, guest: GuestVoter) =
    "${webUrl.trimEnd('/')}/vote?electionId=${guest.electionId.id}&code=${guest.code}"

private fun String.escapeHtml() = this
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")
    .replace("\"", "&quot;")
    .replace("'", "&#39;")
