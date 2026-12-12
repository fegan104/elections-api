package com.frankegan.scottish_stv.domain

/**
 * Failures a client can do something about. Each one has a stable [code] that the API returns in
 * its error body, and the StatusPages plugin maps each type to an HTTP status.
 */
sealed class ElectionError(val code: String, message: String) : Exception(message)

class InvalidRequest(message: String) : ElectionError("invalid_request", message)

class ElectionNotFound : ElectionError("election_not_found", "We can't find that election.")

class NotAdministrator : ElectionError("not_administrator", "Only the election's administrators can do that.")

class ElectionClosed : ElectionError("election_closed", "This election is closed, so it no longer takes ballots.")

class AlreadyVoted : ElectionError("already_voted", "You've already voted in this election.")

class InvalidBallot(message: String) : ElectionError("invalid_ballot", message)

class InvalidElection(message: String) : ElectionError("invalid_election", message)

class ElectionHasVotes : ElectionError(
    "election_has_votes",
    "People have already voted, so the name, candidates and seats can't change. You can still change when it closes.",
)
