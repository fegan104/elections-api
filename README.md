# Run Fair Elections with Ranked Choice Voting 🗳️

[Check it out!](https://elections.frankegan.com)

## Getting Started

Before you can run the server locally you must provide your own `firebase-service-account.json` file and 
download it to `src/main/resource/`.

Next, you can run `docker compose build` from IntelliJ's run actions menu. Be sure to have [Docker installed](https://docs.docker.com/desktop/) and running 
on your machine before building.

Congratulations, you now have a local instance of the elections-api running at [localhost:8080/api/v1/](http://localhost:8080/api/v1/). If you only need to run the server for local development of [elections-web-ui](https://github.com/fegan104/elections-web-ui/) then you are done.

For active development you can stop the `ktor-app-1` container and instead run or debug the server straight from 
IntelliJ by running `App`.

## Tests

`./gradlew test` runs the whole suite. It needs no database or Firebase credentials (the database
tests use in-memory H2), and GitHub Actions runs it on every pull request.

## Database changes

The schema lives in the `.sq` files under `src/main/sqldelight`. On startup the server runs that
schema, and every statement is `CREATE TABLE/INDEX IF NOT EXISTS`, so a deploy that adds a table
creates it automatically and leaves existing tables and data alone. Keep new statements idempotent.
A new column on an existing table goes in its `CREATE TABLE` (for new databases) and in
`ADDED_COLUMNS` in `plugins/Database.kt` as `ALTER TABLE ... ADD COLUMN IF NOT EXISTS` (for existing
ones), because SQLDelight doesn't allow `ALTER TABLE` in `.sq` files.

## Errors

A request that can't be done gets a 4xx with a JSON body like
`{"error": "already_voted", "message": "You've already voted in this election."}`. The codes are
`invalid_request`, `invalid_ballot`, `invalid_election` (400), `not_administrator` (403),
`election_not_found` (404), and `election_closed`, `already_voted` (409).

## How results are counted

Results use Scottish STV with a fixed Droop quota. The number of seats is chosen when the election
is created (`numWinners` in the create request, default 1), so it can't be changed after people see
the results. Elections created before seats were saved count as one seat. A closed election is counted once per number of
seats and the result is stored, so every viewer sees the same outcome. Ties are broken by the most
recent earlier round where the tied candidates had different votes, and if they were level at every
round, by a lot drawn from a seed that is recorded when the election closes and returned with the
results (`tieBreakSeed`), so anyone can re-run the count.

## Scheduled close job

`POST /api/v1/elections/close-due` closes every election whose end time has passed (sending the
"results are in" notifications) and counts closed elections that have no stored result yet, so
nobody waits for a count when they open the results. A Cloud Scheduler job calls it every 30
minutes. It only runs when the request carries the `X-Scheduler-Secret` header matching the
`SCHEDULER_SECRET` environment variable; without that variable the route answers 404. Elections
still close the moment anyone opens them after their end time, so a late run only delays
notifications. Each run counts at most 20 elections and starts no new count after 60 seconds.

## Technologies

This project was built and deployed using the following technologies:

- [Ktor](https://ktor.io/)
- [PostgreSQL](https://www.postgresql.org/)
- [Google Cloud Run](https://cloud.google.com/run)
- [Firebase Authentication](https://firebase.google.com/docs/auth)