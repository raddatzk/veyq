// `infra:*` — the bundled dev infra (MariaDB + Garage S3, plus mailpit from the mail profile), infra/README.md.
//
// The dev infra is ONE per machine: infra/docker/docker-compose.yml names its containers (`veyq-mariadb`, `veyq-garage`,
// …). So every task here runs the MAIN checkout's compose file, also from a worktree. Compose resolves a file's relative
// mounts (`./garage.toml`, `./traefik-dev`) against that file's directory, and the file declares its project (`name:
// infra`, ADR 0106), so a worktree's copy is the same project with other mount sources — and `up` recreates the running
// containers onto the worktree's files (it did, 2026-09-24). Two worktrees, one infra: their backends share its database
// and bucket (inbox #456).
val mainCheckout: File = providers.exec {
    workingDir = rootDir
    commandLine("git", "rev-parse", "--path-format=absolute", "--git-common-dir")
}.standardOutput.asText.get().trim().let { File(it).parentFile }
val composeFile = mainCheckout.resolve("infra/docker/docker-compose.yml")
val compose = "docker compose -f '$composeFile' --profile s3 --profile mail"
// LAN mode (infra/README.md § LAN mode): `up` adds the `lan` profile's door (on loopback, like every port of the stack)
// only where `veyq.lanHost` is set; `down` and `wipe` always name it, so a door left from an earlier run goes with the
// rest. The network reaches the door only through `lan`, the tunnel, which runs in the foreground until Ctrl+C.
@Suppress("UNCHECKED_CAST")
val lan = gradle.extra["veyq.lan"] as Map<String, String>
@Suppress("UNCHECKED_CAST")
val ports = gradle.extra["veyq.ports"] as Map<String, String>
val composeUp = if (lan.isEmpty()) compose else "$compose --profile lan"
val composeAll = "$compose --profile lan"

tasks.register<Exec>("up") {
    group = "veyq"
    description = "Starts the dev infra ($composeFile) and waits for MariaDB to be healthy."
    workingDir = mainCheckout
    // Two steps on purpose: the first `up` starts everything and exits 0; the second waits only on the mariadb
    // healthcheck so Flyway never races a cold DB. The store comes up running but not usable, and nothing here waits
    // for it: the backend provisions it itself on its first start (ADR 0067). Waiting on the WHOLE project is a habit
    // worth not forming — any container that exits, even cleanly, makes `--wait` exit 1.
    commandLine("sh", "-c", "$composeUp up -d && $compose up -d --wait mariadb")
    ports["backendPort"]?.let { environment("VEYQ_LAN_BACKEND_PORT", it) }
}

tasks.register<Exec>("down") {
    group = "veyq"
    description = "Stops the dev infra and removes its containers; the data volumes stay."
    workingDir = mainCheckout
    commandLine("sh", "-c", "$composeAll down")
}

tasks.register<Exec>("wipe") {
    group = "veyq"
    description = "DESTRUCTIVE: stops the dev infra AND deletes its volumes — the dev database and every stored blob. " +
        "Afterwards .run/.env's key material is stale: backend:run, then backend:seed (src/web/CLAUDE.md, cold start)."
    workingDir = mainCheckout
    commandLine("sh", "-c", "$composeAll down -v")
}

tasks.register<Exec>("lan") {
    group = "veyq"
    description = "Opens LAN mode's door to the home network until Ctrl+C: scripts/lan_tunnel.py on veyq.lanPort " +
        "(default 18081) to traefik-lan on 127.0.0.1:18082 (infra:up with veyq.lanHost first; infra/README.md § LAN mode)."
    workingDir = rootDir
    // the tunnel is the one opening, so it exists only where LAN mode was asked for: no veyq.lanHost, no task to run
    doFirst { require(lan.isNotEmpty()) { "LAN mode is off: set veyq.lanHost (infra/README.md § LAN mode)" } }
    commandLine("python3", "scripts/lan_tunnel.py", "--port", lan["port"] ?: "18081", "--door", "18082")
}
