package com.frankegan.scottish_stv.domain

/**
 * Failures a client can do something about. Each one has a stable [code] that the API returns in
 * its error body, and the StatusPages plugin maps each type to an HTTP status.
 */
sealed class ElectionError(val code: String, message: String) : Exception(message)

class InvalidRequest(message: String) : ElectionError("invalid_request", message)

class ElectionNotFound : ElectionError("election_not_found", "We can't find that election.")

class NotAdministrator : ElectionError("not_administrator", "Only the election's administrators can do that.")

class ElectionClosed(
    message: String = "This election is closed, so it no longer takes ballots.",
) : ElectionError("election_closed", message)

class AlreadyVoted : ElectionError("already_voted", "You've already voted in this election.")

class InvalidBallot(message: String) : ElectionError("invalid_ballot", message)

class InvalidElection(message: String) : ElectionError("invalid_election", message)

class GuestVoterNotFound : ElectionError("guest_voter_not_found", "This voting link isn't valid for this election.")

class GuestVoterUsed : ElectionError("guest_voter_used", "This link has already been used to vote, so it can't be removed.")

class NotSignedIn : ElectionError("not_signed_in", "Sign in to do that.")

class EmailNotConfigured : ElectionError("email_not_configured", "Sending email isn't set up on this server yet.")

class GuestHasNoEmail : ElectionError("guest_has_no_email", "This guest link has no email address to send it to.")
class ElectionHasVotes : ElectionError(
    "election_has_votes",
    "People have already voted, so the name, candidates, seats and who can vote can't change. You can still change when it closes.",
)
class InvalidPushSubscription(message: String) : ElectionError("invalid_push_subscription", message)

class InvalidPhoto(message: String) : ElectionError("invalid_photo", message)

class PhotoLimitReached(message: String) : ElectionError("photo_limit_reached", message)

class PhotosNotConfigured : ElectionError("photos_not_configured", "Uploading photos isn't set up on this server yet.")

class SignInRequired : ElectionError("sign_in_required", "Sign in to vote in this election.")

class InviteOnly : ElectionError(
    "invite_only",
    "This election is invite-only. Vote with the link from your invite.",
)
