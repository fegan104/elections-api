package com.frankegan.scottish_stv.domain

import com.frankegan.scottish_stv.data.AuthenticationDataSource
import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.model.*
import com.frankegan.scottish_stv.model.RoundAction.*
import com.google.firebase.auth.UidIdentifier
import com.google.firebase.auth.UserIdentifier
import java.security.SecureRandom

const val LOGGING = false

/** Largest integer a JavaScript number holds exactly, so the seed reads the same in the web UI. */
private const val MAX_SAFE_SEED = (1L shl 53) - 1

/** Draws a fresh, unpredictable tie-break seed. */
internal fun drawTieBreakSeed(): Long = SecureRandom().nextLong(MAX_SAFE_SEED + 1)

/**
 * Gets an election's results, counting a closed election the first time they're asked for.
 */
class CountVotesUseCase(
    private val electionsDataSource: ElectionsDataSource,
    private val authDataSource: AuthenticationDataSource,
    private val closeElection: CloseElection = CloseElection(electionsDataSource),
) {

    /**
     * Returns the result of a closed election for the number of seats chosen when it was created.
     *
     * A closed election is counted once per number of seats and the result is stored; every later
     * request gets the stored result, so viewers can never see different outcomes, even if the
     * counting code changes later. Ties are broken with a seed drawn once per election (normally
     * when it closes) and stored alongside, so every seat count of an election uses the same lot.
     */
    suspend operator fun invoke(electionId: ElectionId): Result<ElectionsWinnersResponse> =
        count(electionId, numWinners = null)

    /**
     * Counts for [numWinners] seats instead of the election's own. Only for tests, which count the
     * same ballots for different numbers of seats; the API always uses the election's seats.
     */
    internal suspend operator fun invoke(electionId: ElectionId, numWinners: Int): Result<ElectionsWinnersResponse> =
        count(electionId, numWinners)

    private suspend fun count(electionId: ElectionId, numWinners: Int?): Result<ElectionsWinnersResponse> = runCatching {
        require(numWinners == null || numWinners >= 1) { "numWinners must be at least 1" }
        val election = closeElection.closeIfDue(electionsDataSource.getElectionOrNotFound(electionId))
        val seats = numWinners ?: election.numWinners
        val allVoters = getVoters(electionId)
        // Results are public, so an election that hides its voters never lists them, not even to
        // its administrators (they see which invites were used on their list). Only the number is shared.
        val voters = if (election.showVoters) allVoters else emptyList()
        if (election.isOpen) {
            return@runCatching ElectionsWinnersResponse(
                election = election,
                voters = voters,
                voterCount = allVoters.size,
            )
        }

        ElectionsWinnersResponse(
            election = election,
            voters = voters,
            voterCount = allVoters.size,
            voteCountingResponse = storedOrNewCount(election, seats),
        )
    }

    /**
     * Counts a closed election and stores its result, if that hasn't happened yet, so the first
     * person to open the results doesn't wait for the count. Returns true if this call counted it.
     * Skips the voter list, which isn't stored: it's looked up when someone views the results.
     */
    suspend fun precount(electionId: ElectionId): Result<Boolean> = runCatching {
        val election = electionsDataSource.getElectionOrNotFound(electionId)
        if (election.isOpen) return@runCatching false
        if (electionsDataSource.getElectionResult(electionId, election.numWinners).getOrThrow() != null) {
            return@runCatching false
        }
        storedOrNewCount(election, election.numWinners)
        true
    }

    private suspend fun storedOrNewCount(election: Election, numWinners: Int): VoteCountingResponse {
        electionsDataSource.getElectionResult(election.id, numWinners).getOrThrow()?.let { return it }

        val seed = electionsDataSource.getOrStoreTieBreakSeed(election.id, ::drawTieBreakSeed).getOrThrow()
        val candidates = electionsDataSource.getElectionCandidates(election.id).getOrElse { emptyList() }
        val ballots = electionsDataSource.getElectionBallots(election.id).getOrElse { emptyList() }
        val result = countVotes(election.id, candidates, ballots, numWinners, seed)

        // Tests can count for any number of seats, so only store counts for numbers that make sense;
        // larger ones are still repeatable because they reuse the stored seed. The election's own
        // number is always stored, or the scheduled job would count it again on every run.
        if (numWinners > candidates.size && numWinners != election.numWinners) return result
        return electionsDataSource.saveElectionResult(election.id, numWinners, result).getOrThrow()
    }

    private suspend fun getVoters(electionId: ElectionId): List<User> {
        //FirebaseIds and their associated User in our elections database this is a 1:1 relation
        val firebaseIdsToUserIds: Map<FirebaseUserId, UserId> = electionsDataSource.getVoters(electionId).getOrElse {
            emptyMap()
        }
        //Use firebase admin sdk to query firebase UserRecords for their display names
        val firebaseIdsToDisplayName: Map<FirebaseUserId, String> = firebaseIdsToUserIds.keys
            .fold<FirebaseUserId, List<UserIdentifier>>(emptyList()) { acc, firebaseId ->
                acc + UidIdentifier(firebaseId.id)
            }.let { identifiers ->
                authDataSource.getUsers(identifiers).associate { firebaseUser ->
                    FirebaseUserId(firebaseUser.uid) to firebaseUser.displayName.orEmpty()
                }
            }

        val accounts = firebaseIdsToUserIds.map { (firebaseId, userId) ->
            User(
                id = userId,
                name = firebaseIdsToDisplayName[firebaseId].orEmpty(),
            )
        }
        val guests = electionsDataSource.getGuestVoters(electionId).getOrElse { emptyList() }
            .filter { it.hasVoted }
            .map { guest -> User(id = guest.id, name = guest.label, isGuest = true) }
        return accounts + guests
    }
}

