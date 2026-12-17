---
name: build-test
description: How to build, run, and test this project - sbt backend (backend/) and Vite/React frontend (frontend/) commands for compiling, testing, checking, and running.
---

# Build & test

Requires JDK 21 and Node (`frontend/package.json` engines: `^22.22.2 || ^24.15.0 || >=26.0.0`); CI uses the exact Node version in `.nvmrc` (the fixture test compares gzip bytes, which depend on Node's zlib).

## Full check (run before every commit)

- `scripts/check-all.sh` runs backend, frontend and fixtures jobs and stops at the first failure; `scripts/check-all.sh backend|frontend|fixtures` runs one job. GitHub Actions (`.github/workflows/ci.yml`) calls the same script per job.
- `scripts/check-all.sh images` (opt-in, needs Docker; not part of the default run) builds the images and runs every `deploy/test/smoke/*.sh`, including the web image test (`web-image.sh`). CI runs it as a separate job.
- `scripts/check-all.sh e2e` (opt-in, needs Docker) runs the Playwright suite against the throwaway `gb-e2e` stack, Chromium by default; `E2E_PROJECTS="firefox webkit"` picks others. It installs missing browsers (headless shell for Chromium). CI runs it on Chromium; `.github/workflows/nightly.yml` runs Firefox and WebKit nightly.
- `scripts/check-all.sh audit` runs `npm audit --audit-level=high` in `frontend/` and `--omit=dev` in `deploy/cli/jbrowse/`; the nightly workflow runs it too.

## Docker images (build from the repo root; context allowlist in `.dockerignore`)

- API: `docker build -f deploy/api/Dockerfile -t genome-browser-api .` (staged by sbt-native-packager; runs as uid 1000; needs `DB_*` env like the local run).
- Web: `docker build -f deploy/web/Dockerfile -t genome-browser-web .` (builds the frontend in a Node stage, serves it with nginx over HTTPS on 443). At start it uses `deploy/certs/tls.crt` and `tls.key` if both are mounted, else makes a self-signed certificate for localhost (logged). It proxies `/api/` to the `api` service and serves `/data/` read-only from `./data`. `HSTS_MAX_AGE` (image default 31536000; Compose 0 locally) must be a whole number of seconds, or the container exits at start. Smoke test: `deploy/test/smoke/web-image.sh`.
- CLI: `docker build -f deploy/cli/Dockerfile -t genome-browser-cli .` (add `--target test` for the bats image). Tools: `genome-browser` (Scala admin CLI), samtools/bgzip/tabix, node + `jbrowse` (@jbrowse/cli pinned via `deploy/cli/jbrowse/package-lock.json`; it carries a `decompress` override, see the Dockerfile comment). No entrypoint: name the command, e.g. `docker run --rm genome-browser-cli samtools --version`. Workdir and data volume: `/data`.
- Import files (in the CLI image): `import.sh [--mirror URL] [--data-dir DIR] [--annotation-source TEXT] --annotation-release TEXT <GCF_…_name>`; mirror defaults to NCBI's FTP, data dir to `/data`. Writes `/data/<accession>/sequence/` (shared) and `/data/<accession>/<set-id>/` atomically; re-running the same command is a no-op. Exit 0 ok, 1 failed or refused, 2 usage. bats tests: `deploy/test/import-files.bats`, run by `deploy/test/smoke/import-bats.sh` (part of `check-all.sh images`) against `test/fixtures/tiny` via `--mirror file:///fixtures`.
- Register an imported set (normally called by import.sh): `genome-browser register-assembly /data/<accession>/<set-id>`; needs `DB_URL`/`DB_USER`/`DB_PASSWORD`, runs Flyway itself. Exit 0 registered or already registered, 1 config/DB error or usage, 2 invalid import directory (no DB access), 3 catalog conflict. Logs go to stderr; stdout is the one result line.
- Account admin commands (CLI image or `cli/run`): `genome-browser invite create --email E`, `reset-link create --email E` (stdout: just the link, token after `#`; stderr: who and expiry), `user list` (TSV). Exit 0 ok, 1 failure, 2 invalid email, 3 email in use (invite), 4 no active account (reset-link). `SITE_URL` (default `https://localhost`) is the link base. Exit codes live in `genomebrowser.cli.ExitCodes`.
- Comment moderation: `genome-browser comment hide --id UUID` (canonical lowercase UUID). Result on stderr, stdout empty. Exit 0 hidden or already hidden, 1 failure, 2 invalid id, 3 comment deleted by its author, 4 unknown id.
- Browser-test users: `genome-browser seed-e2e` needs `E2E_SEED=1` and an empty database (deleted users count). On success stdout is one line of JSON, `{"users":[{"email","display_name","password","session"}]}` for alice and bob (`@e2e.test`), and stderr gets a count. Exit 0 seeded, 1 failure, 2 `E2E_SEED` not set to `1`, 3 users exist. Run it only against a throwaway database: `E2eSeedSuite` and `CommentCommandsSuite` cover it, and a test checks that `deploy/compose.yaml` never sets `E2E_SEED`.

## Backend (run from `backend/`, the sbt root)

- Compile: `sbt compile`
- Test: `sbt test` (munit); single suite `sbt "testOnly *FooSuite"`, single test `sbt "testOnly *FooSuite -- *test name*"`
- Check (scalafmt incl. sbt files, scalafix `--check`, test): `sbt check`
- Database tests (anything using `genomebrowser.testkit`) need Docker running; they start `postgres:18.7-trixie` via Testcontainers, one container per test JVM. Extend `DatabaseSuite` and use `dbTest` (each test's writes are rolled back).
- Fix formatting and lint: `sbt fix` (scalafix runs before scalafmt; keep that order)
- Demo: `deploy/demo.sh start`, `import [culex|aedes|all]`, `seed` (root README, "Demo in three commands"); tested without Docker by `deploy/test/smoke/demo-script.sh`.
- Full stack: see the root README (`docker compose -f deploy/compose.yaml up -d --build`, password in `deploy/.env`, API on 127.0.0.1:8080, the web app on `https://localhost` (`WEB_PORT`, default 443, 127.0.0.1 only; `curl -k https://localhost/api/v1/health` goes through nginx), CLI via `run --rm cli ...`).
- Run the API from sbt instead (needs Postgres). Start a local database once:
  `docker run -d --name gb-postgres -p 5432:5432 -e POSTGRES_USER=genome_browser -e POSTGRES_PASSWORD=dev -e POSTGRES_DB=genome_browser postgres:18.7-trixie`
  then `DB_PASSWORD=dev sbt api/run` (Git Bash: `DB_PASSWORD=dev "/c/Program Files (x86)/sbt/bin/sbt" api/run`). Serves on :8080, runs Flyway migrations on start, exits non-zero if the config is invalid or the database is unreachable. Stop the database with `docker rm -f gb-postgres`.
- API env vars: `HOST`, `PORT`, `DB_URL` (default `jdbc:postgresql://localhost:5432/genome_browser`), `DB_USER` (default `genome_browser`), `DB_PASSWORD` (required, no default), `DB_POOL_SIZE` (2..50, default 10).
- Dev server: interactive `sbt` then `~api/reStart` (with `DB_PASSWORD` set in the shell); a non-interactive `sbt api/reStart` exits and kills the app
- Health check: `curl -si localhost:8080/api/v1/health` (runs `select 1`; expects 200 `{"status":"ok"}` and an `X-Request-ID` header, or 503 ApiError `unavailable` when the database is down, after up to ~5 s). Errors are `ApiError` JSON; one request log line per call.
- Writes (POST/PUT/PATCH/DELETE) need an allowed `Origin` header, or they get 403. Through the Compose web service: `curl -ksi -c jar -H 'Origin: https://localhost' -H 'Content-Type: application/json' -d '{"email":"…","password":"…"}' https://localhost/api/v1/login`, then `curl -ksi -b jar https://localhost/api/v1/me`. Settings: `COOKIE_SECURE` (default true), `ALLOWED_ORIGINS` (comma-separated, exact match; the API and Compose default to `https://localhost`, and browsers omit `:443`; with another `WEB_PORT`, include it). Tests create users at the db level (`AdminAccounts.createInvite` + `AccountService.signUp`, `Argon2Params.Fast`); api tests build the app through `TestApp` (`withAccounts`; `withComments` adds comments over the same database and clock).
- Warnings are fatal (tpolecat); generated code under `src_managed` is exempt. Tests and run are forked with `-Duser.timezone=UTC`.
- Server code is generated by guardrail from `api/openapi.yaml` into `backend/api/target/scala-2.13/src_managed/` (package `genomebrowser.api.generated`). Never edit it; change the spec.
- Dependency versions live in `backend/project/Dependencies.scala`.
- sbt lives at `C:\Program Files (x86)\sbt\bin` and may not be on PATH in agent shells. From Git Bash use `"/c/Program Files (x86)/sbt/bin/sbt"` (the bash script), not `sbt.bat` (quoted args break).

## Frontend (run from `frontend/`)

- Install: `npm ci`
- Dev loop: frontend changes are checked through https://localhost only. Rebuild with `docker compose -f deploy/compose.yaml up -d --build web` (~10 s warm), then reload. `npm run dev` serves the frontend alone: it has no API and no proxy.
- Build: `npm run build`; types: `npm run typecheck`; bundle size: `npm run check:bundle` (`scripts/check-bundle.ts`; fails if the shell (entry script, modulepreloads, stylesheets, gzipped) exceeds 120 KiB; run after build)
- Unit tests: `npm test` (vitest run). Tests live in `frontend/test/` (`*.test.ts(x)`), not beside the source. A file opts into jsdom with a `// @vitest-environment jsdom` first line; shared setup is `test/setup.ts`. Testing Library is available.
- Lint: `npm run lint` (ESLint flat config in `eslint.config.js`: typescript-eslint strict type-checked, react-hooks, react-refresh; Prettier config last).
- Format: `npm run format` writes, `npm run format:check` checks (Prettier, `.prettierrc.json`).
- Contract lint: `npm run lint:api` (redocly, ruleset in `api/redocly.yaml`; must pass; rejects unused components)
- `npm run gen:api` regenerates `src/api/schema.d.ts` from `../api/openapi.yaml`; it is gitignored and excluded from ESLint and Prettier. It also runs automatically before dev, build, test, typecheck and lint.
- `scripts/check-all.sh frontend` runs, in order: `lint:api`, `lint`, `format:check`, `typecheck`, `test`, `build`, `check:bundle`.

## Browser tests (Playwright, run from `frontend/`)

- Needs Docker. Specs live in `frontend/e2e/test/`; the harness in `frontend/e2e/support/`. Import `test` and `expect` from `../support/fixtures.ts`.
- One-time browsers: `npx playwright install --only-shell chromium firefox webkit` (the full `chromium` build is only needed for `--headed` or `--ui`).
- Run: `npm run e2e` (all projects: chromium, firefox, webkit; `npx playwright test --project=chromium` for one). The first run builds the api and cli images, several minutes cold.
- Each run boots a throwaway Compose project `gb-e2e` (`deploy/compose.yaml` + `deploy/compose.e2e.yaml`, env from `deploy/e2e.env`, never `deploy/.env`) on `https://localhost:8443`: Postgres on tmpfs, both `test/fixtures/tiny` assemblies imported, and seeded users alice and bob (written to `frontend/e2e/.state/users.json`). It is removed afterwards and never touches the dev stack. Use `E2E_WEB_PORT` or `E2E_BASE_URL` to change the address.
- `E2E_REUSE=1 npm run e2e` keeps a healthy stack and reuses it; `npm run e2e:up` and `npm run e2e:down` manage it by hand. After a frontend change, refresh the bundle with `docker compose -p gb-e2e --env-file deploy/e2e.env -f deploy/compose.yaml -f deploy/compose.e2e.yaml up -d --build web`. One `gb-e2e` stack per machine at a time.
- Fixtures: `csp` runs automatically and fails a test on any CSP violation (`csp.take()` returns and clears them, for tests that expect one). `pageProblems` is opt-in: it fails a test on console errors, page errors or failed same-origin requests. `users` gives the seeded accounts. `signedIn(user)` sets the session cookie; use it instead of the login form.
- JBrowse probe: `frontend/probe/` is a second Vite page (`/__probe/`, built to `frontend/dist-probe/`) that reports what JBrowse hands a plugin on a drag or right-click. It exists only in the e2e stack, never in `dist/` or the production image. Each run rebuilds it; by hand, `npm run probe:build`.
- `e2e/test/probe.spec.ts` is the JBrowse upgrade canary: a JBrowse bump (the pin in `package.json`) must keep it green in all three browsers.
- `e2e/test/pages/linear-genome-view.ts` is the page object for JBrowse interactions (region, drags, hover rows, right-clicks, menu items). Put JBrowse DOM access there, not in specs. Its hover colour and test ids are JBrowse internals. Its track-scoped methods take `{ trackId }` (test id `trackRenderingContainer-genome-view-<trackId>`); in the app, index 0 is the sequence track.
- Login limit: nginx allows 10 logins per minute per IP (burst 10), and every test shares that bucket. Only login-flow specs should call `/login`; all others use `signedIn`.

## Test fixtures (run from the repo root)

- Shared NCBI-shaped fixtures live in `test/fixtures/tiny/` (assemblies `GCF_000000001.1_spike` and `GCF_000000002.1_tiny2`, laid out like NCBI's download tree). Never edit them by hand.
- Regenerate: `node test/fixtures/generate-tiny.mjs`; check: `node --test "test/fixtures/*.test.mjs"` (includes byte-identical regeneration).
