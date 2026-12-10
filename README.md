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
A new column on an existing table needs its own `ALTER TABLE ... ADD COLUMN IF NOT EXISTS`.

## How results are counted

Results use Scottish STV with a fixed Droop quota. A closed election is counted once per number of
seats and the result is stored, so every viewer sees the same outcome. Ties are broken by the most
recent earlier round where the tied candidates had different votes, and if they were level at every
round, by a lot drawn from a seed that is recorded when the election closes and returned with the
results (`tieBreakSeed`), so anyone can re-run the count.

## Technologies

This project was built and deployed using the following technologies:

- [Ktor](https://ktor.io/)
- [PostgreSQL](https://www.postgresql.org/)
- [Google Cloud Run](https://cloud.google.com/run)
- [Firebase Authentication](https://firebase.google.com/docs/auth)