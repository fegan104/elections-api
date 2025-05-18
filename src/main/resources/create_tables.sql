CREATE TABLE IF NOT EXISTS Elections (
  id uuid PRIMARY KEY NOT NULL,
  name varchar NOT NULL,
  isOpen boolean NOT NULL
);

CREATE TABLE IF NOT EXISTS Users (
  id uuid NOT NULL PRIMARY KEY,
  name varchar NOT NULL
);

CREATE TABLE IF NOT EXISTS FirebaseUsers (
  firebaseId varchar NOT NULL PRIMARY KEY,
  userId uuid NOT NULL REFERENCES Users (id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_firebase_users_userId ON FirebaseUsers(userId);

CREATE TABLE IF NOT EXISTS Administrators (
  id uuid NOT NULL PRIMARY KEY,
  userId uuid NOT NULL REFERENCES Users (id) ON DELETE CASCADE,
  electionId uuid NOT NULL REFERENCES Elections (id) ON DELETE CASCADE,
  UNIQUE (userId, electionId)
);

CREATE INDEX IF NOT EXISTS idx_administrators_userId ON Administrators(userId);

CREATE INDEX IF NOT EXISTS idx_administrators_electionId ON Administrators(electionId);

CREATE TABLE IF NOT EXISTS Voters (
  id uuid NOT NULL PRIMARY KEY,
  userId uuid NOT NULL REFERENCES Users (id) ON DELETE CASCADE,
  electionId uuid NOT NULL REFERENCES Elections (id) ON DELETE CASCADE,
  UNIQUE (userId, electionId)
);

CREATE INDEX IF NOT EXISTS idx_voters_userId ON Voters(userId);

CREATE INDEX IF NOT EXISTS idx_voters_electionId ON Voters(electionId);

CREATE TABLE IF NOT EXISTS Candidates (
  id uuid NOT NULL PRIMARY KEY,
  name varchar NOT NULL,
  electionId uuid NOT NULL REFERENCES Elections (id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_candidates_electionId ON Candidates(electionId);

CREATE TABLE IF NOT EXISTS Ballots (
  id uuid NOT NULL PRIMARY KEY,
  electionId uuid NOT NULL REFERENCES Elections (id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS BallotRankings (
  id uuid NOT NULL PRIMARY KEY,
  ballotId uuid NOT NULL REFERENCES Ballots (id) ON DELETE CASCADE,
  candidateId uuid NOT NULL REFERENCES Candidates (id) ON DELETE CASCADE,
  ranking integer NOT NULL,
  UNIQUE (ballotId, ranking)
);

CREATE INDEX IF NOT EXISTS idx_ballot_rankings_ballotId ON BallotRankings(ballotId);

CREATE INDEX IF NOT EXISTS idx_ballot_rankings_candidateId ON BallotRankings(candidateId);