/**
 * Counts an election. The result depends only on the arguments: the same candidates, ballots, seats
 * and [tieBreakSeed] always give the same result, whatever order the candidates and ballots arrive in.
 */
internal fun countVotes(
    electionId: ElectionId,
    candidates: List<ElectionCandidate>,
    ballots: List<Ballot>,
    numWinners: Int,
    tieBreakSeed: Long,
): VoteCountingResponse {
    val exhausted = Candidate(
        ElectionCandidate(CandidateId(), electionId, "Exhausted"),
        emptyList()
    )
    val (candidateNames, voteData) = parseVoteData(candidates.sortedBy { it.id.id }, ballots)
    val tieBreaker = TieBreaker(candidateNames, tieBreakSeed)
    var candidatesToVotes = awardFirstPref(candidateNames, voteData).toMutableList()
    val winners = mutableSetOf<Candidate>()
    var roundNum = 1
    val roundData = mutableListOf<VoteCountingRound>()
    // Droop quota, fixed for the whole count from the total valid first-round votes.
    val quota = calculateQuota(numWinners, candidatesToVotes.sumOf { it.votes })

    while (true) {
        val numVotes = candidatesToVotes.sumOf { it.votes }
        candidatesToVotes = tieBreaker.sortByVotesDescending(candidatesToVotes).toMutableList()
        tieBreaker.recordStage(candidatesToVotes)
        val tieBreaks = mutableListOf<TieBreak>()

        if (LOGGING) {
            println("Round $roundNum:")
            for (w in winners) {
                println("🏆: $w")
            }
            println("Votes: ${numVotes + exhausted.votes + winners.sumOf { it.votes }}")
            println("Quota to win: $quota")
            for (candidate in candidatesToVotes) {
                println("  $candidate")
            }
            println("  Exhausted: ${exhausted.votes}")
        }

        // Update winners
        val roundWinners = findWinners(candidatesToVotes, quota)
        for (w in roundWinners) {
            winners += w
        }

        // Once only as many candidates remain as there are seats left, they are all elected,
        // even below quota (exhausted ballots can keep the last seats from reaching it).
        val continuing = candidatesToVotes.filter { it !in winners }
        if (winners.size < numWinners && continuing.size <= numWinners - winners.size) {
            winners += continuing
        }

        candidatesToVotes = if (
            // Stop once every seat is filled, or when every remaining candidate has been elected
            // (more seats than candidates).
            winners.size >= numWinners || candidatesToVotes.all { it in winners }
        ) {
            roundData += voteCountingRound(
                roundNum = roundNum,
                numWinners = numWinners,
                quota = quota,
                winners = winners,
                candidatesToVotes = candidatesToVotes,
                exhausted = exhausted,
                action = FinishCounting,
                tieBreaks = tieBreaks,
            )

            return VoteCountingResponse(
                winners = winners.take(numWinners).map { winner ->
                    CandidateResult(
                        candidate = winner.name,
                        votes = winner.votes,
                    )
                },
                exhausted = exhausted.votes,
                rounds = roundData,
                tieBreakSeed = tieBreakSeed,
            )
        } else if (roundWinners.sumOf { it.surplus(quota) } > 0.0) {
            // The largest surplus transfers first; equal surpluses go by the tie-break rule.
            val largestSurplus = candidatesToVotes.maxOf { it.surplus(quota) }
            val transferring = tieBreaker.strongest(
                candidatesToVotes.filter { it.surplus(quota) == largestSurplus },
                onTieBroken = { tieBreaks += it },
            )
            roundData += voteCountingRound(
                roundNum = roundNum,
                numWinners = numWinners,
                quota = quota,
                winners = winners,
                candidatesToVotes = candidatesToVotes,
                exhausted = exhausted,
                action = DistributeSurplus,
                tieBreaks = tieBreaks,
            )
            distributeSurplus(
                transferring,
                candidatesToVotes,
                exhausted,
                quota,
            )
        } else {
            val fewestVotes = candidatesToVotes.minOf { it.votes }
            val eliminated = tieBreaker.weakest(
                candidatesToVotes.filter { it.votes == fewestVotes },
                onTieBroken = { tieBreaks += it },
            )
            roundData += voteCountingRound(
                roundNum = roundNum,
                numWinners = numWinners,
                quota = quota,
                winners = winners,
                candidatesToVotes = candidatesToVotes,
                exhausted = exhausted,
                action = RedistributeLoser,
                tieBreaks = tieBreaks,
            )
            redistributeLoser(
                eliminated,
                candidatesToVotes,
                exhausted,
            )
        }

        roundNum += 1
    }
}

