# ADR 0166 — The backend moves to Quarkus 4 and Jackson 3, merged once Hibernate ORM 8 is final

- Status: Accepted
- Built: no ([cr-quarkus-4](../../changes/cr-quarkus-4.md))
- Date: 2026-12-17
- Model: [release-and-deployment](../crosscutting/release-and-deployment.md)

## Context

Renovate proposed Quarkus 4 as a one-line catalog bump (raddatzk/veyq#107, opened 2026-11-26), and 16 checks failed on
it. The bump is four library majors the backend uses directly. Each was measured on 2026-12-17 against
`quarkus-bom-4.0.2.pom` and #107's CI run `49038025050`, and the full table is the CR's § Measured scope:

- **Jackson 2 → 3.1.9** (`com.fasterxml.jackson.{core,databind}` → `tools.jackson.*`; the annotations keep their
  package). The one job that compiled stopped at 587 errors in `:core` alone. 250 of them come from 57 contract
  annotations and one build-logic constant that name a Jackson 2 class.
- **Hibernate ORM 7.4 → 8.0.0.CR2.** Quarkus 4.0.2 and 4.0.2.1 both pin a *release candidate*. Maven Central's
  newest is 8.0.0.CR3 (2026-12-11), and there is no Final. Every lock order and read-committed race the backend
  relies on ([ADR 0078](0078-production-reads-committed-like-its-tests.md)) goes through it, and ORM 8 orders its
  flush by a graph.
- **Vert.x 4 → 5.2.3**, which reads the PROXY header that a link guest's evidence comes from
  ([ADR 0093](0093-a-report-opens-one-window-for-the-moderator-and-a-hold-copies-never-blocks.md) § 10).
- **Flyway 12 → 13.12.2**, which meets the history of every installed instance.

Quarkus 3.40 is an LTS line and is not deprecated, so nothing forces the move yet. The CLAUDE.md rule against
deprecated dependencies does not apply.

## Decision

1. **The migration is built now and merged only once a Quarkus 4.0.x ships Hibernate ORM 8.0 Final** (owner
   2026-12-17). It is built on its own branch and pull request, never on Renovate's. Until then `main` stays on the
   3.40 LTS line, and the branch takes Renovate's 4.0.x bumps. A release candidate of the layer that holds every lock
   order is no foundation to ship, and the work itself should not wait for it.
2. **Jackson 3 throughout, on Quarkus 4's defaults** (owner 2026-12-17). There is no Jackson 2 compatibility
   setting, and none of the six `quarkus.jackson.*` features the Quarkus guide names is set in `application.properties`.
   Four of them already default to Jackson 3's behaviour. The other two, `fail-on-empty-beans` and
   `write-durations-as-timestamps`, keep Jackson 2's, which is what the backend runs on today, so nothing changes
   there. Where a default does matter, a slice test holds it instead of a config line: the
   two features that refuse more. An explicit `null` for a required number or boolean, which Jackson 2 bound as `0` /
   `false`, and bytes after the body now answer the contract's `400 invalid_request`. This is the gap `NullRefused`
   already closes for optional fields, and none of the generated clients sends either. A later Quarkus that changed
   either default would turn that test red, not move the API silently. The output-only changes reach nothing measured: no
   `@JsonView`, no test that compares raw JSON text. Property order on the wire becomes alphabetical, and so does the
   property order of stored JSON.

## Consequences

- A malformed body that was accepted before is now refused. The release note says so.
- Quarkus 4 refuses at startup a MariaDB older than 11.4. Every image the repository names is 11.4 or newer; an
  operator's external database is the only one this can reach, and the release note says so too.
- Rows that Jackson 2 wrote (hold and case copies, guest-write records, the erasure ledger) are read by Jackson 3. The
  CR proves that with a stored Jackson 2 payload.
- Renovate's #107 is superseded. It is never pushed to (ADR 0158), and it closes once `main` holds the version.
