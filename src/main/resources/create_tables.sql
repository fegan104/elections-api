CREATE TABLE Elections (
  id uuid PRIMARY KEY NOT NULL,
  name varchar NOT NULL
);

CREATE TABLE Users (
  id uuid NOT NULL PRIMARY KEY,
  name varchar NOT NULL
);

CREATE TABLE FirebaseUsers (
  firebaseId varchar NOT NULL PRIMARY KEY,
  userId uuid NOT NULL REFERENCES Users (id) ON DELETE CASCADE
);

CREATE TABLE Administrators (
  id uuid NOT NULL PRIMARY KEY,
  userId uuid NOT NULL REFERENCES Users (id) ON DELETE CASCADE,
  electionId uuid NOT NULL REFERENCES Elections (id) ON DELETE CASCADE
);

CREATE TABLE Voters (
  id uuid NOT NULL PRIMARY KEY,
  userId uuid NOT NULL REFERENCES Users (id) ON DELETE CASCADE,
  electionId uuid NOT NULL REFERENCES Elections (id) ON DELETE CASCADE
);

CREATE TABLE Candidates (
  id uuid NOT NULL PRIMARY KEY,
  name varchar NOT NULL,
  electionId uuid NOT NULL REFERENCES Elections (id) ON DELETE CASCADE
);

CREATE TABLE ResultReceipts (
  id uuid NOT NULL PRIMARY KEY,
  timestamp TIMESTAMP,
  electionId uuid NOT NULL REFERENCES Elections (id) ON DELETE CASCADE
);

CREATE TABLE Ballots (
  id uuid NOT NULL PRIMARY KEY,
  electionId uuid NOT NULL REFERENCES Elections (id) ON DELETE CASCADE,
  resultReceiptId uuid REFERENCES ResultReceipts (id) ON DELETE CASCADE
);

CREATE TABLE BallotRankings (
  id uuid NOT NULL PRIMARY KEY,
  ballotId uuid NOT NULL REFERENCES Ballots (id) ON DELETE CASCADE,
  candidateId uuid NOT NULL REFERENCES Candidates (id) ON DELETE CASCADE,
  ranking integer NOT NULL
);