private fun voteCountingRound(
    roundNum: Int,
    numWinners: Int,
    quota: Long,
    winners: Set<Candidate>,
    candidatesToVotes: List<Candidate>,
    exhausted: Candidate,
    action: RoundAction,
    tieBreaks: List<TieBreak>,
) = VoteCountingRound(
    roundNumber = roundNum,
    quota = quota,
    winners = winners.take(numWinners).map { winner ->
        CandidateResult(
            candidate = winner.name,
            votes = winner.votes,
        )
    },
    candidates = candidatesToVotes.filter { it !in winners }.map { CandidateResult(it.name, it.votes) },
    exhausted = exhausted.votes,
    action = action,
    tieBreaks = tieBreaks.toList(),
)

/**
 * Generates a list of candidates with their appropriate 1st round votes.
 */
private fun awardFirstPref(
    candidateNames: List<ElectionCandidate>,
    ballotData: List<CandidateRankings>
): List<Candidate> {
    val choices = (2..candidateNames.size)
    val ballots = candidateNames
        .associateWith { listOf<CandidateRankings>() }
        .toMutableMap()
    for (row in ballotData.map { candidateRankings -> candidateRankings.map { it.id } }) {
        val key = candidateNames.first { it.id == row.first() }
        val value: List<CandidateRankings> = ballots[key] ?: continue
        val newBallots = choices
            .filter { choice -> (choice - 1) < row.size }
            .map { choice -> candidateNames.first { it.id == row[choice - 1] } }
        ballots[key] = value + listOf(newBallots)
    }
    val candidates = ballots.entries.map { (k, v) ->
        Candidate(name = k, _ballots = v)
    }
    return candidates
}

