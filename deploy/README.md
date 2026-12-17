# deploy

- `api/`: API Dockerfile.
- `cli/`: admin CLI Dockerfile (includes `import.sh`).
- `web/`: web Dockerfile (builds the frontend, serves it with nginx over HTTPS), the nginx template and the certificate start script.
- `certs/`: optional `tls.crt` and `tls.key` for https://localhost (gitignored); without them the web container makes a self-signed certificate.
- `compose.yaml`: Postgres, API, web, and CLI (the `cli` profile, run on demand). Start it as described in the root `README.md`.
- `.env.example`: copy to `.env` (gitignored) and set `DB_PASSWORD`.
- `demo.sh`: `start`, `import` and `seed` for the demo (see "Demo in three commands" in the root `README.md`).
- `test/smoke`: smoke tests for the images (`scripts/check-all.sh images`).
