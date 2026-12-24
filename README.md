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
`invalid_request`, `invalid_ballot`, `invalid_election`, `invalid_photo` (400), `not_administrator`,
`invite_only`, `sign_in_required` (403),
`election_not_found` (404), `election_closed`, `already_voted` (409), and
`photo_limit_reached` (429).

## Who can vote

Each election is one of three kinds:

- **Signed-in accounts** (the default): anyone with the link who signs in, once per account.
- **Public** (`allowsAnonymous`): anyone with the link, without signing in. The web app signs them in
  with Firebase's anonymous sign-in, which must be turned on in the Firebase console
  (Authentication > Sign-in method > Anonymous). It's one ballot per browser, not per person: a
  private window or a second device can vote again.
- **Invite only** (`isPrivate`): only one-time invite links.

Anonymous sign-ins can only vote and look up their own id. Every other signed-in route refuses them,
because they have a separate principal type (`AnonymousFirebaseUser`).

## How results are counted

Results use Scottish STV with a fixed Droop quota. The number of seats is chosen when the election
is created (`numWinners` in the create request, default 1), so it can't be changed after people see
the results. Elections created before seats were saved count as one seat. A closed election is counted once per number of
seats and the result is stored, so every viewer sees the same outcome. Ties are broken by the most
recent earlier round where the tied candidates had different votes, and if they were level at every
round, by a lot drawn from a seed that is recorded when the election closes and returned with the
results (`tieBreakSeed`), so anyone can re-run the count.

## Closing elections on time

When an election with an end time is created, or its end time changes, the API asks a Cloud Tasks
queue for a one-off task at that time. The task calls `POST /api/v1/elections/close-scheduled`,
which closes the election (sending the "results are in" notifications) and counts it, so the first
person to open the results gets them at once. Nothing runs between closes, so the database can
sleep. A task that arrives early because the end time moved later schedules the new time instead;
Cloud Tasks can't schedule more than 30 days ahead, so later end times hop in 29-day steps.

This needs `SCHEDULER_SECRET`, `CLOSE_TASKS_QUEUE` (`projects/P/locations/L/queues/Q`) and
`API_URL` (the service's own URL). Without them, or if the queue can't be reached, elections still
close the moment anyone opens them after their end time. The task sends the secret in the
`X-Scheduler-Secret` header; without `SCHEDULER_SECRET` the routes answer 404.

`POST /api/v1/elections/close-due` (same header) is a catch-up sweep to run by hand if tasks were
ever lost: it closes every election past its end time and counts up to 20 closed elections that
have no stored result.

## Photos

Profile and candidate photos are uploaded to the API (`POST /api/v1/photos` for a candidate's,
`POST /api/v1/users/photo` for the caller's own, with the image as the body) and kept in a Cloud
Storage bucket. Browsers load them straight from the bucket, so showing a photo never wakes the API.

To keep costs near zero and discourage abuse:

- Only signed-in people can upload, at most 30 photos a day each and 500 a day in total
  (`domain/Photos.kt`).
- Uploads can be at most 512 KB and 1024 pixels a side, and every one is redrawn as a 256-pixel
  JPEG, so nothing but a small image without metadata is ever stored.
- A candidate can only be given a photo uploaded by the person saving the election.
- Photos nothing uses are deleted after a day, during later uploads.

To take a photo down, delete its file from the bucket. Browsers may keep a copy for up to a day.

This needs `PHOTOS_BUCKET`, a bucket the API's service account can write to (Storage Object User)
and anyone can read by name but not list (`allUsers` with Storage Legacy Object Reader). Without it,
uploads answer 503 and everything else works.

## Technologies

This project was built and deployed using the following technologies:

- [Ktor](https://ktor.io/)
- [PostgreSQL](https://www.postgresql.org/)
- [Google Cloud Run](https://cloud.google.com/run)
- [Firebase Authentication](https://firebase.google.com/docs/auth)