/**
 * The Droop quota: the smallest number of votes that only [numWinners] candidates can reach.
 */
internal fun calculateQuota(numWinners: Int, numVotes: Long): Long {
    return numVotes / (numWinners + 1) + 1
}

/**
 * Returns candidates that have met the quota.
 */
private fun findWinners(candidates: List<Candidate>, quota: Long): List<Candidate> {
    return candidates.filter { it.votes >= quota }
}

/**
 * Transfers [winner]'s surplus votes to their next preferences, removing [winner] from [candidates].
 */
private fun distributeSurplus(
    winner: Candidate,
    candidates: MutableList<Candidate>,
    exhausted: Candidate,
    quota: Long,
): MutableList<Candidate> {
    candidates.remove(winner)
    val surplus = winner.surplus(quota)
    for (c in candidates) {
        c.dropCandidate(winner)
        //The total surplus owed to this candidate
        val surplusForCandidate = winner.surplusForCandidate(surplus, c.name.id).toDouble()
        val ballotsForCandidate = winner.ballots.filter { it.firstOrNull() == c.name }

        for (b in ballotsForCandidate) {
            // The surplus owed to this candidate is spread over the ballots that transfer to them.
            c.addBallot(b.drop(1).toMutableList(), votesPerBallot = surplusForCandidate / ballotsForCandidate.size)
        }
    }
    exhausted.addSurplus(winner.exhaustedBallots(surplus).toDouble())
    return candidates
}

/**
 * Excludes [eliminated], transferring their ballots to the next preferences.
 */
private fun redistributeLoser(
    eliminated: Candidate,
    candidates: MutableList<Candidate>,
    exhausted: Candidate,
): MutableList<Candidate> {
    candidates.remove(eliminated)

    val startingVotes = eliminated.votes
    for (b in eliminated.ballots) {
        val nextChoice = b.firstOrNull()
        if (nextChoice == null) {
            // Each ballot carries its share of the eliminated candidate's votes, not all of them.
            exhausted.addBallot(b, startingVotes.toDouble() / eliminated.ballots.size)
        }
        for (c in candidates) {
            c.dropCandidate(eliminated)
            if (c.name == nextChoice) {
                c.addBallot(b.drop(1).toMutableList(), startingVotes.toDouble() / eliminated.ballots.size)
            }
        }
    }
    return candidates
}

/**
 * Retrieves candidate names from the input file, cleans ballots rows
 * such that contain only the numeric ranked preference number. This
 * function also discards invalid ballots.
 *
 * @return A String[] of names, and a String[][] where each row is a String[]
 * representing a ballot. Each row item is a stringified integer
 * representing the index of the corresponding candidate in the candidates
 * array, or an empty string if the ballot does not rank all candidates.
 */
private fun parseVoteData(
    candidateNames: List<ElectionCandidate>,
    ballots: List<Ballot>,
): Pair<List<ElectionCandidate>, List<CandidateRankings>> {
    fun valid(ballot: List<BallotRanking>, numCandidates: Int): Boolean {
        if (ballot.isEmpty() || ballot.size > numCandidates) {
            return false
        }

        return ballot.map { it.rank }.sorted() == (1..ballot.size).toList()
    }

    val parsedVoteData = buildList {
        for (row in ballots) {
            val ballot = row.rankings
            if (valid(ballot, candidateNames.size)) {
                add(
                    ballot.map { ballotRanking ->
                        candidateNames.first { it.id == ballotRanking.candidateId }
                    }
                )
            } else if (LOGGING) {
                println("❌ $ballot")
            }
        }
    }

    return candidateNames to parsedVoteData
}