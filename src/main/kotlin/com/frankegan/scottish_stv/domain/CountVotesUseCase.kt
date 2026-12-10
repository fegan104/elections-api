package com.frankegan.scottish_stv.domain

import com.frankegan.scottish_stv.data.AuthenticationDataSource
import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.model.*
import com.frankegan.scottish_stv.model.RoundAction.*
import com.google.firebase.auth.UidIdentifier
import com.google.firebase.auth.UserIdentifier

const val LOGGING = false

/**
 * Returns a [Pair] containing a list of the winning candidates, and an
 * additional [Candidate] that represents any exhausted votes.
 */
class CountVotesUseCase(
    private val electionsDataSource: ElectionsDataSource,
    private val authDataSource: AuthenticationDataSource,
) {

    suspend operator fun invoke(
        electionId: ElectionId,
        numWinners: Int,
    ): Result<ElectionsWinnersResponse> = runCatching {
        val election = electionsDataSource.getElectionById(electionId).getOrThrow()
        val voters = getVoters(electionId)
        if (election.isOpen) {
            return@runCatching ElectionsWinnersResponse(
                election = election,
                voters = voters,
            )
        }

        val candidates = electionsDataSource.getElectionCandidates(electionId).getOrElse { emptyList() }
        val ballots = electionsDataSource.getElectionBallots(electionId).getOrElse { emptyList() }
        val voteCountingResponse = countVotes(electionId, candidates, ballots, numWinners)

        ElectionsWinnersResponse(
            election = election,
            voters = voters,
            voteCountingResponse = voteCountingResponse,
        )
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

        return firebaseIdsToUserIds.map { (firebaseId, userId) ->
            User(
                id = userId,
                name = firebaseIdsToDisplayName[firebaseId].orEmpty(),
            )
        }
    }
}

private fun countVotes(
    electionId: ElectionId,
    candidates: List<ElectionCandidate>,
    ballots: List<Ballot>,
    numWinners: Int,
): VoteCountingResponse {
    val exhausted = Candidate(
        ElectionCandidate(CandidateId(), electionId, "Exhausted"),
        emptyList()
    )
    val (candidateNames, voteData) = parseVoteData(candidates, ballots)
    var candidatesToVotes = awardFirstPref(candidateNames, voteData).toMutableList()
    val winners = mutableSetOf<Candidate>()
    var roundNum = 1
    val roundData = mutableListOf<VoteCountingRound>()
    // Droop quota, fixed for the whole count from the total valid first-round votes.
    val quota = calculateQuota(numWinners, candidatesToVotes.sumOf { it.votes })

    while (true) {
        val numVotes = candidatesToVotes.sumOf { it.votes }
        candidatesToVotes = candidatesToVotes.sortedDescending().toMutableList()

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
            )
        } else if (roundWinners.sumOf { it.surplus(quota) } > 0.0) {
            roundData += voteCountingRound(
                roundNum = roundNum,
                numWinners = numWinners,
                quota = quota,
                winners = winners,
                candidatesToVotes = candidatesToVotes,
                exhausted = exhausted,
                action = DistributeSurplus,
            )
            distributeSurplus(
                candidatesToVotes,
                exhausted,
                quota,
            )
        } else {
            roundData += voteCountingRound(
                roundNum = roundNum,
                numWinners = numWinners,
                quota = quota,
                winners = winners,
                candidatesToVotes = candidatesToVotes,
                exhausted = exhausted,
                action = RedistributeLoser,
            )
            redistributeLoser(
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
    }.shuffled()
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
 * Returns the given list of Candidates with the surplus votes from the
 * [Candidate] with the most surplus votes transferred to their next
 * preference.
 */
private fun distributeSurplus(
    candidates: MutableList<Candidate>,
    exhausted: Candidate,
    quota: Long,
): MutableList<Candidate> {
    val winner = candidates.maxByOrNull { it.surplus(quota) } ?: return mutableListOf()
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
 * Returns: A list of [Candidate]s with the lowest vote
 * getting [Candidate] removed.
 */
private fun redistributeLoser(candidates: MutableList<Candidate>, exhausted: Candidate): MutableList<Candidate> {
    val fewestVotes = candidates.minOf { it.votes }
    val eliminated = candidates.findLast { it.votes == fewestVotes } ?: return mutableListOf()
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