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

## Import an assembly

Downloads a RefSeq assembly (GCF only) and its annotation from NCBI, builds the browser files under `./data`, and registers them in the database. Create `./data` first (the `mkdir` above); otherwise Docker creates it as root and the container user (uid 1000) can't write to it. On Linux, if your own uid isn't 1000, also run `chmod a+w data` (or `sudo chown 1000 data`). The database must be up (`up -d`).

```sh
docker compose -f deploy/compose.yaml run --rm cli import.sh --annotation-release <RELEASE> <GCF_..._name>
```

`<GCF_..._name>` is the assembly's directory name under <https://ftp.ncbi.nlm.nih.gov/genomes/all/GCF/>, and `<RELEASE>` is the annotation release shown in the assembly's README there. For example, the southern house mosquito (*Culex quinquefasciatus*, NCBI annotation release 100, about 170 MB of FASTA):

```sh
docker compose -f deploy/compose.yaml run --rm cli import.sh --annotation-release 100 GCF_015732765.1_VPISU_Cqui_1.0_pri_paternal
```

Exit codes:

- 0: imported and registered, or already imported and registered.
- 1: a step failed or was refused (download, checksum, a conflicting directory in `./data`). Nothing is registered.
- 2: usage error.
- 3: files are written but registration failed (database down, or the catalog conflicts with the files). Fix the cause and re-run the same command.

Re-running the same command is safe: finished files are never changed, and registration does nothing if already done. `import.sh --help` lists all options.

## Development

See `docs/` for the plan and design, and `.claude/skills/build-test/SKILL.md` for build, test and run commands.
