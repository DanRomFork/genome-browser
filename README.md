# Genome Browser

A web genome browser: Scala API, Postgres, React frontend.

## Run

Prerequisite: Docker with Compose v2.

```sh
cp deploy/.env.example deploy/.env   # then set DB_PASSWORD
mkdir -p data
docker compose -f deploy/compose.yaml up -d --build
```

Check it is up:

```sh
curl -s localhost:8080/api/v1/health   # or your API_PORT, if set in deploy/.env
```

Run an admin CLI command:

```sh
docker compose -f deploy/compose.yaml run --rm cli genome-browser --help
```

Stop with `docker compose -f deploy/compose.yaml down`. Add `-v` to also delete the database.

## Development

See `docs/` for the plan and design, and `.claude/skills/build-test/SKILL.md` for build, test and run commands.
