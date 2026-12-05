# deploy

- `api/`: API Dockerfile.
- `cli/`: admin CLI Dockerfile.
- `compose.yaml`: Postgres, API and CLI (the `cli` profile, run on demand). Start it as described in the root `README.md`.
- `.env.example`: copy to `.env` (gitignored) and set `DB_PASSWORD`.
- `test/smoke`: smoke tests for the images.
