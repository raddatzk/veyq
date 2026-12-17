// `backend:*` — the backend is RUN through its own wrapper, never included in this build: an included build's
// verification metadata is ignored in favour of the including build's, so `src/backend/gradle/verification-metadata.xml`
// would stop applying (settings.gradle.kts). `src/backend/` stays a build of its own, exactly as the Dockerfile and CI
// use it.
@Suppress("UNCHECKED_CAST")
val ports = gradle.extra["veyq.ports"] as Map<String, String>
@Suppress("UNCHECKED_CAST")
val lan = gradle.extra["veyq.lan"] as Map<String, String>
val backendDir = rootDir.resolve("src/backend")

tasks.register<Exec>("run") {
    group = "veyq"
    description = "Starts the backend in dev mode (quarkusDev, %dev profile) against the dev infra (infra:up first). " +
        "A debugger attaches to quarkusDev's JDWP port: 5005, or veyq.debugPort."
    workingDir = backendDir
    commandLine(listOfNotNull("./gradlew", "quarkusDev", ports["debugPort"]?.let { "-Ddebug=$it" }))
    // Presigned URLs are signed for the origin the browser is on, so the endpoint follows the web port — never set
    // on its own, since the two disagreeing is an upload that fails in the browser with nothing pointing at why.
    ports["webPort"]?.let { environment("VEYQ_BUNDLED_STORE_PUBLIC_ENDPOINT", "http://veyq.localhost:$it") }
    // LAN mode: signed for the door a device on the network reaches (infra's traefik-lan). There is one endpoint, so
    // while it is on, the browser at veyq.localhost loads no blob (its origin is not the signed one).
    lan["host"]?.let { environment("VEYQ_BUNDLED_STORE_PUBLIC_ENDPOINT", "http://$it:${lan.getValue("port")}") }
    ports["backendPort"]?.let { environment("QUARKUS_HTTP_PORT", it) }
    ports["backendAdminPort"]?.let { environment("VEYQ_ADMIN_CHANNEL_PORT", it) }
}

tasks.register<Exec>("seed") {
    group = "veyq"
    description = "Births the local dev principal from .run/.env against the running backend (pnpm run bootstrap:user " +
        "in src/web/; src/web/CLAUDE.md owns its inputs). Re-running needs a fresh instance: infra:wipe, backend:run, then this."
    workingDir = rootDir.resolve("src/web")
    commandLine("pnpm", "run", "bootstrap:user")
    ports["backendPort"]?.let { environment("VEYQ_BASE", "http://localhost:$it") }
    ports["backendAdminPort"]?.let { environment("VEYQ_ADMIN_BASE", "http://127.0.0.1:$it") }
}

tasks.register<Exec>("build") {
    group = "veyq"
    description = "Builds the backend's fast-jar into src/backend/build/quarkus-app (quarkusBuild in src/backend/; runs no tests — that is src/backend/'s ./gradlew check)."
    workingDir = backendDir
    commandLine("./gradlew", "quarkusBuild")
}

tasks.register<Exec>("image") {
    group = "veyq"
    description = "Builds the app image veyq:local from src/backend/Dockerfile (backend with web's SPA baked in), " +
        "context the repo root as checks.yml builds it."
    workingDir = rootDir
    commandLine("docker", "build", "-f", "src/backend/Dockerfile", "-t", "veyq:local", ".")
}
