CREATE TABLE Elections (
  id uuid PRIMARY KEY NOT NULL,
  name varchar NOT NULL,
  isOpen boolean NOT NULL
);

CREATE TABLE Users (
  id uuid NOT NULL PRIMARY KEY,
  name varchar NOT NULL
);

CREATE TABLE FirebaseUsers (
  firebaseId varchar NOT NULL PRIMARY KEY,
  userId uuid NOT NULL REFERENCES Users (id) ON DELETE CASCADE
);

CREATE INDEX idx_firebase_users_userId ON FirebaseUsers(userId);

CREATE TABLE Administrators (
  id uuid NOT NULL PRIMARY KEY,
  userId uuid NOT NULL REFERENCES Users (id) ON DELETE CASCADE,
  electionId uuid NOT NULL REFERENCES Elections (id) ON DELETE CASCADE,
  UNIQUE (userId, electionId)
);

CREATE INDEX idx_administrators_userId ON Administrators(userId);

CREATE INDEX idx_administrators_electionId ON Administrators(electionId);

CREATE TABLE Voters (
  id uuid NOT NULL PRIMARY KEY,
  userId uuid NOT NULL REFERENCES Users (id) ON DELETE CASCADE,
  electionId uuid NOT NULL REFERENCES Elections (id) ON DELETE CASCADE,
  UNIQUE (userId, electionId)
);

CREATE INDEX idx_voters_userId ON Voters(userId);

CREATE INDEX idx_voters_electionId ON Voters(electionId);

CREATE TABLE Candidates (
  id uuid NOT NULL PRIMARY KEY,
  name varchar NOT NULL,
  electionId uuid NOT NULL REFERENCES Elections (id) ON DELETE CASCADE
);

CREATE INDEX idx_candidates_electionId ON Candidates(electionId);

CREATE TABLE Ballots (
  id uuid NOT NULL PRIMARY KEY,
  electionId uuid NOT NULL REFERENCES Elections (id) ON DELETE CASCADE
);

CREATE TABLE BallotRankings (
  id uuid NOT NULL PRIMARY KEY,
  ballotId uuid NOT NULL REFERENCES Ballots (id) ON DELETE CASCADE,
  candidateId uuid NOT NULL REFERENCES Candidates (id) ON DELETE CASCADE,
  ranking integer NOT NULL,
  UNIQUE (ballotId, ranking)
);

CREATE INDEX idx_ballot_rankings_ballotId ON BallotRankings(ballotId);

CREATE INDEX idx_ballot_rankings_candidateId ON BallotRankings(candidateId);

CREATE TYPE vote_count_action AS ENUM (
    'DistributeSurplus',
    'RedistributeLoser',
    'FinishCounting'
);

CREATE TABLE VoteCountingRounds (
    id SERIAL PRIMARY KEY,
    electionId uuid NOT NULL REFERENCES Elections (id) ON DELETE CASCADE,
    roundNumber INTEGER NOT NULL,
    quota INTEGER NOT NULL,
    action vote_count_action NOT NULL,
    exhaustedVotes INTEGER NOT NULL DEFAULT 0,
    UNIQUE (electionId, roundNumber)
);

CREATE INDEX idx_vote_counting_rounds_election_id ON voteCountingRounds(electionId);

CREATE TABLE CandidateResults (
    electionId uuid NOT NULL REFERENCES Elections (id),
    roundNumber INTEGER NOT NULL,
    candidateId uuid NOT NULL REFERENCES Candidates (id) ON DELETE CASCADE,
    votes INTEGER NOT NULL,
    isWinner BOOLEAN NOT NULL DEFAULT FALSE,
    PRIMARY KEY (electionId, roundNumber, candidateId)
);

