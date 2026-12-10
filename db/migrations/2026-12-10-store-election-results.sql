-- Run once against the production Postgres database BEFORE deploying the API build that
-- stores election results. It only adds two new tables, so it is safe to run while the
-- current API is serving traffic, and safe to re-run.
--
-- Keep in sync with src/main/sqldelight/com/frankegan/scottish_stv/ElectionResults.sq.
--
-- Rollback (loses stored results and seeds; the old API never reads these tables):
--   DROP TABLE ElectionResults; DROP TABLE ElectionTieBreakSeeds;

BEGIN;

CREATE TABLE IF NOT EXISTS ElectionTieBreakSeeds (
  electionId uuid PRIMARY KEY NOT NULL REFERENCES Elections (id) ON DELETE CASCADE,
  seed bigint NOT NULL,
  drawnAt TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS ElectionResults (
  electionId uuid NOT NULL REFERENCES Elections (id) ON DELETE CASCADE,
  numWinners integer NOT NULL,
  result text NOT NULL,
  countedAt TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (electionId, numWinners)
);

COMMIT;
