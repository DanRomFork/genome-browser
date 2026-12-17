# Genome Browser

A web genome browser: Scala API, Postgres, React frontend.

## Demo in three commands

You need Docker with Compose v2 (on Windows, run these in Git Bash), about 600 MB of downloads (both mosquito genomes), about 620 MB of disk for them in `./data`, and about 1.5 GB for the Docker images.

```sh
deploy/demo.sh start    # makes deploy/.env and ./data, builds the images, starts the stack (a few minutes the first time)
deploy/demo.sh import   # downloads and imports both mosquitoes (5 to 10 minutes); "import culex" is the quick one, about 165 MB
deploy/demo.sh seed     # adds fictional discussion threads (under a minute)
```

Open https://localhost. The browser warns about the certificate because the web container makes its own; accept it to go on. The first genome in the Genome dropdown opens by default (*Aedes albopictus* when both are imported). For the Culex genome open https://localhost/?assembly=GCF_015732765.1, or pick it in the dropdown. Search a gene in the location box, e.g. `LOC6030777` on Culex.

To sign in, make a sign-up link with `invite create`, or a password reset link for a demo user with `reset-link create --email <name>@demo.test` (see "Manage accounts" below). `seed` prints both commands.

Stop with `docker compose -f deploy/compose.yaml down`. Add `-v` to also delete the database; do that too if you ever delete `deploy/.env`, because the database keeps the old password. To start completely over, also run `rm -rf data`.

If another copy of the stack runs on this machine, set `COMPOSE_PROJECT_NAME`, `WEB_PORT`, `SITE_URL` and `ALLOWED_ORIGINS` (see `deploy/.env.example`) before the three commands.

## Run by hand

`deploy/demo.sh start` does these steps for you.

Prerequisite: Docker with Compose v2.

```sh
cp deploy/.env.example deploy/.env   # then set DB_PASSWORD
mkdir -p data
docker compose -f deploy/compose.yaml up -d --build
```

Check it is up:

```sh
curl -s localhost:8080/api/v1/health   # or your API_PORT, if set in deploy/.env
curl -k https://localhost/api/v1/health   # the same through nginx (or your WEB_PORT)
```

Open https://localhost for the web app. The web container makes a self-signed certificate at start, so the browser warns; for a trusted one, put mkcert's files in `deploy/certs/` as `tls.crt` and `tls.key` (see `deploy/.env.example`).

The genome view opens the first imported assembly in catalog order (organism, then accession), or the one named by `?assembly=<accession>`. Search a gene or locus in the location box.

The API mounts `./data` read-only and logs one annotation index line per imported set at startup. It starts without any imports.

Run an admin CLI command:

```sh
docker compose -f deploy/compose.yaml run --rm cli genome-browser --help
```

Stop with `docker compose -f deploy/compose.yaml down`. Add `-v` to also delete the database.

## Import an assembly

Downloads a RefSeq assembly (GCF only) and its annotation from NCBI, builds the browser files under `./data`, and registers them in the database. Create `./data` first (the `mkdir` above); otherwise Docker creates it as root and the container user (uid 1000) can't write to it. On Linux, if your own uid isn't 1000, also run `chmod a+w data` (or `sudo chown 1000 data`). The database must be up (`up -d`).

```sh
docker compose -f deploy/compose.yaml run --rm cli import.sh --annotation-release <RELEASE> <GCF_..._name>
```

`<GCF_..._name>` is the assembly's directory name under <https://ftp.ncbi.nlm.nih.gov/genomes/all/GCF/>, and `<RELEASE>` is the annotation release shown in the assembly's README there. `deploy/demo.sh import` runs this for two mosquitoes. For example, the southern house mosquito (*Culex quinquefasciatus*, NCBI annotation release 100, about 170 MB of FASTA):

```sh
docker compose -f deploy/compose.yaml run --rm cli import.sh --annotation-release 100 GCF_015732765.1_VPISU_Cqui_1.0_pri_paternal
```

Exit codes:

- 0: imported and registered, or already imported and registered.
- 1: a step failed or was refused (download, checksum, a conflicting directory in `./data`). Nothing is registered.
- 2: usage error.
- 3: files are written but registration failed (database down, or the catalog conflicts with the files). Fix the cause and re-run the same command.

Re-running the same command is safe: finished files are never changed, and registration does nothing if already done. `import.sh --help` lists all options.

## Manage accounts

The database must be up (`up -d`). Each command prints one link on stdout; stderr says who it is for and when it expires.

```sh
docker compose -f deploy/compose.yaml run --rm cli genome-browser invite create --email <addr>
docker compose -f deploy/compose.yaml run --rm cli genome-browser reset-link create --email <addr>
docker compose -f deploy/compose.yaml run --rm cli genome-browser user list
```

- `invite create` makes a sign-up link for an email address. Links last 7 days. The token is after `#`, so it stays out of server logs.
- `reset-link create` makes a password reset link for an active account. A new one replaces the user's unused reset link.
- `user list` prints tab-separated rows (`id`, `status`, `email`, `display_name`, `created_at`, `last_seen_at`). Deleted accounts show `-` for email and name.
- Links use `SITE_URL` from `deploy/.env`: set it to the public origin the web app is served from (default `https://localhost`).

Exit codes: 0 ok; 1 failure (config or database); 2 invalid email; 3 `invite create` refused because an active account already uses the email; 4 `reset-link create` refused because no active account uses the email.

## Moderate comments

The database must be up (`up -d`).

```sh
docker compose -f deploy/compose.yaml run --rm cli genome-browser comment hide --id <uuid>
```

Hides a comment. The thread leaves the track once no visible comment is left. Hiding an already hidden comment does nothing. Exit codes: 0 hidden or already hidden; 1 failure; 2 invalid id (not a lowercase UUID); 3 the author deleted the comment, which stays deleted; 4 no comment with that id.

## Seed demo discussions

The database must be up (`up -d`), and at least one assembly imported.

```sh
docker compose -f deploy/compose.yaml run --rm cli genome-browser seed-demo
```

Adds fictional threads and comments to every imported assembly (or only `--assembly <accession>`, repeatable), reading the gene models from `./data`. Safe to run again: a second run reports "already there" and changes nothing. Demo accounts (`@demo.test`) get random passwords that are never printed; to sign in as one, run `reset-link create --email <name>@demo.test`. Exit codes: 0 seeded or already there; 1 failure; 2 invalid accession; 3 a demo thread was changed by hand or conflicts with different content (the other threads are still seeded); 4 no assembly registered, unknown assembly, or missing annotation file.

## Development

See `docs/` for the plan and design, and `.claude/skills/build-test/SKILL.md` for build, test and run commands. `genome-browser seed-e2e` creates fixture users for the browser tests; it refuses unless `E2E_SEED=1` is set and the database has no accounts.
