# Repsy e2e

An end-to-end protocol-test harness (Playwright + TypeScript), outside the Maven reactor, that
drives real client flows (`mvn deploy`, `npm publish`, ...) against a real Repsy instance, with all
data seeded through the panel API. Step 1 ("skeleton") built the tooling, config, the panel API
client, a seeder with cleanup, a sweep script and the stack/runner containers, proven by one test
suite (`tests/skeleton`). Step 2 ("scenario engine + maven") built the scenario model
(`src/scenarios/`) and its catalog, the maven client adapter and runner, and the full catalog
running green against a local stack; since then the maven catalog also covers SNAPSHOT deploys and
redeploys, and the refusal scenarios check that nothing was stored ("SNAPSHOT and redeploy
behaviour, as probed", below). This is **step 3a ("generalise the engine + npm")**: the scenario
loop itself (`scenarios/loop.ts`) and the `ProtocolAdapter` interface (`scenarios/adapter.ts`) it
runs, generalised out of what was maven-only code so a second protocol reuses it verbatim, plus the
npm client adapter and runner. This is **step 3b ("cargo")**: a third worked example of the same
`ProtocolAdapter` shape, the Cargo (Rust crate registry) client adapter and runner, plus a second
routing-around hook on the loop itself (`ProtocolAdapter.knownPublishSideEffect`, the publish-side
analogue of `knownConsumeFailure`, for a candidate backend bug that corrupts storage on a refused
duplicate publish — see "Cargo runner" below). This is **step 3c ("nuget")**: a fourth worked
example, the NuGet (.NET package registry) client adapter and runner — the first protocol in this
harness with a REAL override conflict (`409`) and a real releases/snapshots `422`, so it is also the
first to exercise the catalog's `conflict` outcome for real (see "NuGet runner" below). This is
**step 4a ("docker")**: a fifth worked example, the Docker (Registry HTTP API V2 / OCI distribution)
client adapter and runner — the first protocol in this harness with a genuine two-hop Bearer
token-exchange auth model instead of Basic-per-request, and the first with a daemonless real client
(`crane`, go-containerregistry) instead of a language toolchain (see "Docker runner" below). This is
**step 4b ("helm")**: a sixth worked example, and the first protocol where Repsy implements TWO
independent wire protocols on the same port for the same package format — OCI distribution-spec
(`helmAdapter`, `clients/helm.ts`) and the classic ChartMuseum protocol (`helmClassicAdapter`,
`clients/helm-classic.ts`) — so the shared catalog runs TWICE, once per mode, inside one runner/
project (see "Helm runner" below). This is **step 4c ("pypi")**: a seventh worked example, the PyPI
(Python Package Index) client adapter and runner — real `twine upload`/`pip download` against a
hand-built wheel, a single-hop Basic auth model like maven/npm/cargo/nuget/helm, and a real,
per-FILENAME override rule (see "PyPI runner" below). This is **step 4d ("go")**: an eighth
worked example, the Go module proxy (GOPROXY protocol) client adapter and runner — the first
protocol in this harness with NO official publisher at all (Repsy is push-only; the only documented
way in is a single `curl -T`), so `publish`/`seedPublish` drive real `curl` while `resolve` drives
the real `go` toolchain, and the first protocol whose consume side needs its own in-process HTTPS
terminator (`clients/go-tls-shim.ts`) because the `go` command refuses outright to pass
credentials to a plain-http `GOPROXY` URL (see "Go runner" below). This is **step 4e ("ruby")** —
**the LAST protocol adapter of step 4**: a ninth worked example, the Ruby gem (RubyGems/Bundler)
client adapter and runner, real `gem push`/`bundle install` against a hand-built `.gem`, and the
step whose plan carried the single most consequential gating hypothesis of the whole harness — that a
real `bundle install` could not consume from Repsy OS at all — which was probed live FIRST and
REFUTED (see "Ruby runner" below). Step 4 is now complete: eight worked examples plus this one prove
the `ProtocolAdapter` shape scales across every package format Repsy implements; nothing about the
model itself is maven-specific.

## Rules

- **Every name this harness creates is prefixed `e2e-<runid>-`** (see `src/seed/run-id.ts`), so a
  crashed run's leftovers are always identifiable and `./run.sh sweep` can find them without
  touching anything else.
- **Every test cleans up after itself.** The `seeder` fixture (`src/scenarios/fixtures.ts`) tracks
  everything it creates and deletes it in reverse order when the test ends, tolerating an entity
  that is already gone.
- **Tests only ever run inside a runner container**, never on the host (`docker-compose.runners.yml`).
  The host needs Docker; it does not need Node, Maven, or any protocol client. (Host-side `pnpm
install`/`lint`/`tsc`/`gen:api`/`format` are dev tooling, not test execution, and are fine to run
  directly — see Verification below.)
- **A client never sees the runner's environment** (RPS-1364, RPS-1446). Every real client runs with an
  allow-list environment built by `clientEnv` (`src/clients/client-env.ts`): the invocation's isolated
  `HOME`, a few runner variables (`PATH`, locale, `TMPDIR`, proxy and TLS trust), the client's own
  settings and, where a live run showed the need, a named runner variable (`RUSTUP_HOME` for cargo, see
  the comment where it is listed). `REPSY_ADMIN_PASSWORD` and every other `REPSY_*` variable stay out of
  the client, its plugins and the scripts it runs. `run()` hands an explicit `env` to the child as its
  whole environment (only a call with no `env`, such as `docker` in the stack runner, inherits) and
  throws on a `REPSY_*` key in it. Each suite has a `tests/<protocol>/sealed-env.spec.ts` that runs
  `env` through `run()` with the suite's own builder and checks what arrived; a new client suite adds
  its builder to the same pattern. ESLint enforces the rest (RPS-1468): `no-restricted-syntax` in
  `eslint.config.js` fails `pnpm lint` on `{ ...process.env }`, `Object.assign(x, process.env)` and
  `env: process.env` anywhere under `src/` and `tests/`, so a new suite cannot copy the runner's
  environment into a child; a harness tool that needs it (`docker compose`) takes `extendEnv: true`.
- **Nothing global is ever touched**: the `admin` user, and a fresh instance's 9 default repos, are
  never created, modified or deleted by anything in this harness.

## Layout

```
e2e/
  package.json  pnpm-lock.yaml  tsconfig.json  eslint.config.js  .prettierrc  .env.example   # package.json is also the package `repsy-e2e` a workspace consumer depends on, see "Consuming the harness from another repository"
  playwright.config.ts        # one project per protocol: "skeleton", "maven", "npm", "npm-clients", "cargo", "nuget", "docker", "helm", "pypi", "go", "ruby"; plus "ui" (the panel in headless Chromium, see "UI suite"), "ui-firefox" and "ui-webkit" (its @smoke subset in the other two engines, see "UI suite: Firefox and WebKit"), "ui-visual" (screenshot comparison, see "UI suite: visual regression") and "api" (raw HTTP at the edge, see "API suite")
  run.sh                       # single entry point: local | test | sweep
  docker-compose.stack.yml     # postgres profile: postgres:18 + Repsy, `run.sh local up|down`
  docker-compose.stack-h2.yml  # H2 profile: Repsy alone (embedded H2, no postgres service), `run.sh local up|down --h2`
  docker-compose.stack-scanner.yml  # OPT-IN overlay on either stack: a stub scanner + Repsy with the scanner enabled, `run.sh local up|down --scanner`, see "Scanner stack"
  docker-compose.stack-trivy.yml  # OPT-IN overlay on either stack: the REAL repsy-scanner-trivy (built from the repository root, `repsy-scanner-trivy/Dockerfile`) + Repsy with the scanner enabled, `run.sh local up|down --trivy`, see "Real scanner stack"
  docker-compose.stack-limits.yml  # OPT-IN overlay on either stack: every configurable upload limit at 64 KiB, `run.sh local up|down --limits`, see "Size-limit leg"
  docker-compose.stack-proxy.yml   # OPT-IN overlay on either stack: an nginx in front of Repsy terminating TLS (RPS-1651), `run.sh local up|down --proxy`, see "Reverse proxy stack"
  docker-compose.stack-encrypted.yml  # OPT-IN overlay on the postgres stack: Repsy with the Repsy Cloud storage plugin on encrypted storage, MinIO and a stub of the credentials endpoint, `run.sh local up|down --encrypted`, see "Encrypted storage leg"
  repsy-cloud/                 # that overlay's MinIO init, credentials stub and the build script of the image with the plugin
  proxy/default.conf.template  # the nginx configuration of that overlay (three listeners, the README's X-Forwarded-* example)
  docker-compose.runners.yml   # one runner service per protocol: "skeleton", "maven", "npm", "npm-clients", "cargo", "nuget", "docker", "helm", "pypi", "go", "ruby"; plus "ui", "ui-firefox", "ui-webkit", "ui-visual" and "api"
  runners/base.Dockerfile      # node:24 + pinned pnpm + the harness; the "skeleton" runner
  runners/maven.Dockerfile     # + pinned Temurin/Maven/Gradle/sbt/Ant + Ivy and gpg; see "Adding a protocol adapter" below
  runners/sbt-warmup/          # the throwaway sbt project maven.Dockerfile builds once to prime the sbt caches (RPS-134)
  runners/npm.Dockerfile       # + nothing else: npm ships with the node:24 base already
  runners/npm-clients.Dockerfile  # + pinned pnpm, yarn classic, yarn berry (npm --prefix /opt/clients/<name>) and bun (copied from oven/bun); see "npm-family clients"
  runners/cargo.Dockerfile     # + a pinned Rust toolchain, copied in from the official rust image
  runners/nuget.Dockerfile     # + a pinned .NET SDK, copied in from the official Ubuntu-noble SDK image
  runners/docker.Dockerfile    # + the static `crane` binary copied out of its own distroless image, `skopeo` (built statically from its pinned tag and commit), `regctl` and `oras` (release binaries, sha256 per arch); no daemon, no socket
  runners/helm.Dockerfile      # + the static `helm` binary + the cm-push plugin installed at build time; no daemon, no socket
  runners/pypi.Dockerfile      # + a pinned CPython copied out of the official python image; pip/twine installed at build time; the static uv binary copied out of Astral's image
  runners/go.Dockerfile    # + a pinned Go toolchain copied out of the official go image, `curl`, and a build-time TLS cert/key for the shim
  runners/ruby.Dockerfile      # + a pinned Ruby toolchain (ruby/gem/bundle/bundler + stdlib) copied out of the official ruby image
  runners/stack.Dockerfile     # + the static `docker` CLI and its compose plugin copied out of docker-cli, a JDK + Maven, crane and npm; the "stack" runner, the only one with the host's Docker socket, see "Stack runner"
  runners/ui.Dockerfile        # + Playwright's own headless Chromium, Firefox and WebKit (build-time install, /ms-playwright); the "ui", "ui-firefox", "ui-webkit" and "ui-visual" runners, see "UI suite"
  runners/scanner-stub.Dockerfile  # the stub scanner of the scanner stack (src/stubs/scanner/ on node:24, no dependencies, no build)
  runners/bump-pins.sh         # re-resolves every content pin of docker-compose.runners.yml (image digests, checksums, skopeo's commit) and prints or writes what differs, see "Runner images and pins"
  runners/ui-seccomp.json      # Playwright's seccomp profile, so Chromium's sandbox works as a non-root uid in Docker
  runners/entrypoint.sh         # regenerates the API client when it is out of date (stamp + lock, safe for concurrent runners; spec and output dir from REPSY_E2E_OPENAPI_SPEC / REPSY_E2E_GEN_OUT), then runs Playwright for one project
  src/
    env.ts                     # typed config from env/.env
    target.ts                  # capabilities derived from REPSY_TARGET: OS or Repsy Cloud (`kind`, the URL scheme `repo` | `owner-repo`, token and user model, plan limits), see "Targets"
    repo-url.ts                # repoPath/repoUrl/imageRef/v2Url/v2RepoUrl: the one place a repository's protocol URL is built, see "Repository URLs"
    api/
      panel-backend.ts         # the `PanelBackend` interface every panel operation goes through, plus `RepoType`, `UserRole`, `UserSpec`, `PanelHttpError`, `UnsupportedPanelOperation` (no runtime import of the generated client)
      os-panel-backend.ts      # `OsPanelBackend implements PanelBackend`: hand-written wrapper around the generated client, which it imports lazily
      backend-registry.ts      # `createPanelBackend()`: the built-in backend of `env.target`, or the module named by `REPSY_E2E_BACKEND_MODULE`
      panel-api.ts             # compatibility re-export of panel-backend.ts (specs import `RepoType` from here); new code imports panel-backend.ts
      generated/                # `pnpm gen:api` output, git-ignored
    seed/
      run-id.ts                 # e2e-<runid>- naming, length/pattern limits
      seeder.ts                 # createUser/createRepo/setSettings/createToken + cleanup(); reserve*/adopt* for entities the UI creates
      sweep.ts                  # deletes e2e-* leftovers older than N hours (or --all)
    stubs/scanner/             # the stub scanner service (rules.ts, server.ts, multipart.ts, main.ts) and its test client (client.ts), see "Scanner stack"
    scenarios/
      types.ts                  # Scenario/Outcome model, outcomeForStatus(), expectationFor()
      catalog.ts                # the scenario matrix -- see "Scenario model" below
      adapter.ts                 # ProtocolAdapter/AdapterResult -- what the loop needs from a client
      loop.ts                    # registerPublishConsumeLoop(adapter): the scenario loop, protocol-agnostic
      coordinates.ts             # slugify(), boundedSemverVersion() -- shared by every adapter's packageName()/version()
      world.ts                  # World/Coordinates/MaterializedCredential types
      fixtures.ts                # Playwright fixtures: panelApi, seeder, world(scenario, adapter)
      remote-throttle.ts        # RemoteAuthBudget/withBackoff429 -- see "Remote hardening" below
      gradle-extras.ts          # registerGradleExtras(dsl): the Gradle-only checks (module metadata, gradle.properties credential), RPS-133
      gradle-locking.ts         # registerGradleLocking(dsl): dependency locking against Repsy (RPS-133)
      gradle-plugin-extras.ts   # registerGradlePluginExtras(dsl): legacy eachPlugin route, missing plugin marker, no Plugin Portal fallback
      sbt-extras.ts             # registerSbtExtras(): the sbt-only checks (file set, cross-build, .credentials, defaults, panel), RPS-134
    ui/                        # the panel UI suite's plumbing (fixtures, session seeding, page objects) -- see "UI suite"
    clients/
      stack.ts                  # findRepsyContainer()/dockerExec()/logLinesContaining(), restartRepsy()/crashRepsy()/recreateRepsy()/restoreStack(): docker exec, logs, restart and compose recreate of the local stack's Repsy container ("Stack runner")
      exec.ts                   # execa wrapper: isolated work dir/HOME, redacted logs, attach-on-fail, an explicit env is the child's whole env
      client-env.ts             # clientEnv(): the allow-list environment every client runs in (RPS-1446); env-probe.ts reads it back for the sealed-env specs
      raw-http.ts                # shared raw-HTTP building blocks: RawResponse, ownerCredential() (alias adminCredential()), authHeader(), sha256Hex, 429 backoff
      maven.ts                  # the maven client: publish()/resolve()/seedPublish(), raw-HTTP status pinning
      maven-raw.ts              # maven-specific raw PUT/GET, repo-tree fingerprint, maven-metadata.xml builders/parsers
      maven-checks.ts            # expectNothingStored / expectSnapshotFollowedThroughMetadata
      maven-adapter.ts           # mavenAdapter: the ProtocolAdapter object registerPublishConsumeLoop takes
      npm-raw.ts                  # npm-specific raw PUT/GET (packument/tarball), publish-document builder
      npm.ts                      # the npm client + npmAdapter: publish()/resolve()/seedPublish(), npm pack/publish/install
      npm-family/                 # the npm-family clients (npm baseline, later pnpm/yarn/bun): NpmFamilyClient, config renderers + the sealed env, adapter, fixtures, wire recorder -- see "npm-family clients"
      pgp.ts                     # real OpenPGP.js key generation and detached signing, no gpg/network
      gpg.ts                     # a real `gpg` key in its own GNUPGHOME (RPS-1316): generate, export the public key, dispose
      maven-signing.ts           # a real `mvn deploy` with maven-gpg-plugin and a Gradle maven-publish + signing publish (RPS-1316)
      gradle.ts                  # the Gradle client: publish()/resolve()/seedPublish() with a Groovy or a Kotlin DSL build file (RPS-133)
      gradle-adapter.ts          # gradleAdapter(dsl): the ProtocolAdapter registerPublishConsumeLoop takes, one per DSL (`gradle-groovy`, `gradle-kotlin`)
      gradle-consumer.ts         # GradleConsumer: one project + Gradle home for several runs, for dependency locking (RPS-133)
      gradle-plugin.ts           # the Gradle client as a plugin consumer: publish a plugin, apply it from pluginManagement (RPS-133)
      gradle-plugin-adapter.ts   # gradlePluginAdapter(dsl): the same loop with a plugin as the artifact (`gradle-plugin-groovy`, `gradle-plugin-kotlin`)
      sbt.ts                     # the sbt client: publish()/resolve()/seedPublish() with a Scala project (RPS-134)
      sbt-adapter.ts             # sbtAdapter: the ProtocolAdapter registerPublishConsumeLoop takes (`sbt`)
      sbt-checks.ts              # expectLiteralSnapshotStored: what an sbt SNAPSHOT publish leaves (literal names, no metadata)
      ivy.ts                     # the Apache Ivy client: publish()/resolve()/seedPublish() with an Ant build and the real Ivy jar (RPS-135)
      ivy-adapter.ts             # ivyAdapter: the ProtocolAdapter registerPublishConsumeLoop takes (`ivy`)
      ivy-checks.ts              # expectPublishStored: what an Ivy publish leaves (the jar and the POM, each with its .sha1/.md5)
      cargo-raw.ts                 # cargo-specific raw PUT/GET (publish/config.json/sparse-index/download), body builder
      cargo.ts                     # the cargo client + cargoAdapter: publish()/resolve()/seedPublish(), cargo package/publish/fetch
      nuget-raw.ts                  # nuget-specific raw PUT/GET (publish/versions/download/registration/service-index), buildNupkg (fflate)
      nuget.ts                      # the nuget client + nugetAdapter: publish()/resolve()/seedPublish(), dotnet nuget push/restore
      docker-image.ts                # hand-assembled OCI image layout builder (layer tar+gzip, config, manifest, index.json, oci-layout)
      docker-raw.ts                  # docker-specific raw HTTP: the two-hop token dance, manifest/blob PUT/GET/HEAD, OCI error envelope
      docker.ts                      # the docker client + dockerAdapter: publish()/resolve()/seedPublish(), crane push/pull
      docker-copy-adapter.ts         # the scenario-loop adapter of the copy clients (CopyClient -> ProtocolAdapter) + openSession, RPS-1478 part B
      docker-skopeo.ts               # skopeo: skopeoAdapter (skopeo copy), its env/auth file, the dir: reader
      docker-regctl.ts               # regctl: regctlAdapter (regctl image copy), its regctl.json renderer
      docker-oras.ts                 # oras: openOrasSession (oras login --password-stdin into an isolated --registry-config file), REFERRERS_TAG, RPS-1478 part C
      docker-tls.ts                  # the ONE place skopeo/regctl/oras's TLS setting is decided (plain HTTP today; the HTTPS leg switches it here)
      docker-client-tests.ts         # seeding + raw comparison helpers of the skopeo/regctl specs
      helm-chart.ts                   # hand-assembled Helm chart .tgz builder (Chart.yaml + values.yaml + marker, ustar+gzip)
      helm-raw.ts                     # raw HTTP for BOTH Helm protocols: OCI manifest/blob PUT/GET/HEAD + classic index/chart/upload/delete
      helm.ts                         # the OCI client + helmAdapter: publish()/resolve()/seedPublish(), helm push/pull --plain-http
      helm-classic.ts                  # the classic (ChartMuseum) client + helmClassicAdapter: helm cm-push / pull --repo
      pypi-raw.ts                     # pypi-specific raw POST/GET (upload/simple page/root index/download), buildWheel (fflate)
      pypi.ts                          # the pypi client + pypiAdapter: publish()/resolve()/seedPublish(), python3 -m twine/pip
      uv.ts                            # the second pypi client: uvAdapter (uv publish / uv lock + uv sync), uvEnv, runUv, a uv.lock reader
      go-raw.ts                     # go-specific raw PUT/GET (@v/list, @latest, .info/.mod/.zip), buildModuleZip (fflate), dirhashHash1
      go-tls-shim.ts                 # in-process HTTPS reverse proxy for a credentialed consume (a real `go` refuses plain-http creds; not used on a TLS stack)
      go.ts                          # the go client + goAdapter: publish()/resolve()/seedPublish(), real curl -T / go mod download
      ruby-raw.ts                          # ruby-specific raw POST/GET/DELETE (gems/yank/versions/info/names/specs.4.8.gz), buildGem (buildTar + node:zlib)
      ruby.ts                              # the ruby client + rubyAdapter: publish()/resolve()/seedPublish(), real gem push / bundle install
    packages/
      maven/                     # mustache templates of the tiny jar project + settings.xml
      ivy/                       # mustache templates of the Ant build, ivy.xml, ivysettings.xml and the consumer ivy.xml (RPS-135)
      gradle/                    # mustache templates of the tiny library (publish) and its consumer, as build.gradle and build.gradle.kts; plugin/ holds the plugin fixture (its one class and the publish/consumer templates)
      npm/                       # mustache templates of the tiny package.json/index.js + .npmrc
      npm-family/                # the same for the npm-family clients, plus .yarnrc, .yarnrc.yml and bunfig.toml
      cargo/                     # mustache templates of the tiny crate + consumer Cargo.toml + .cargo/config.toml
      nuget/                     # mustache templates of nuget.config + the consumer .csproj (the .nupkg itself is built in code, see nuget-raw.ts)
      docker/                    # config.template.json (DOCKER_CONFIG auths entry; the image itself is built in code, see docker-image.ts)
      helm/                      # Chart.template.yaml + registry-config.template.json (HELM_REGISTRY_CONFIG auths entry)
      # no packages/pypi/: the wheel is built entirely in code (line-based text), see pypi-raw.ts's buildWheel
      go/                    # go.template.mod + hello.template.go (rendered into the zip in code) + consumer-go.template.mod/consumer-main.template.go
      ruby/                      # metadata.template.yaml (the hand-built .gem's gzipped gemspec YAML) + lib.template.rb + Gemfile.template
  tests/
    ui/                         # the panel UI suite (Playwright + headless Chromium): smoke.spec.ts (@smoke) and harness.spec.ts, one folder per area from here on -- see "UI suite"
    skeleton/seed.spec.ts       # proves seeding, cleanup and a real auth probe; both tests tagged @smoke
    skeleton/backend-module.spec.ts  # RPS-1495 the panel backend registry: `REPSY_E2E_BACKEND_MODULE` picks an external backend (`fake-panel-backend.ts`, in memory, no server), also for the `panelApi`/`seeder` fixtures; `UnsupportedPanelOperation`
    skeleton/cloud-target.spec.ts    # RPS-1498 the Repsy Cloud target seam: capabilities, expectation overlay, credentials a target cannot seed, known gaps, and the real scenario loop on a fake cloud backend (`fake-cloud-panel-backend.ts`); three of its tests are skipped ON PURPOSE (they are the skip paths)
    skeleton/spec-path.spec.ts       # RPS-1481 where the spec-driven tests find `openapi-spec.yaml` (`REPSY_E2E_OPENAPI_SPEC`): the lookup, a Cloud target skipping without one, an OS target failing (inner runs, `inner-run.ts`)
    skeleton/credential-invalidation-seed.spec.ts  # RPS-1481 the user of a credential-invalidation test comes from `seedUserCredential`: helper against a Cloud-shaped fake, and the real tests against a registry that refuses an ungranted user
    skeleton/known-gaps.spec.ts      # RPS-1510 the known-gap mechanism for specs outside the catalog (`src/known-gaps.ts`): registry rules, test keys, `byTarget`, and an inner run (`known-gap-inner/`) of the fake cloud that proves a gap that still fails is an expected failure, one that stops failing FAILS the run, gaps are per target, `@cloud-skip` skips, and an OS target has none
    skeleton/ui-target.spec.ts       # RPS-1638 the UI seam (`target.ui`): route builders per target, session keys, base-URL chain, the descriptors' routes on both, and `--list` under `cloud-remote` excluding `@cloud-skip`
    skeleton/repo-settings.spec.ts  # RPS-1435 Cargo and Go settings omit `allowOverride` and ignore it on write (the two tests Cloud pins as known gaps; the rest of the settings PUT is `ProtocolRepoControllerIT`)
    maven/
      publish-consume.spec.ts   # registerPublishConsumeLoop(mavenAdapter) + the RPS-1196 real-client test
      validation.spec.ts        # RPS-1716 maven validation edge cases: the artifactId sized to a 255-byte file name, raw deploy-token Bearer auth behavior (the length limits are `MavenPublishLimitsIT`, RPS-2738)
      version-delete.spec.ts    # the panel's version delete for a raw-PUT artifact: with no stored maven-metadata.xml (the generated one drops the version, RPS-1331, RPS-1369), with one, with `<metadata/>`
      pgp-signature.spec.ts     # registered PGP public keys (RPS-1189): verify, reject, isolate, delete; every-signature verification (RPS-1188); key-server lookup off (RPS-1204); toggling every-signature verification recomputes `signed` and verifies stored `.asc` files (RPS-1316, RPS-1323)
      parallel-signed-deploy.spec.ts  # a REAL parallel `mvn deploy:deploy-file` of a signed release to a verify-all repo (RPS-1188), plus the one-thread control
      gpg-signed-deploy.spec.ts  # RPS-1316, tag @gpg: maven-gpg-plugin and Gradle `signing` deploys with a real gpg key to a verify-all repo (signed / unsigned / unregistered key)
      remote-throttle.spec.ts   # sanity check of RemoteAuthBudget/withBackoff429, no server needed
      gradle-groovy.spec.ts     # RPS-133: registerPublishConsumeLoop(gradleAdapter('groovy')) + the Gradle extras, build.gradle
      gradle-kotlin.spec.ts     # RPS-133: the same for the Kotlin DSL, build.gradle.kts
      gradle-plugin-groovy.spec.ts  # RPS-133: the catalog's RELEASE scenarios with a Gradle plugin as the artifact + the plugin extras, Groovy
      gradle-plugin-kotlin.spec.ts  # RPS-133: the same for the Kotlin DSL
      gradle-locking-groovy.spec.ts  # RPS-133: Gradle dependency locking, Groovy
      gradle-locking-kotlin.spec.ts  # RPS-133: the same for the Kotlin DSL
      sbt.spec.ts               # RPS-134: registerPublishConsumeLoop(sbtAdapter) + the sbt extras
      ivy.spec.ts               # RPS-135: registerPublishConsumeLoop(ivyAdapter), a real `ant` with ivy:publish and ivy:retrieve
      ivy-client.spec.ts        # RPS-135: IV1-IV9 real-client tests (files and checksums, mvn <-> Ivy, transitive, dynamic revisions, realm, publishivy, panel dependency line, version delete, the generated maven-metadata.xml read by Maven and Gradle, RPS-1369, an Ivy publish after mvn deploy, RPS-1437)
      plugin-prefix.spec.ts     # RPS-1438, RPS-1457, RPS-1458, RPS-1589: PP1-PP6, real Maven plugins built by `mvn package`, uploaded without a group-level maven-metadata.xml and run by `mvn hello:hi` through the file Repsy generates (and a control, a stored file that wins, a second plugin added to a stored file, and a plugin with its own goalPrefix, POM first or jar first)
      maven-reactor-plugin.spec.ts # RPS-1488: RA1-RA5, real `mvn deploy` of a parent + jar + war reactor (consumed by a second project), a hand-built war and `maven-plugin` packaging (group-level metadata Maven uploads, `mvn hello:hi`)
    npm/
      publish-consume.spec.ts   # registerPublishConsumeLoop(npmAdapter) + a scoped-package real-client test
      registry-rules.spec.ts    # raw-HTTP pin of the invalid-version rule (the override refusal, the revoked Bearer token and the dist.tarball rules are ITs, RPS-2738)
      packument-read.spec.ts    # raw-HTTP read of a gzip-compressed packument (RPS-1359); the other reads are `NpmPackumentReadIT` (RPS-2738)
      unpublish.spec.ts         # real `npm unpublish` (RPS-1289): one version (unscoped/scoped), the only version, a whole package; refused for a read-write deploy token (RPS-1424)
      size-limits.spec.ts       # RPS-1482/RPS-1561 registerSizeLimitSpecs(npmAdapter): a real `npm publish` over NPM_MAX_PUBLISH_SIZE, @limits
      validation.spec.ts        # RPS-1717 npm validation edge cases: package name/version length limits (boundary probes; the 215-character name and the name mismatch are `NpmPublishProtocolIT`), unpublish races (concurrent unpublish invariants), cross-user token revoke (all requests refused after revocation)
    npm-clients/
      npm/publish-consume.spec.ts   # registerPublishConsumeLoop(npmFamilyAdapter(npmClient)): the catalog through the npm-family harness
      pnpm/*.spec.ts            # pnpm: the catalog, `pnpm -r publish` (workspace: rewrite), native-command wire proof, resolution / minimumReleaseAge
      bun/                      # publish-consume.spec.ts (the catalog), config.spec.ts (bunfig/.npmrc, wire), commands.spec.ts (publish, workspaces, info, whoami, audit)
      yarn-berry/*.spec.ts      # the catalog through berry (publish-consume) + berry-only: PnP, hardened mode, settings, `yarn npm` commands, workspaces
      versions.spec.ts          # --version of every installed client == its pin; config renderers read back by pnpm/yarn
      sealed-network.spec.ts    # the network seal: a misconfigured registry fails fast for all five clients
      matrix/*.spec.ts          # lockfile, dist-tags, deprecate, view, registry-endpoints (whoami/ping/search/audit), scoped-routing, tarball-host, abbreviated-metadata, wire
      size-limits.spec.ts       # RPS-1482/RPS-1561 registerSizeLimitSpecs per npm-family publisher (pnpm, yarn classic, yarn berry, bun), @limits
    cargo/
      publish-consume.spec.ts   # registerPublishConsumeLoop(cargoAdapter) + a hyphenated-crate-name real-client test
      registry-rules.spec.ts    # raw-HTTP pins of the duplicate-version/version-validation/config.json/name-normalisation rules, HEAD mirroring GET (RPS-1465)
      install-add.spec.ts       # the commands the panel advertises: `cargo install` of a binary crate (built and run), `cargo add`, `cargo login`/`logout`, `cargo search --limit` (RPS-1486)
      transitive-resolution.spec.ts # leaf -> mid -> root real `cargo generate-lockfile`/`cargo fetch --target`: highest ^1 leaf, a platform-independent Cargo.lock vs. a platform-specific --target fetch (RPS-1721)
    nuget/
      publish-consume.spec.ts   # registerPublishConsumeLoop(nugetAdapter) + api-key-only-push and mixed-case-id real-client tests
      registry-rules.spec.ts    # raw-HTTP pins of the 409/422 override & version-kind rules, service index, X-NuGet-ApiKey (H7), HEAD mirroring GET (RPS-1465)
      transitive-resolution.spec.ts # a real `dotnet restore` of a project that references only A resolves A's nuspec dependencies (ranges, target-framework groups, unlisted, SemVer 2.0.0) from Repsy (RPS-1479)
      client-commands.spec.ts   # `dotnet add package` (the panel snippets), `dotnet nuget delete` (unlist), a real `dotnet pack --include-symbols` round trip and the `.snupkg` push (RPS-1486)
    docker/
      publish-consume.spec.ts   # registerPublishConsumeLoop(dockerAdapter) + D1-D4 real-client tests (OCI family, auth login, by-digest, retag)
      registry-rules.spec.ts    # raw-HTTP pins R1-R16: token dance, blob/manifest rules, override, HEAD-vs-GET, retag, bad config/content-type, sha512 digests, protocol DELETE, R6a (identical re-push under Deny is idempotent), R16 (multi-platform index/child delete semantics)
      image-lifecycle.spec.ts   # crane: the last tag keeps the image (manifest pullable by digest), the last manifest removes it, a new push recreates it (RPS-1288)
      crane-delete.spec.ts      # crane delete: password deletes by tag and by digest, a deploy token is refused, an older crane's insufficient_scope round trip (RPS-1440)
      registry-api.spec.ts      # raw-HTTP pins RA1-RA6 of the Docker registry API: tags/list served with n/last + Link (RA1, RPS-1489), _catalog and referrers (404 no route), the referrers tag-schema fallback, mount= (202 fallback) (RPS-1478)
      skopeo-catalog.spec.ts    # registerPublishConsumeLoop(skopeoAdapter): the whole catalog through skopeo copy (RPS-1478 part B)
      regctl-catalog.spec.ts    # registerPublishConsumeLoop(regctlAdapter): the whole catalog through regctl image copy
      skopeo.spec.ts            # skopeo: copy between two repos, inspect, delete (scope *), multi-arch --all
      regctl.spec.ts            # regctl: manifest get/head, image inspect, copy between repos, tag/manifest delete, sha512, multi-arch
      client-tag-list.spec.ts   # crane ls, skopeo list-tags/inspect, regctl tag ls list the tags (RPS-1489); crane catalog / regctl repo ls still fail on the missing _catalog
      oras.spec.ts              # oras: push/pull/blob/manifest of OCI artifacts, attach + the referrers tag-schema fallback, discover, copy, delete, the OR6 cases for a manifest naming one digest twice (RPS-1490)
    helm/
      publish-consume.spec.ts          # registerPublishConsumeLoop(helmAdapter) + HL1/HL2/HL4/HL5 real-client tests (OCI mode)
      classic-publish-consume.spec.ts  # registerPublishConsumeLoop(helmClassicAdapter) + C1-C3 real-client tests (classic/ChartMuseum mode)
      registry-rules.spec.ts           # raw-HTTP pins R1-R14 for BOTH modes: single-hop Basic auth, blob/manifest rules, override, tags/list, classic upload/delete/index shape
      dependency-resolution.spec.ts    # RPS-1479 real helm dependency update/build of a chart with `dependencies:` against a Repsy repo: Chart.lock + fetched tgz, classic and OCI
    pypi/
      publish-consume.spec.ts   # registerPublishConsumeLoop(pypiAdapter) + a real pip-install and a mixed-case/dotted-name real-client test
      registry-rules.spec.ts    # raw-HTTP pins of the override/version/digest rules, root-index shape, HEAD, 307 redirect, no releases/snapshots rule
      uv-catalog.spec.ts        # RPS-1486 registerPublishConsumeLoop(uvAdapter): the shared catalog with `uv publish` + `uv lock`/`uv sync`
      uv-client.spec.ts         # RPS-1486 U1-U9: uv's upload form, uv.lock hashes, netrc, uv pip --require-hashes, tampered lock, PEP 691 Accept, --check-url, deleted release
    go/
      publish-consume.spec.ts   # registerPublishConsumeLoop(goAdapter) + go-get-build-run, plain-http-creds-refused, dirhash cross-check, mixed-case, wire-trace, .netrc authentication, escape-encoded paths, retract probe, GOSUMDB variations real-client tests (RPS-1720)
      registry-rules.spec.ts    # raw-HTTP pins R1-R16 (auth, upload URL spellings, sha256, immutability, zip validation, @v/list/@latest, sumdb, HEAD, delete+reupload)
    ruby/
      publish-consume.spec.ts   # registerPublishConsumeLoop(rubyAdapter) + gem-install (RPS-1233, fixed)/gem-fetch (RPS-1234, fixed), anonymous-push, yank (RPS-1235, fixed), USER-role-push, bundle-install-e2e real-client tests
      registry-rules.spec.ts    # raw-HTTP pins R1-R16 (auth, override row-first, malformed gem, full yank flow incl. RPS-1238 fixed, specs.4.8.gz gzip framing (RPS-1234, fixed), gemspec.rz (RPS-1233, fixed), HEAD mirrors GET (RPS-1237, fixed; its Content-Type too, RPS-1465), platform gem, RPS-1236 fixed) -- no remaining test.fail() pins
      transitive-resolution.spec.ts # RPS-1479 gem A -> B -> C: real bundle install/--frozen/update and gem install resolve the graph from Repsy's /info; requirement shapes, yank, platform gem
    api/
      port-separation.spec.ts   # RPS-1480 /api/** is not served on the protocol port (404 unknownPath); /v2/ and a Maven path on the api port are the SPA, not the protocol
      forwarded-headers.spec.ts # RPS-1480 X-Forwarded-Proto/Host/Port drive the Docker realm, the Cargo config.json and the PyPI simple links
      cors-csp.spec.ts          # RPS-1480 CSP on the SPA and never on /api or the protocol port; the default (unset APP_ALLOWED_ORIGINS: same-origin only, no CORS header, RPS-1590) CORS of the panel API (the configured-origins half is `CorsAllowedOriginsListIT`); RPS-1514 no CORS on the protocol port, nosniff/Referrer-Policy/XFO, no HSTS over http
```

## Setup

```bash
cd e2e
cp .env.example .env   # fill in REPSY_ADMIN_PASSWORD
pnpm install
pnpm gen:api            # (re)generates src/api/generated from ../repsy-backend's openapi spec
```

## Environment

| Variable                      | Default                                     | Notes                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| ----------------------------- | ------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `REPSY_API_BASE_URL`          | `http://localhost:8080`                     | panel API. Unset, it follows `REPSY_E2E_PORT_OFFSET` (`8080 + offset`); a value set here wins over the offset (see "Parallel stacks")                                                                                                                                                                                                                                                                                                    |
| `REPSY_REPO_BASE_URL`         | `http://localhost:9090`                     | repository/protocol operations. Unset, it follows `REPSY_E2E_PORT_OFFSET` (`9090 + offset`); the stack also prints it in the panel's client snippets                                                                                                                                                                                                                                                                                     |
| `REPSY_ADMIN_USERNAME`        | `admin`                                     |                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| `REPSY_ADMIN_PASSWORD`        | _(none — required)_                         | required on `local`/`ci`/`remote`, read on use on `cloud-*` (the tenant owner's password); must match the target's admin password                                                                                                                                                                                                                                                                                                        |
| `REPSY_TARGET`                | `local`                                     | `local` \| `remote` \| `ci` \| `cloud-remote` \| `cloud-local` — see Targets below                                                                                                                                                                                                                                                                                                                                                       | `remote` \| `ci` — see Targets below |
| `REPSY_E2E_BACKEND_MODULE`    | _(unset — built-in)_                        | module that supplies the panel backend instead of the built-in Repsy OS one: a path the runner can read (absolute, or relative to the working directory), a `file:` URL or a package name; exports `createPanelBackend(baseUrl)`. See "Panel backend" below                                                                                                                                                                              |
| `REPSY_E2E_URL_SCHEME`        | `repo` (`owner-repo` for `cloud-*`)         | `repo` \| `owner-repo`: how a repository is addressed in a protocol URL, see "Repository URLs"                                                                                                                                                                                                                                                                                                                                           |
| `REPSY_E2E_MAX_DEPLOY_TOKENS` | _(unset: the target's own, 1 on `cloud-*`)_ | a positive integer: how many deploy tokens one repo may have. A cloud-local owner on the POPULAR plan allows 2 (`run.sh` sets it); a test that seeds a read-write and a read-only token in one repo skips below 2 (`maxDeployTokensPerRepo`, RPS-2374)                                                                                                                                                                                   |
| `REPSY_E2E_MAX_COLLABORATORS` | _(unset: the target's own, 1 on `cloud-*`)_ | a positive integer: how many collaborators one repo may have (RPS-2410). A cloud-local owner on the POPULAR plan allows 5; the FREE plan of DEV and PROD allows 1, so the test that grants a second collaborator skips there                                                                                                                                                                                                             |
| `REPSY_REPO_OWNER`            | _(unset)_                                   | the `<owner>` of `/<owner>/<repo>/...` URLs; required, and read, only with `REPSY_E2E_URL_SCHEME=owner-repo`                                                                                                                                                                                                                                                                                                                             |
| `REPSY_E2E_RUN_ID`            | random 6-char lowercase id                  | shared by every runner in one `run.sh test`                                                                                                                                                                                                                                                                                                                                                                                              |
| `REPSY_E2E_STACK`             | _(unset — postgres)_                        | `local up\|down` stack profile: unset/anything but `h2` is the postgres profile, `h2` is the embedded-H2 profile; equivalent to `--h2` on the command line. Unread by `run.sh test`, which is identical against either profile — see "Stack profiles" below                                                                                                                                                                              |
| `REPSY_E2E_PROJECT`           | `repsy-e2e`                                 | compose project of the local stack (`local up\|down`, `test`, `sweep`, all of which follow it); also `--project NAME`. "Parallel stacks"                                                                                                                                                                                                                                                                                                 |
| `REPSY_E2E_PORT_OFFSET`       | `0`                                         | added to the stack's host ports 8080 (panel API), 9090 (repo protocols) and 8090 (stub scanner); also `--port-offset N`. "Parallel stacks"                                                                                                                                                                                                                                                                                               |
| `REPSY_E2E_FORCE`             | _(unset)_                                   | `1` lets `local up\|down` take over a project or host port held by a stack started from another checkout (same as `--force`)                                                                                                                                                                                                                                                                                                             |
| `REPSY_UI_BASE_URL`           | _(REPSY_API_BASE_URL)_                      | ui runner only: where the panel SPA is (it is served on the API port 8080, not the protocol port 9090)                                                                                                                                                                                                                                                                                                                                   |
| `REPSY_FRONTEND_BASE_URL`     | _(unset)_                                   | ui project on a `cloud-*` target only: where Repsy Cloud's panel is served (a host other than its API). `REPSY_UI_BASE_URL` wins over it; ignored on an OS target ("The UI seam")                                                                                                                                                                                                                                                        |
| `REPSY_E2E_WORKERS`           | _(unset)_                                   | `run.sh test`: Playwright workers of every runner but `stack` (which stays at 1); the same as `--workers N`, which wins. A positive integer, see "Worker count"                                                                                                                                                                                                                                                                          |
| `REPSY_E2E_SBT_CONCURRENCY`   | `3`                                         | How many sbt runs (sbt 1.x and 2.x clients, publish or consume) may be alive at once across the workers of the maven runner. Six workers running sbt together held about 8 GiB, the limit of a `repsy-md` CI runner, which killed the whole job (exit 137, no test result); three peak near 5 GiB. A positive integer                                                                                                                    |
| `REPSY_UI_WORKERS`            | `4` (compose)                               | ui runner only: Playwright workers (each is a Chromium, ~250-400 MB)                                                                                                                                                                                                                                                                                                                                                                     |
| `REPSY_UI_NO_SANDBOX`         | _(unset — sandbox on)_                      | ui runner only: `1` launches Chromium with `chromiumSandbox: false`, see "UI suite"                                                                                                                                                                                                                                                                                                                                                      |
| `REPSY_E2E_OPT_IN`            | _(unset)_                                   | every runner: comma list of opt-in suites (`throttle`, `scanner`, ...) read by `optedIn()` in `src/stack-overlays.ts`; `run.sh test` adds the name of every stack overlay whose switch is set, see "Stack overlays"                                                                                                                                                                                                                      |
| `REPSY_UI_OPT_IN`             | _(unset)_                                   | ui runner only: the UI suite's older spelling of `REPSY_E2E_OPT_IN`; `optedIn()` reads both, so either works                                                                                                                                                                                                                                                                                                                             |
| `REPSY_E2E_SCANNER`           | _(unset)_                                   | `1` makes `local up\|down` include the stub-scanner overlay (same as `--scanner`) and `test` add `scanner` to `REPSY_E2E_OPT_IN`, see "Scanner stack"                                                                                                                                                                                                                                                                                    |
| `REPSY_E2E_THROTTLE`          | _(unset)_                                   | `1` makes `local up\|down` include the auth-throttle overlay (same as `--throttle`) and `test` add `throttle` to `REPSY_E2E_OPT_IN`, see "Auth-throttle leg"                                                                                                                                                                                                                                                                             |
| `REPSY_E2E_PROBE_BAN`         | _(unset)_                                   | `1` makes `local up\|down` include the strict probe-ban overlay (same as `--probe-ban`) and `test` add `probe-ban` to `REPSY_E2E_OPT_IN`, see "Probe-ban leg"                                                                                                                                                                                                                                                                            |
| `REPSY_E2E_SSO`               | _(unset)_                                   | `1` makes `local up\|down` include the SSO overlay (same as `--sso`: Keycloak beside Repsy) and `test` add `sso` to `REPSY_E2E_OPT_IN`, see "SSO leg"                                                                                                                                                                                                                                                                                    |
| `REPSY_E2E_KEYCLOAK_PORT`     | `8380` + offset                             | Set by `run.sh` from the port offset: the host port of the SSO overlay's Keycloak, the same inside its container; forwarded to every runner, see "SSO leg"                                                                                                                                                                                                                                                                               |
| `REPSY_E2E_LIMITS`            | _(unset)_                                   | `1` makes `local up\|down` include the tiny-upload-limit overlay (same as `--limits`) and `test` add `limits` to `REPSY_E2E_OPT_IN`, see "Size-limit leg"                                                                                                                                                                                                                                                                                |
| `REPSY_E2E_TRIVY`             | _(unset)_                                   | `1` makes `local up\|down` include the real-scanner overlay (same as `--trivy`) and `test` add `trivy` to `REPSY_E2E_OPT_IN`, see "Real scanner stack"                                                                                                                                                                                                                                                                                   |
| `REPSY_E2E_SCANNER_PORT`      | `8090` + offset                             | host port (loopback) the stub scanner's `/control` API is published on; the ui runner reaches it there                                                                                                                                                                                                                                                                                                                                   |
| `REPSY_SCANNER_STUB_URL`      | `http://localhost:8090`                     | ui runner only: where the `@scanner` specs reach that API (follows `REPSY_E2E_SCANNER_PORT`)                                                                                                                                                                                                                                                                                                                                             |
| `REPSY_SCANNER_API_KEY`       | `e2e-scanner-key`                           | the shared secret of the stub scanner and the backend's scanner client                                                                                                                                                                                                                                                                                                                                                                   |
| `REPSY_E2E_STACK_PROJECT`     | `REPSY_E2E_PROJECT`                         | stack runner only: the compose project whose `repsy` container `docker exec` targets (README "Stack runner"); `run.sh` sets it from the project                                                                                                                                                                                                                                                                                          |
| `REPSY_E2E_INSECURE_REGISTRY` | _(unset)_                                   | docker runner's `--insecure` (only needed for a remote plain-HTTP host; `localhost` already works without it); helm runner's `--insecure-skip-tls-verify` (a REMOTE HTTPS target with a bad cert only -- helm's own `--plain-http` is derived from `REPSY_REPO_BASE_URL`'s scheme instead, unconditionally on this harness's own `http://localhost:9090` stack, confirmed live H3: unlike `crane`, Helm has no localhost auto-detection) |

## Targets (`src/target.ts`)

- **local** — a stack this harness starts and owns (`./run.sh local up`); throttle limits can be
  raised freely for negative-auth scenarios.
- **ci** — a pipeline-started stack; same freedoms as `local`. `.github/workflows/e2e-nightly.yml` passes
  `--target ci` (see "CI" below).
- **remote** — an already-running instance the harness does not own or reset. Throttle cannot be
  tuned and nothing global is touched; later steps add a failure budget and a preflight check.
- **cloud-remote**, **cloud-local** (RPS-1498) — Repsy Cloud instead of Repsy OS. Neither is owned or tuned
  by the harness (`ownsStack: false`, `canTuneThrottle: false`: it never starts, restarts or reconfigures
  them, so the specs that assume the OS environment overlays stay off). They differ in who else is on the
  instance (RPS-1510):
  - **cloud-remote** is a deployed environment (DEV): `isRemote: true`. Failed authentications count against
    a shared instance's rate limit, so the loop runs `@negative` scenarios serially on a `RemoteAuthBudget`
    and skips `@local-only` ones.
  - **cloud-local** is a Repsy Cloud stack built next to the harness, with its own database: `isRemote:
false`. Nobody else shares it, so it behaves like `local` for the loop (parallel `@negative` scenarios,
    `@local-only` scenarios run). A spec that cannot run against Repsy Cloud at all is `@cloud-skip`, not
    `@local-only`.

  A cloud run has no built-in panel backend in this repository: its
  backend is a module (`REPSY_E2E_BACKEND_MODULE`, below) supplied by the repository that owns Repsy Cloud.
  `env.ts` needs the OS-only `REPSY_ADMIN_PASSWORD` at import on the OS targets only; on a `cloud-*`
  target it is optional at import (it is the tenant owner's password there, and reading it without a value
  throws), so a consumer can list the tests without any OS variable (RPS-1500, "Consuming the harness from
  another repository" below).
  Everything a cloud target needs from the engine lives in the seam described next. The OS targets are
  unchanged: same tests, same titles, same JUnit names.

### Target capabilities and the target seam (RPS-1498)

`target` (`src/target.ts`) is the capabilities of the run's `REPSY_TARGET`. What differs by product is a
capability, so a spec or the engine asks the capability and never the target's name:

| Capability                               | Repsy OS                              | Repsy Cloud (probed on DEV, RPS-1491)                                 |
| ---------------------------------------- | ------------------------------------- | --------------------------------------------------------------------- |
| `kind`                                   | `os`                                  | `cloud` (for an adapter hook to branch on)                            |
| `urlScheme`                              | `repo` (`/<repo>/...`)                | `owner-repo` (`/<owner>/<repo>/...`, `src/repo-url.ts`)               |
| `supportsUserRole`                       | yes (`USER`/`ADMIN`)                  | no                                                                    |
| `supportsRepoUsers`                      | no                                    | yes (collaborators of a repo)                                         |
| `supportsExpiredTokenSeed`               | yes (short lifetime, then wait)       | no (the FREE plan holds one token per repo)                           |
| `expiredTokenStrategy`                   | `short-ttl-wait`                      | `short-ttl-wait` (short lifetime, then wait); or `unsupported`        |
| `maxDeployTokensPerRepo`                 | unlimited                             | 1 (FREE plan)                                                         |
| `supportsDirectoryListing`               | yes                                   | no (Maven repos list, no other protocol does: one flag, kept off)     |
| `supportsVersionAllowanceSettings(type)` | Maven, NuGet                          | the same                                                              |
| `ui.repoRoute(repo, ...segments)`        | `/<repo>/...`                         | `/<owner>/<repo>/...` (`REPSY_REPO_OWNER`, read when called)          |
| `ui.loginPath`                           | `/`                                   | `/login` (`/` is the landing page, RPS-1997)                          |
| `ui.profilePath`                         | `/profile`                            | `/account`                                                            |
| `ui.settingsPath`                        | `/profile/settings`                   | `/settings`                                                           |
| `ui.accessTokensPath`                    | `/profile/settings`                   | `/settings` (RPS-2003 moves the section there from `/account`)        |
| `ui.hasUsersPage`                        | yes (`/users`)                        | no                                                                    |
| `ui.loginField`                          | `username`                            | `usernameOrEmail`                                                     |
| `ui.sessionStorageKeys`                  | `username`, `token`, `refresh-token`  | the same plus `email`                                                 |
| `ui.frontendBaseUrl()`                   | `REPSY_UI_BASE_URL`, else the API URL | `REPSY_UI_BASE_URL`, else `REPSY_FRONTEND_BASE_URL`, else the API URL |

The Cloud column is what RPS-1491 observed on Repsy Cloud DEV (`docs/cloud-expectations.md` of the repsy-mono
repository): the FREE plan's limits, a future-only expiration date (a 3 s lifetime is accepted, so
`token-expired` is a short lifetime and a wait), owner/repo URLs, collaborators instead of roles.
`supportsDirectoryListing` stays `false`: Maven repos answer a directory `GET` with a listing and no other
protocol does, and the flag is one value for every protocol (a per-protocol answer is the Maven runner story's
decision, RPS-1511). `supportsVersionAllowanceSettings` is the OS set (Maven, NuGet): Repsy Cloud enforces it
for those two, but its panel also ACCEPTS `releases`/`snapshots` for every other type (RPS-1635), which is a
known gap of the target ("Known gaps outside the catalog"), not a capability. Two more values differ per
target and are not in the table: `isRemote` and `ownsStack` ("Targets" above).

The `ui.*` rows are the panel's side of the seam (RPS-1638, "The UI seam" below): what the `ui` project's
page objects and specs ask instead of writing a route, a storage key or a login field themselves. The Cloud
values of those rows are read from the Repsy Cloud frontend, not yet run against it (RPS-1639, RPS-1541).

The engine uses the capabilities and three hooks, so **no cloud-specific outcome ever goes into
`catalog.ts`**:

- **Credentials** (`scenarios/fixtures.ts`). `user-password` and `token-expired` are what differ per
  product, so `materializeCredentialKind` asks the backend (`PanelBackend.seedUserCredential` /
  `seedExpiredTokenCredential`; `OsPanelBackend` seeds a `USER` account and a token with a past
  expiration date). A credential the target cannot seed **skips** the scenario with a reason
  (`test.skip`): from the capabilities alone (`unsupportedCredentialReason`: no user model, or
  `expiredTokenStrategy: 'unsupported'`), before anything is seeded, or because the backend threw
  `UnsupportedPanelOperation` (`tryMaterializeCredentialKind` returns the reason without skipping, for
  a test of the rule). `ownerCredential()` (`clients/raw-http.ts`, alias `adminCredential()`) is the
  credential of the account the harness runs as: `admin` on OS, the tenant owner on Cloud.
- **Expectation overlay** (`PanelBackend.expectByTarget`, `ExpectationOverlay` in `scenarios/types.ts`).
  Outcomes that differ from the catalog's, keyed by scenario id, then by protocol or `*` for all of them:
  `{ 'token-ro': { '*': { publish: 'unauthorized' }, maven: { publish: 'forbidden' } } }`.
  `expectationFor(scenario, protocol, overlay?)` merges, later wins: the catalog's `expect`, the
  scenario's `expectByProtocol[protocol]`, the overlay's `*`, the overlay's protocol entry. The loop and
  the `world` fixture (its "needs a pre-publish" check) read through it. No overlay (every OS run) is
  exactly the old behaviour.
- **Known gaps of a catalog scenario** (`PanelBackend.knownGap(protocol, scenarioId, side)`, `side` is
  `publish` or `consume`). Returns the reason (name the Jira key) when that side of the scenario is a
  known, filed gap of the target. The loop asks BEFORE that side runs and before every `adapter.known*`
  hook, and marks the test `test.fail`. That is a pin, not a skip: **a gap that starts passing fails
  the run** ("Expected to fail, but passed"), so the entry is removed in the same change as the bump
  that fixed it. A spec outside the catalog has its own hook, "Known gaps outside the catalog" below.
  `knownGap`, `knownTestGap` and `expectByTarget` are optional on a backend; absent means none.
- **`@cloud-skip`**: a tag for what does not apply to Repsy Cloud at all ("Tags" below). `tests/stack/**`
  and the OS-only tests of `backend-module.spec.ts` carry it. A catalog scenario carrying it is skipped by the loop, and any test of a spec on this harness's
  `test` is skipped by an auto fixture, on a cloud target, with a reason; a cloud runner can also exclude it
  for whole specs: `--grep-invert @cloud-skip`.
- **Token limits.** `tests/skeleton/seed.spec.ts` seeds `min(3, maxDeployTokensPerRepo)` tokens (in the
  order read-write, read-only, expired) and skips its expired-token round trip on a target that cannot
  seed one or holds fewer than two tokens per repo. The manage matrix (`manage-matrix.ts`) still seeds a
  read-write and a read-only token in one repo: it needs the cloud stories to decide how it fits one token.

`tests/skeleton/cloud-target.spec.ts` proves the seam without a server, with `fake-cloud-panel-backend.ts`
(the in-memory fake of RPS-1495 plus a capabilities object, an overlay, gaps and the two credential
hooks): it runs the REAL `registerPublishConsumeLoop` (with the options `{ scenarios, target }` a spec of
the harness itself may pass) and `world` fixture against a fake protocol adapter. It is also the smallest
worked example of a cloud backend module. Three of its tests are skipped on purpose, because they are the
skip paths.

### Known gaps outside the catalog (RPS-1510)

The catalog's `knownGap` covers only a scenario side. The other specs (`repo-settings`, registry rules, a
protocol's own suite, `image-lifecycle`...) get the same pin through `src/known-gaps.ts`. A known gap is a
difference of ONE target from what a spec pins, already filed as a Jira ticket, that the harness records
instead of hiding. The test is marked `test.fail`, so:

- while the gap exists the test fails inside, and Playwright reports it as an **expected failure** (passed);
- when the gap is closed the test passes, and Playwright **fails** it with "Expected to fail, but passed". That
  is what forces the entry to be deleted in the change that brought the fix (after a bump: RPS-1533). It is a
  pin, never a skip.

Three ways in, all ending in `test.fail(true, "<RPS-nnnn>: <reason>")`, so the report names the ticket:

| Way                                                   | Where the gap is written           | Use it for                                                                                                                   |
| ----------------------------------------------------- | ---------------------------------- | ---------------------------------------------------------------------------------------------------------------------------- |
| `PanelBackend.knownTestGap(key, target)`              | the backend module's registry      | the normal case: Repsy Cloud keeps its gaps in its own repository, so adding or removing one is a Cloud change, not an OS PR |
| `knownGap(key)` fixture                               | the registry, a key the spec picks | a gap of a feature (`skeleton > settings-partial-put`) that no single test title names                                       |
| `knownGapOn(targets, jira, reason)` (`known-gaps.ts`) | the spec itself                    | a spec on the bare `@playwright/test` (no fixtures), or a pin that must live next to the assertion                           |

```ts
// The backend module (Repsy Cloud's harness): a target-scoped registry, validated at load.
import { defineKnownGaps } from 'repsy-e2e/src/known-gaps.js';

const GAPS = defineKnownGaps([
  {
    key: 'skeleton > repo-settings > allowOverride is omitted from the settings and ignored on write (RPS-1435, CARGO)',
    jira: 'RPS-1577',
    reason: 'the settings still show allowOverride',
    targets: ['cloud-remote'], // an entry is per target: a cloud-local stack with the fix is not pinned
  },
]);

class CloudPanelBackend implements PanelBackend {
  knownTestGap(key: string, target: RepsyTarget) {
    return GAPS.lookup(key, target);
  }
}
```

- **The key of a test** is `<project> > <file stem> > <describe titles > test title>` (`testGapKey`), for
  example `skeleton > repo-settings > allowOverride is omitted from the settings and ignored on write (RPS-1435,
CARGO)`. A parameterised test carries its parameter in the title, so each is a key of its own. The match is
  exact. `defineKnownGaps` throws at load on a ticket that is not `RPS-nnn`, an empty reason, no target, or the
  same key twice for one target.
- **The lookup is automatic.** `knownGap` is an `auto` fixture of the `test` of `src/scenarios/fixtures.ts`
  (a spec on the bare `@playwright/test` `test` does not get it and uses `knownGapOn`), so the test's own key
  is looked up before it runs, with no login. The backend is only asked: `OsPanelBackend` has no gaps, so
  **an OS run marks nothing** and its behaviour, titles and JUnit names are unchanged.
- **Gaps are per target.** `targets` lists where the gap is open (`cloud-remote` runs an older build than a
  `cloud-local` stack built from the branch, so one gap can be open on one and closed on the other). An entry
  that names no target of the run does nothing, so it cannot flip a run it does not belong to.
- **`test.fail` marks the whole test.** Assertions after the first failure never run, so a second, unrelated
  defect in the same test hides behind the gap. A difference that is only a different answer (a status, a
  message id) is not a gap: use `byTarget({ default, cloud, 'cloud-local': ... })` (`known-gaps.ts`, the value
  of an assertion per target, the most specific entry wins) in a spec, or the `expectByTarget` overlay in the
  catalog.
- **The rule.** Every gap has a Jira ticket (under RPS-1451 for Repsy Cloud) BEFORE it is pinned. The registry
  is the backlog of Cloud behaviour to re-check after each bump; delete an entry in the same change as the fix.
- **Proved by `tests/skeleton/known-gaps.spec.ts`**, which runs `known-gap-inner/known-gap-cases.inner.ts` as a
  Playwright run of its own under each target against the fake cloud backend, and asserts the report: a gap
  that still fails is an expected failure carrying its ticket; a gap that stopped failing is `unexpected`
  (expected `failed`, ran `passed`: the flip-and-fail); a gap of `cloud-remote` does nothing on `cloud-local`;
  `@cloud-skip` skips on a cloud target; on an OS target nothing is pinned or skipped.

The skeleton project run against Repsy Cloud (RPS-1506 measured 87 passed, 20 skipped, 7 failed) is handled so:

- `@cloud-skip` (OS-only, nothing to pin on Cloud): `backend-module.spec.ts` "without it the built-in Repsy OS
  backend is used" and "an empty value counts as unset" (a Cloud target has no built-in backend). The
  `repo-type-casing.spec.ts` of RPS-1269 was removed (RPS-2738): `RepoCollectionControllerIT` pins the OS
  routes `POST /api/repos` and `GET /api/repos?type=`, which Repsy Cloud does not have; what its own `{TYPE}`
  routes do with a lower-case type is RPS-1636, pinned by the Cloud harness on its own routes.
- Known gaps for the Cloud registry (RPS-1577, Cloud still shows `allowOverride` of Cargo and Go), keys of
  `repo-settings.spec.ts`: `skeleton > repo-settings > allowOverride is omitted from the settings and ignored
on write (RPS-1435, CARGO)` and the same with `GOLANG`.
- `scanner-stub.spec.ts` needs no guard: it starts the stub in its own process on a free port and talks to no
  Repsy at all, so it passes on every target (checked with `REPSY_TARGET=cloud-local`, no stack).

### Tags

| Tag           | Meaning                                                                                                                                                                                                                                                                    |
| ------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `@cloud-skip` | does not apply to Repsy Cloud at all (an OS route, a `USER` role, the OS container). Skipped with a reason on a cloud target by the loop (catalog) and by the `test` fixtures (any spec), and excludable whole: `--grep-invert @cloud-skip`. Say why in a comment above it |
| `@smoke`      | the small, fast subset of a project (`--grep @smoke`): one round trip per protocol, the skeleton's seed and auth probe                                                                                                                                                     |
| `@pr`         | the crucial set of a pull request (RPS-2735, 23 tests, below). Nothing selects it yet; a PR gate will run `--grep '@pr\b'`, never plain `@pr`, which is also a prefix of `@proxy` and `@probe-ban`                                                                         |
| `@negative`   | a scenario that spends failed authentications; on an `isRemote` target it runs serially on the `RemoteAuthBudget`                                                                                                                                                          |
| `@local-only` | needs something only a stack of its own has (two names for the registry); skipped when `isRemote`                                                                                                                                                                          |

#### The `@pr` set (RPS-2735)

`@pr` is a tag of its own, apart from `@smoke` (which keeps driving the H2, TLS, probe-ban, browser, proxy and
Cloud legs). It marks the tests a pull request should run before merge: 23 in the OS harness.

| Project    | Tests | What                                                                                                        |
| ---------- | ----- | ----------------------------------------------------------------------------------------------------------- |
| `skeleton` | 2     | `seed.spec.ts`: the seeder and an expired deploy token                                                      |
| `api`      | 6     | `port-separation.spec.ts`: the panel API and the wire protocols each stay on their own port                 |
| `npm`      | 2     | `npm` real client: `password-admin`, `token-rw`                                                             |
| `pypi`     | 1     | `twine/pip`: `password-admin`                                                                               |
| `docker`   | 1     | `crane`: `password-admin`                                                                                   |
| `ui`       | 7     | login, logout, the sign-in guard, create a Maven repo, delete a repo, a deploy token, the visibility toggle |
| `maven`    | 4     | `mvn`: `password-admin`, `token-rw`; Gradle Kotlin DSL and sbt 1.13: `password-admin`                       |

Choices: sbt 1.13 represents sbt (sbt 2.1 stays nightly); Helm and Cargo are not in the always-on set (`crane`
covers the OCI path, and the path-filtered nightly covers both); `token-rw` is added only for `mvn` and `npm`
(it matches the OS catalog and passes on Cloud for both, `cloud-expectations.md`).

- **Mechanism.** A scenario tag would select that scenario for all 28 adapters, so the set is a field of the
  adapter: `ProtocolAdapter.prScenarios` (the ids of the catalog scenarios it runs on a PR), and the loop
  (`registerScenario` in `scenarios/loop.ts`) adds `@pr` to exactly those tests. An adapter that spreads another one
  (`uvAdapter`, `copyAdapter`) sets `prScenarios: undefined`. The other four are plain `tag: [..., '@pr']` edits.
- **The grep is `@pr\b`.** Playwright greps the title plus its tags, and `@pr` is a prefix of `@proxy` and
  `@probe-ban`: plain `--grep @pr` lists 12 api and 17 ui tests instead of 6 and 7. Quote it for the shell.
- **The count check.** `pnpm check:pr-set` (stackless, seconds) runs `playwright test --list --grep '@pr\b'` per
  project and compares with the numbers pinned in `src/pr-set/check.ts`. It fails when a project lists more or fewer
  (a tag dropped, a spec renamed away) and when the whole set is empty; there is no `--pass-with-no-tests`.
  Changing the set on purpose means changing the pinned numbers and this table in one commit.
- **Cloud.** The same tags apply to Repsy Cloud through the OS submodule. The set avoids the `@cloud-skip` tests
  (`DASH-01` is not in it); check the Cloud `--list` count after the bump.

### The UI seam (`target.ui`, RPS-1638)

The `ui` project (`tests/ui/`, `src/ui/`, "UI suite" below) drives the panel in a browser, and Repsy Cloud has
its own panel: another route for a repository, another one for the account page, no Users page, a login form
that takes a `usernameOrEmail`, an `email` next to the session in `localStorage`, and a frontend host that is
not the API host. `target.ui` (`UiCapabilities` in `src/target.ts`) is where that lives, so the same specs run
against both while what only Repsy OS has is tagged `@cloud-skip`:

- **Routes.** A page object or spec never writes `` `/${repo}` ``: it calls `repoRoute(repo, ...segments)`
  (`src/ui/routes.ts`, the short form of `target.ui.repoRoute`), `profileRoute()` for the account page, `settingsRoute()` for the Settings page and `accessTokensRoute()` for the page that holds the access token section.
  All nine protocol descriptors (`src/ui/pages/protocols/*.ts`), the repo settings page and the shared
  package scenarios do. A route that is the same on both (`/`, `/login`, `/repositories`, `/security`,
  `/not-found`) stays a literal, and so does an assertion that only needs the END of a URL
  (`toHaveURL(new RegExp(`/${repo.name}/x$`))` also matches `/<owner>/<repo>/x`). `repoRoute` reads
  `env.repoOwner` when it is called, never at import ("Import time is not run time" above), and throws on a
  Cloud target when `REPSY_REPO_OWNER` is unset. `urlEndsWith(path)` is the regex for `toHaveURL`.
- **Session.** `seedSession()`, `readStoredSession()`, `setStoredSessionValue()` and `currentUsername()`
  (`src/ui/session.ts`) use `target.ui.sessionStorageKeys`, and `loginSession()` carries the `email` of the
  login answer when a backend returns one (`UiSession.email`). A spec that needs the stored session reads it
  through these (`tests/ui/auth/stored-session.ts` does), not with a literal `localStorage.getItem('token')`.
- **Login form.** `LoginPage` derives its test ids from `loginField` (`login-username` on OS,
  `login-usernameOrEmail` on Cloud: provisional until RPS-1541 fixes the Cloud test ids).
- **Base URL.** `uiBaseUrlFrom(process.env)` (`src/ui/base-url.ts`, no imports so `playwright.config.ts` can
  call it without `REPSY_ADMIN_PASSWORD`) is the one place the chain lives: `REPSY_UI_BASE_URL`, then on a
  Cloud target `REPSY_FRONTEND_BASE_URL` (the name the Cloud e2e package already uses; ignored on OS), then
  `REPSY_API_BASE_URL`, then `http://localhost:8080`.
- **Stub models.** `security-stubs.ts` and `stub-responses.ts` get every model type and enum of the panel API from
  `src/ui/stub-models.ts` (a re-export of the OS generated client), so a consumer whose panel API differs replaces
  that one module and not every stub (H9). `stub-responses.ts` (RPS-1652) is the one way a spec answers a request with a
  body of its own, and it needs `ErrorResponse` and `ResponseType` from that module: "UI suite: route stubs typed
  from the OpenAPI models" below.
- **`@cloud-skip` in `tests/ui/`.** Tagged, each with a one-line reason above it: everything of `users/*`
  and `profile/*`; every test that logs in as a seeded USER (`userPage`, `seededUser`, and the two USER
  scenarios of the shared package template); the OS login form's validation (`AUTH-03`), wrong-credentials
  (`AUTH-02`) and throttle (`AUTH-11`) specs; the dashboard's cards and count rows; the tests that open the
  Users page (`ERR-02`/`ERR-03` on `/users`, the a11y user dialogs, the mobile sidebar's Users link,
  `NET-01` signed in); and the deploy-token specs that seed more than one token or an expired one, which
  the Cloud FREE plan cannot (`maxDeployTokensPerRepo`, `supportsExpiredTokenSeed`). The rest, the portable
  core, is untagged. `seededUser` also skips itself with a reason on a target without `supportsUserRole`, as
  a net under a test somebody forgot to tag. What Repsy Cloud's panel turns out to differ in beyond this
  is found by running the suite against it (RPS-1639), and that story adds the tags.
- **Proof.** `tests/skeleton/ui-target.spec.ts`: the route builder per target, the session keys (a stub
  `window` runs the real init script), the base-URL chain, every descriptor's routes under both
  (`/<owner>` dropped equals the OS route), and a child `playwright test --project ui --list` under
  `REPSY_TARGET=cloud-remote` with no OS variable whose `--grep-invert @cloud-skip` list is exactly the
  untagged tests. On `cloud-remote`, `--list` shows 563 of the 709 `ui` tests without `@cloud-skip` (the OS
  run lists 710, 564 of them untagged: `guards.spec.ts` has no `/users` route to check on Cloud).

### Panel backend (RPS-1495)

Every panel operation the harness makes (login, repositories, settings, deploy tokens, users, the
protocol-specific reads and deletes) goes through the `PanelBackend` interface (`src/api/panel-backend.ts`).
The `Seeder`, the `panelApi`/`seeder` fixtures, `sweep.ts`, `src/ui/*` and the specs are typed against it,
never against a concrete client, so a target that is not Repsy OS (Repsy Cloud) can supply the operations
without touching any of them. The client is `OsPanelBackend` (`src/api/os-panel-backend.ts`), which imports
the generated client (`pnpm gen:api`) lazily, on its first call: a run against another backend needs no
`src/api/generated` at run time (the model types are type-only imports, erased at run time).

`src/api/backend-registry.ts` chooses the backend when one is needed (`createPanelBackend()`):

1. `REPSY_E2E_BACKEND_MODULE`, when set (an empty value counts as unset): a module, imported dynamically,
   that exports `createPanelBackend(baseUrl: string): PanelBackend | Promise<PanelBackend>` (named, or as its
   default export). It is passed through to every runner by `docker-compose.runners.yml`, so the module has
   to be readable inside the runner.
2. Otherwise the built-in backend of `env.target`. `local`, `ci` and `remote` are all Repsy OS instances, so
   that is `OsPanelBackend`.

Playwright re-imports the test files in every worker process, so the backend cannot be registered once from
`playwright.config.ts`: a registration made there would not exist in the workers. The environment variable is
what reaches them, and whoever needs a backend resolves it itself (`fixtures.ts`, `sweep.ts`, and the specs
that log a second user in through `createPanelBackend()` / `loginPanel()`). Never construct `OsPanelBackend`
directly outside the registry.

Things a backend module has to know:

- **`UserSpec`** (`createRepoUser`, `deleteRepoUser`): `{ username, password, role?, permissions? }`. Repsy
  OS has an account `role` (`USER` by default, or `ADMIN`); `permissions` is the fine-grained alternative
  for a backend that has it. `OsPanelBackend` rejects `permissions`. The shape follows RPS-1491 (the Repsy
  Cloud panel probe) and may be refined by it.
- **`UnsupportedPanelOperation(ticket, operation?)`**: an operation the target does not offer throws it, with
  the Jira key that tracks the gap. `fixtures.ts` turns one thrown while a credential is seeded into a skip
  (`isUnsupportedPanelOperation`, see "Target capabilities and the target seam" above); elsewhere it is still
  a failure, a spec pins a gap through `knownGap` instead.
- **Target hooks** (RPS-1498): `seedUserCredential` and `seedExpiredTokenCredential` are required (the two
  credentials that differ per product); `expectByTarget` and `knownGap` are optional. See "Target
  capabilities and the target seam" below.
- **`PanelHttpError`** (`status`, `body`): what a backend throws for an HTTP error status. `OsPanelBackend`
  converts the generated client's `ApiError` into it, so specs match a status (`isPanelHttpStatus`) without
  importing the generated client.
- **`RepoType` and `UserRole`** are declared in `panel-backend.ts` with the generated enums' values. Specs
  use those. The generated models a backend returns (`RepoListInfo`, `UserResponse`, ...) stay type-only
  imports from `src/api/generated`; `src/ui/security-stubs.ts` and the UI specs that stub the OS panel API
  remain typed against the generated models on purpose.

`tests/skeleton/backend-module.spec.ts` proves it without any server: `tests/skeleton/fake-panel-backend.ts`
is an in-memory backend, and the spec points `REPSY_E2E_BACKEND_MODULE` at it and checks the registry, the
`seeder` and `panelApi` fixtures and `UnsupportedPanelOperation`. It is also the smallest worked example of a
backend module.

## Repository URLs (`src/repo-url.ts`, RPS-1492)

Repsy OS serves a repository at `/<repo>/...` (Docker `/v2/<repo>/<image>`). An owner-scoped registry
such as Repsy Cloud serves it at `/<owner>/<repo>/...` (Docker `/v2/<owner>/<repo>/<image>`). No client,
raw probe or spec writes `${env.repoBaseUrl}/${repoName}` itself: every repository URL goes through
`src/repo-url.ts`, so a target only has to say which of the two it is.

- **`target.urlScheme`** (`src/target.ts`): `'repo'` (the default of the OS targets) or `'owner-repo'` (the
  default of `cloud-remote` and `cloud-local`).
  `REPSY_E2E_URL_SCHEME` sets it.
- **`env.repoOwner`** (`src/env.ts`, `REPSY_REPO_OWNER`): the owner segment. Read only with
  `owner-repo`, where an unset owner is an error at the first URL built; ignored with `repo`.
- **`repoPath(name)`**: `name`, or `<owner>/<name>`. For where only the path is wanted: a token scope
  (`repository:<path>/<image>:pull`), `//<host>/<path>/:_authToken=` in an `.npmrc`, a `GOPROXY`, a
  recorded wire path (`/${repoPath(repo.name)}/${pkg}`).
- **`repoUrl(name, rel?)`**: `<repoBaseUrl>/<repoPath(name)>` plus `/<rel>`. `rel` is relative to the
  repository root and has no leading slash. Without `rel` there is no trailing slash
  (`.../r`); with `''` there is one (`.../r/`), which the cargo, npm, PyPI and NuGet registry URLs need.
- **`imageRef(repoName, image, tag)`**: `<host>/<repoPath>/<image>:<tag>` for `docker`, `crane`,
  `skopeo`, `regctl`, `oras`; **`registryHost()`** is the `<host>[:port]` alone (Helm's
  `oci://<host>/<repoPath>[/<chart>]` is built from it).
- **`v2Url(suffix)`** (`/`, `/_catalog`, `/token`: registry-wide, no owner) and
  **`v2RepoUrl(repoName, rel)`** (`/v2/<repoPath>/<image>/manifests/<ref>`).

What stays `env.repoBaseUrl` on purpose: the host, hostname and protocol (`new URL(env.repoBaseUrl)
.host`), URLs the server sends back (`Location`, resolved against it), and the base a client is
pointed at through a recorder or another host name (`RegistryBinding.baseUrl`, the Go TLS shim), to
which the path is appended with `repoPath`. A run-id or repo name never contains the owner: the
`e2e-<runid>-<protocol>-<n>` limit of 25 characters (`src/seed/run-id.ts`) is about the repository
name alone and is unchanged, because the owner lives in the URL, not in any name the harness builds
(package, image, chart and scope names carry the repo name at most, never `<owner>/<repo>`).

Adding a client or a probe: build the URL with `repoUrl`/`repoPath`/`imageRef`/`v2RepoUrl`, and if a
mustache template needs the repository, pass it the rendered URL (or `repoPath(name)`), never the bare
name. `tests/skeleton/repo-url.spec.ts` runs the helpers and a few real call sites (a `gem push`
command, a raw probe, `.npmrc`, `GOPROXY`, the Docker login-token probe) under both schemes, with no stack, and
keeps `src/clients/docker-raw.ts` from building a `/v2` path out of a bare repository name (RPS-1520). The same
goes for `rawMountUpload`'s `from=`: it names the source repository through `repoPath`.

An expired deploy token of a spec outside the scenario catalog comes from `materializeCredentialKind(seeder,
'token-expired', repoName, repoType)` (`PanelBackend.seedExpiredTokenCredential`), never from a past
`expirationDate` given to `seeder.createToken`: Repsy Cloud refuses that date (`400 validationError`) and waits out
a short lifetime instead (`expiredTokenStrategy`). The Docker R2 token matrix does it since RPS-1520.

## Consuming the harness from another repository (RPS-1500)

Repsy Cloud lives in [`repsy-mono`](https://github.com/repsyio/repsy-mono), which contains this repository as
the `repsy/repsy-os` submodule, so the harness is at `repsy/repsy-os/e2e` there. The Cloud e2e package uses
it in place instead of copying it, which is why `e2e/` is a package (`repsy-e2e`, `private`: it is never
published, only consumed from a checkout). The consumer points Playwright at the harness's specs, and the
harness reaches Repsy Cloud through the target seam ("Targets", "Panel backend", "Repository URLs"), not
through a fork of `catalog.ts`.

### What the package exposes

`package.json` has `exports` for `./src/*` and `./tests/*` (and `./package.json`), and `engines`
(`node >=24 <25`, `pnpm >=10`; the runner images pin pnpm 12.5.1):

```ts
import { env } from 'repsy-e2e/src/env.js';
import { target } from 'repsy-e2e/src/target.js';
import { SCENARIOS } from 'repsy-e2e/src/scenarios/catalog.js';
import type { PanelBackend } from 'repsy-e2e/src/api/panel-backend.js';
```

- **Import with the `.js` specifier**, as the harness does itself: `./src/*.js` maps to `./src/*.ts` (and
  `./tests/*.js` to `./tests/*.ts`), which TypeScript (`moduleResolution: bundler`), `tsx` and Playwright's
  loader all follow. A `.ts` specifier works too (`allowImportingTsExtensions`); an extensionless one does not
  (`exports` targets are exact). Any other file (a `.json`) is reachable through the plain `./src/*` and
  `./tests/*` patterns.
- **`moduleResolution: bundler` (and `module: es2022`) is required in the consumer's `tsconfig.json`**: the
  generated client uses extensionless relative imports, which `nodenext` refuses. That is the harness's own
  setting.
- The package is TypeScript source, run by Playwright or `tsx`, never compiled or published: Node does not
  run it on its own.
- Only the harness's own `dependencies` (axios, execa, ajv...) and `devDependencies` are its own business; a
  consumer does not need to declare them, but pnpm has to have installed them (next section).

### Wiring: a pnpm workspace (the supported way)

Put both packages in one workspace, so pnpm installs the harness's dependencies once, next to the
consumer's, and the two share one `@playwright/test`:

```yaml
# repsy/pnpm-workspace.yaml
packages:
  - repsy-cloud/e2e
  - repsy-os/e2e
allowBuilds:
  esbuild: false # as e2e/pnpm-workspace.yaml: a nested workspace file is not read, so repeat it here
```

```jsonc
// repsy/repsy-cloud/e2e/package.json (the consumer must not also be named `repsy-e2e`)
{
  "dependencies": { "repsy-e2e": "workspace:*" },
  "devDependencies": { "@playwright/test": "^1.62.1" },
}
```

```ts
// repsy/repsy-cloud/e2e/playwright.config.ts: a project per harness protocol, no .env needed to list
import { defineConfig } from '@playwright/test';

export default defineConfig({
  grepInvert: /@cloud-skip/,
  projects: ['skeleton', 'maven', 'npm'].map((p) => ({
    name: p,
    testDir: `../../repsy-os/e2e/tests/${p}`,
  })),
});
```

```bash
REPSY_TARGET=cloud-remote pnpm exec playwright test --list   # no REPSY_ADMIN_PASSWORD, no .env
```

Each project's `testDir` is the protocol's own directory, so a project lists what that directory holds. The
OS config's `testMatch` globs (`npm/**/*.spec.ts`) match a little more or less than a directory does: the `npm`
glob also matches `tests/npm-clients/npm/`, which the `npm` project therefore excludes with `testIgnore`
(RPS-2738: the npm client catalog ran three times in the nightly), leaving it to the `npm-clients` project. The
`npm` project lists 102 tests instead of 119, and six `@local-only` tests (`matrix/tarball-host.spec.ts`, one in
`yarn-berry/install-modes.spec.ts`) are only registered on a target that is not `isRemote`, so `npm-clients` lists 233 tests
under `cloud-remote` and 239 under `local` and `cloud-local` (RPS-1510). Every other protocol project lists the same tests as on OS.

**`link:` instead of a workspace.** `pnpm add link:<os>/e2e` only symlinks the directory: it installs
nothing for it, so `pnpm install` has to have been run in the harness's own directory, and the harness then
loads the `@playwright/test` of ITS `node_modules`. A consumer that also installs one (any version, the same
included) has two copies, and Playwright stops with `Requiring @playwright/test second time`. Making the
consumer's copy the harness's is what works: `pnpm add -D link:<os>/e2e/node_modules/@playwright/test`
beside `pnpm add link:<os>/e2e`. Prefer the workspace, which needs neither.

### One Playwright copy

Playwright refuses two copies in one process, so the two packages declare the same range (RPS-1500): this
package `@playwright/test ^1.62.1` (locked at 1.63.0 in `pnpm-lock.yaml`), Repsy Cloud's e2e package `^1.62.1`
(locked at 1.62.1). `package.json` declares it as a `devDependency` (the harness's own install and CI need
it) and as a `peerDependency` (`^1.62.1`), so a consumer supplies the one copy and the harness uses it.
Consumers must keep their `@playwright/test` range compatible with the harness's so that a single copy
resolves (check with `pnpm why -r @playwright/test`), with `overrides` or `pnpm dedupe --check` as the guard.
What was measured before the range was raised (when it was `^1.56.1`), with the pinned pnpm 10 in a scratch
workspace laid out as above:

- One shared lockfile gives one copy: pnpm resolves both importers to the same version (a fresh install: the
  latest, 1.63.0; a lockfile that already holds the consumer at 1.62.1: 1.62.1 for the harness too, because
  it satisfied `^1.56.1`). `pnpm why -r @playwright/test` shows one line each.
- The hazard is a change to ONE importer: bumping the consumer's range to a version the lockfile does not
  hold leaves the harness on the old one, two copies again (`Requiring @playwright/test second time`).
  `pnpm dedupe --check` reports it, `pnpm dedupe` fixes it, and so does an `overrides` entry in the
  workspace's `pnpm-workspace.yaml` (`overrides: { '@playwright/test': 1.63.0 }`), which forces one version
  for every importer and is then the one place to bump.
- The `ui` runner (the only image with a browser) installs Chromium with the Playwright of the LOCKFILE that
  builds it (`ui.Dockerfile`: `playwright install chromium`), so a range edit that does not change the
  locked version changes nothing about the image; a locked version change needs `./run.sh test --protocol ui -b`.
  The Cloud harness has no `ui` runner image of its own yet: its `ui` project (RPS-1639) lists this suite's
  specs (`testDir` `repsy-os/e2e/tests/ui`, `grepInvert: /@cloud-skip/`, "The UI seam" above) and needs
  a Chromium from the Playwright of the lockfile that builds it.
- The runner images install from the harness directory's own `package.json` and `pnpm-lock.yaml`, so they
  carry 1.63.0. A Cloud layer added on top must reuse that copy, not install a second one (RPS-1507).

The decision (RPS-1500): the OS range was raised to `^1.62.1` (Cloud's), a specifier edit in `package.json`
and `pnpm-lock.yaml` only, because the OS lockfile already resolved 1.63.0, so no version, image or browser
changed. Both packages now share a floor, and Dependabot proposes the same versions for both. Pinning Cloud
down to `^1.56.1` was the rejected alternative: nothing forces Cloud below its locked 1.62.1, so it gained
nothing and gave up newer Playwright releases for Cloud's own suites. The consumer's workspace adds
`overrides` (or `pnpm dedupe --check` in CI), so that one Dependabot bump of one importer cannot silently
produce two copies again.

### The environment of a Cloud run

`REPSY_TARGET=cloud-remote` (or `cloud-local`) selects the Cloud capabilities ("Targets"). Loading the
harness needs no variable of the OS stack: `REPSY_ADMIN_PASSWORD` is not read at import on a `cloud-*` target
(it stays the owner's password for `ownerCredential()`, and reading it unset throws, naming the variable),
and `import 'dotenv/config'` reads a `.env` only if the consumer's working directory has one. RUNNING needs
what the run uses: `REPSY_API_BASE_URL`, `REPSY_REPO_BASE_URL`, `REPSY_REPO_OWNER` (the `owner-repo` URL
scheme), the owner's credentials and `REPSY_E2E_BACKEND_MODULE` (the module that supplies the Cloud
`PanelBackend`, "Panel backend").

**Import time is not run time.** Playwright loads every spec to list it, so nothing a spec or a module does
at load may need a credential or an owner: a spec file that says `const admin = adminCredential()` at the top
level breaks `--list` on Cloud, and so does `repoUrl(...)` in a `describe` body. Build such values inside the
test, or behind a function (RPS-1500 moved the ones that did this).

### `@cloud-skip`: excluding whole specs

`@cloud-skip` (RPS-1498) marks what does not apply to Repsy Cloud: the `tests/stack/**` specs, plus any catalog scenario that carries it. Two mechanisms, both by tag:

- **The consumer's config, for whole specs:** `grepInvert: /@cloud-skip/` (config-wide, as above, or on a
  project), or `--grep-invert @cloud-skip` on the command line. The tagged tests are not listed at all
  (`skeleton` goes from 155 to 144 tests under `cloud-remote`, the `ui` project from 709 to 563: its tags are
  in "The UI seam").
- **The scenario loop, for catalog scenarios:** a `@cloud-skip` scenario is skipped with a reason on a
  `cloud-*` target (visible in the report), even without the config. Use the config too when a skipped row is
  noise.

### The generated client

The panel API types come from a generated client (`src/api/generated`, git-ignored, `pnpm gen:api`). Most
of the harness imports it as types only. At run time only `OsPanelBackend` (a Repsy OS run), `src/ui/*` and
`src/upgrade/*` need it, so a Cloud run needs none. `tsc` and the linter do type-check `os-panel-backend.ts`
though: generate the OS client once for them (`pnpm --filter repsy-e2e gen:api`, whose default spec path
resolves inside the submodule).

`gen:api` and `runners/entrypoint.sh` take the spec and the output directory from the environment, so a
runner of another repository generates ITS client (a Cloud backend module imports it from there):

| Variable                 | Default                                                         | Meaning                                                                                                                                                                                                                                                                                                                              |
| ------------------------ | --------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `REPSY_E2E_OPENAPI_SPEC` | `../repsy-backend/src/main/resources/openapi/openapi-spec.yaml` | the spec the client is generated from, and the one the spec-driven tests read (`src/api/spec-ops.ts`, RPS-1481), relative to the harness's working directory (`/app`) or absolute. When set it is the only place looked in. Without a spec on a Cloud target those tests are skipped with the reason; on an OS target it is an error |
| `REPSY_E2E_GEN_OUT`      | `src/api/generated`                                             | where it goes (replaced when out of date), relative to the same directory                                                                                                                                                                                                                                                            |

**Concurrent runners (RPS-1468).** The output directory is in a bind mount that every runner of a checkout
shares, and `run.sh test --protocol a,b`, two terminals or two agents start runners at the same time. The
entrypoint used to `rm -rf` the directory and generate into it, so one runner deleted what another was
writing (the second one failed at that step). Now `runners/entrypoint.sh`:

- skips the generation when `<out>/.stamp` matches: the stamp is the sha256 of the spec, the version of
  `openapi-typescript-codegen` and the generator's arguments, so a changed spec (or generator) regenerates
  and an unchanged one costs a hash;
- otherwise takes `flock` on `<out>.lock`, re-checks the stamp (the runner that held the lock has usually
  just generated it), generates into `<out>.tmp.<pid>` and swaps that into place, so a runner never sees a
  half-written client. Only one of N concurrent runners logs `Generating the API client`.

`pnpm gen:api` is `runners/entrypoint.sh --gen-api --force` (always regenerates, still under the lock). A
consumer that sets `REPSY_E2E_GEN_OUT` gets `<out>.lock` next to its directory: git-ignore it (Repsy OS's
`e2e/.gitignore` has the entries for the default). `tests/skeleton/gen-api-race.spec.ts` starts eight
generations at once (into a missing and into a stale directory) and checks that all succeed, one generates
and nothing is left behind; the entrypoint is baked into the runner image, so a change to it needs `-b`.

### Runner images from another build context

Every runner Dockerfile takes `ARG HARNESS_DIR=.`: the harness's directory inside the build context. Each
`COPY` of the harness's own files (`package.json`, `pnpm-lock.yaml`, `tsconfig.json`, `playwright.config.ts`,
`src`, `tests`, `runners/entrypoint.sh`, and `runners/sbt-warmup` for Maven) is relative to it, so the default
builds exactly what it always did from `e2e/` (`docker-compose.runners.yml`), and a parent directory can
build the same files:

```yaml
# a runners compose file of the consumer, build context = the parent of the submodule
services:
  npm:
    build:
      context: ../../.. # repsy/
      dockerfile: repsy-os/e2e/runners/npm.Dockerfile
      args:
        HARNESS_DIR: repsy-os/e2e
    environment:
      REPSY_TARGET: cloud-remote
      REPSY_E2E_OPENAPI_SPEC: /repsy-cloud-server/src/main/resources/openapi.yaml # a bind mount
      REPSY_E2E_GEN_OUT: src/cloud-generated
```

Things to know: a `.dockerignore` at the context root (not `e2e/.dockerignore`) applies, so ignore
`node_modules` there, or use `<Dockerfile>.dockerignore` next to the Dockerfile; `scanner-stub.Dockerfile` is
OS-only and unchanged; the `stack` and `ui` Dockerfiles take the argument too but only make sense against a
Repsy OS stack; and the image's `pnpm install --frozen-lockfile` uses the harness's lockfile (see "One
Playwright copy").

## Stack profiles (postgres and H2)

`./run.sh local up|down` starts/stops one of two mutually exclusive stack profiles, chosen with
`--h2` (or `REPSY_E2E_STACK=h2`):

- **postgres** (default, `docker-compose.stack.yml`) — `postgres:18` + Repsy.
- **H2** (`docker-compose.stack-h2.yml`) — Repsy alone, backed by the embedded H2 database. No
  `postgres` service at all: a compose _override_ cannot remove a service, and profile-gating
  `postgres` while `repsy` still `depends_on` it makes Compose auto-enable the disabled service
  anyway, so this is a second, standalone compose file instead. Both files share the same
  `name: repsy-e2e` project and the same `8080`/`9090` ports by default, so the two profiles can never
  run at once by construction, and `./run.sh local down` (either flavour) always tears down whichever
  one is actually up. A different project and port offset (next section) moves both.

`./run.sh test` needs **no flag and no code change at all**: a runner only ever sees
`REPSY_API_BASE_URL`/`REPSY_REPO_BASE_URL` (both `localhost`, identical in either profile), so every
spec, adapter and runner image is bit-for-bit unchanged between the two databases. This is
deliberate — see "Scope decision" below.

**Fresh database per `up`**: neither compose file mounts a named volume for `/app/data`. The image
declares `VOLUME /app/data`, so each `repsy` container gets its own anonymous volume; `down` followed
by `up` therefore always starts from an empty database with the 9 default repos freshly seeded,
mirroring the postgres profile's own anonymous `pgdata` volume (confirmed live — see "Verification").

## Parallel stacks (RPS-1422)

The compose files name their project `repsy-e2e` and publish `8080`/`9090`, and the image is built as
`repsy-os-e2e:local`. Two checkouts on one machine (for example two worktrees, each running an agent's
e2e suite) therefore replaced each other's `repsy` container mid-run, and the second build retagged the
image the first stack was about to start. Give each stack its own project and port offset instead:

```bash
export REPSY_E2E_PROJECT=rps-1422 REPSY_E2E_PORT_OFFSET=300   # or --project / --port-offset on each call
./run.sh local up [--h2] [--scanner]   # project rps-1422: panel API :8380, repo protocols :9390, stub scanner :8390
./run.sh test --protocol maven         # reaches that stack: the URLs are derived from the offset
./run.sh sweep --dry-run               # so does sweep
./run.sh local down
```

With both unset nothing changes (project `repsy-e2e`, `8080`/`9090`/`8090`, image tag `local`, runners
project `repsy-e2e-runners`), and so does the nightly workflow, which calls `docker compose` directly.
Otherwise `run.sh` does the following for every subcommand:

- passes `-p <project>` to every `docker compose` call (it overrides the files' `name:`). It does **not**
  use `COMPOSE_PROJECT_NAME`: `run.sh` sources `.env` into its environment, and that variable would also
  rename the runners project and merge it into the stack's, which brings back the "orphans" problem the
  header of `docker-compose.runners.yml` describes.
- exports `REPSY_E2E_API_PORT`, `REPSY_E2E_REPO_PORT` and `REPSY_E2E_SCANNER_PORT` (read by the stack
  files), `REPSY_API_BASE_URL` and `REPSY_REPO_BASE_URL` (what every runner calls, and what the panel's
  client snippets print), `REPSY_E2E_STACK_PROJECT` (the stack runner's target) and
  `REPSY_E2E_IMAGE_TAG` (the project name, so the image is `repsy-os-e2e:<project>` and the stub
  scanner's `repsy-e2e-scanner-stub:<project>`). Only what is not set yet is derived: an explicit
  `REPSY_API_BASE_URL` (a remote target) wins, and with an offset it prints a warning that it does, since
  the usual cause is a leftover line from a copied `.env.example` (which now leaves them commented out).
- runs the runner containers in the compose project `<project>-runners` for a non-default project.
  Their shared Maven/Gradle cache volumes and their images are keyed by that name, so they are private to
  the stack: slower the first time, but a branch that changes a runner Dockerfile cannot swap another
  worktree's runner image. Remove them with
  `docker compose -p <project>-runners -f docker-compose.runners.yml down -v --rmi local` when the stack is retired.
  The runner containers are `run --rm`, so nothing of them is left after a run that ends normally; `local down`
  stops the stack only and leaves those images and cache volumes (that command is how they go). A run that is
  cancelled, or a job that hits its timeout, ends the `docker compose` client but not the container: Playwright
  keeps running in it, on `network_mode: host`, against the ports of whatever stack uses that port offset next.
  The nightly removes the leg's `<project>-runners` containers, images and cache volumes in `Stop the stack`
  (RPS-2534: a changed runner Dockerfile is not shadowed by an image of an earlier run) and every
  `repsy-e2e-*-runners` container when a run starts (RPS-1981); locally, `docker ps -a --filter
label=com.docker.compose.project=<project>-runners` shows them.
- prints a warning when `COMPOSE_PROJECT_NAME` is set (a line of `.env` is sourced into `run.sh`'s
  environment) and the project is still the default: it names neither the stack nor the runners, so the
  default project would be used next to whoever else runs it. Set `REPSY_E2E_PROJECT` (the same name will
  do) and `REPSY_E2E_PORT_OFFSET` instead (RPS-1567).
- validates the values: the project is compose's own rule (`[a-z0-9][a-z0-9_-]*`), the offset a
  non-negative integer with `9090 + offset <= 65535`.

**Worker count (RPS-1567).** `./run.sh test --workers N` (or `REPSY_E2E_WORKERS=N`; the flag wins) gives
every runner `--workers=N`, which Playwright applies over the config, the `ui` runner's `REPSY_UI_WORKERS`
(4) included: a loaded host runs `./run.sh test --protocol ui,maven --workers 2`, and `--workers 1` runs one
test at a time. It has to be a positive integer. The `stack` runner ignores it (its specs restart the one
Repsy container, so it stays at 1 worker, `REPSY_E2E_WORKERS: '1'` in `docker-compose.runners.yml`) and
`run.sh` prints a note when it skips it. Without the flag nothing changes: Playwright's default count per
runner, 4 for `ui`. `sweep` runs no Playwright.

**Splitting a runner by spec file (RPS-1857).** `./run.sh test --grep-invert PATTERN` is Playwright's `--grep-invert`: with the
same PATTERN as `--grep` it selects exactly the tests `--grep` leaves out (the pattern is matched against the title path,
which starts with the project and the spec file), so two legs can share one runner without a gap or an overlap. The nightly
uses it for maven (`wire-maven-kotlin` and `wire-maven-rest`); `--list` shows what a pattern selects.

**The guard.** `local up` refuses when a container of the project is running from another checkout
(the `com.docker.compose.project.working_dir` label differs from this `e2e/` directory), or when a
container of another project holds one of the host ports, and names the other one and the variables to
set. `local down` refuses the first case too. `--force` (or `REPSY_E2E_FORCE=1`) overrides both. A
process outside Docker on one of the ports is not detected: Docker's own "port is already allocated"
error is what you get. Pick an offset of 100 or more per checkout so that the ports do not meet the
default stack or the backend dev server.

Verified live: a stack per project and offset came up next to the default one, `test` and `sweep`
reached each of them, and `down` removed only its own containers.

### H2-1, confirmed live: which `DB_URL` actually boots the image

`repsy-backend/src/main/resources/application.yml` defaults `spring.datasource.url` to
`jdbc:postgresql://localhost:5432/repsy`, **not** H2 — nothing in the root `Dockerfile`/
`entrypoint.sh` overrides it, so H2 is only ever selected by setting `DB_URL` explicitly. Two
variants were run directly against the locally built image (`repsy-os-e2e:local`, from
`./run.sh local up`/`down` against the postgres profile) with `docker run` (no compose, no
postgres container reachable):

- **(a)** the root `README.md`'s own documented default value,
  `DB_URL=jdbc:h2:file:/app/data/repsy;MODE=PostgreSQL;DB_CLOSE_DELAY=-1` —
  **boots cleanly.** Flyway ran all 19 H2 migrations with no error, the app logged
  `repsy started successfully!`, the SPA answered `200` on `/`, `POST /api/auth/login` with the
  configured `ADMIN_INITIAL_PASSWORD` returned a token, and the per-type repository list (then
  `GET /api/repos/{TYPE}/info`, now `GET /api/repos?type={TYPE}`, RPS-1268) for all 9
  `RepoType`s (`MAVEN`, `NPM`, `PYPI`, `DOCKER`, `CARGO`, `GOLANG`, `HELM`, `NUGET`, `RUBY`) each
  returned exactly the one expected default repo.
- **(b)** the same value with `;DATABASE_TO_LOWER=TRUE` appended (matching
  `H2IntegrationTest`'s own in-memory URL) — **also boots cleanly**, same Flyway/login/repos-list
  result. This harness pins **(a)**, the exact value already documented in the root `README.md`'s
  environment table, since it already works and needs no extra flag; `DATABASE_TO_LOWER=TRUE` turned
  out not to be load-bearing for this schema/H2-version combination, contrary to the plan's initial
  suspicion — confirmed live, not assumed.

There was no losing variant to record an error for: both DB_URL values booted the image cleanly.

### H2-2, confirmed live: no `DB_URL` at all does NOT default to H2

The root `README.md`'s "Quick Start" and "Option 1: Docker with H2 (Embedded Database)" sections
both imply (and the former's `docker run` example sets no `DB_URL` at all) that omitting `DB_URL`
gives you embedded H2. Run directly against the locally built image with no `DB_URL` set, the
container instead tries the `application.yml` default and fails immediately:

```
Caused by: org.postgresql.util.PSQLException: Connection to localhost:5432 refused. Check that the
hostname and port are correct and that the postmaster is accepting TCP/IP connections.
```

(Full chain: `FlywayAutoConfiguration` fails to resolve migration locations because it cannot open a
JDBC connection at all — this happens before the app can even seed default repos.) This is exactly
the documentation bug already tracked by
[RPS-1173](https://repsyio.atlassian.net/browse/RPS-1173) ("README says the embedded H2 database is
the default, but application.yml defaults DB_URL to PostgreSQL") — re-confirmed live here with fresh
evidence (commented on that ticket) rather than filed again. **Not fixed here**: this step touches
only `e2e/`, never the backend or its docs. **Fixed by RPS-1173 itself**: the `Dockerfile` now sets
`ENV DB_URL=jdbc:h2:file:/app/data/repsy;MODE=PostgreSQL;DB_CLOSE_DELAY=-1`
(the exact H2-1 (a) value this section already pinned), so the image now boots with embedded H2 when
no `DB_URL` is passed, matching the README. This transcript is kept as the historical record of the
bug, not rewritten.

### Scope decision: `@smoke` everywhere plus one rotating full catalog, not ten full catalogs

RPS-294's own "Out of scope" text keeps a per-database full run out of scope: "The design keeps it a
matter of `run.sh local up && run.sh test` per protocol in a matrix, and an `@smoke` tag already
selects a PR-sized subset." The "passes the full scenario catalog for every protocol" acceptance
criterion is about the default (postgres) stack, not about repeating that catalog per stack profile.
Each protocol suite runs roughly 29-45 tests; a full second pass across all 9 protocols would
roughly double this harness's wall-clock time for a question that is database-agnostic above the JPA
layer. Schema/JPA/dialect divergence between postgres and H2 is already covered on the backend side
by `H2IntegrationTest` and the `H2*IT` suite; what only the e2e H2 profile can show is that the
built image actually boots on H2 and that each protocol's real client completes a round trip against
it — which `@smoke` across every runner, plus one full catalog on H2, demonstrates without doubling the run.
The nightly's `h2-full` leg runs that one catalog every night and rotates it over the protocol runners by
date, so each protocol's whole catalog meets H2 every ten nights ("CI", "What runs"). `@smoke` alone was not
enough: RPS-1385 (a native CTE that broke Docker on H2 while every IT passed) escaped for exactly that reason.
The panel UI suite is the one runner that is cheap enough to run whole on H2 every night (`h2-ui`, RPS-1652,
about 6 minutes on a workstation): H2 is the database of the Docker image's default, and what a self-hoster sees in the
panel (an ordering, a case-insensitive search, a count) is decided by the database as much as by the wire protocols.

### H2-9, confirmed live: the skeleton `@smoke` tag gap

Before this step, no test under `tests/skeleton/` carried an `@smoke` tag, so
`./run.sh test --protocol skeleton --grep '@smoke'` reported "No tests found" and a non-zero exit —
confirmed live. Both tests in `tests/skeleton/seed.spec.ts` (the seed/cleanup test and the
expired-token test) now carry `{ tag: ['@smoke'] }`, the same tag signature every other suite's
dedicated tests already use. `tests/skeleton/repo-settings.spec.ts` (the RPS-1435 Cargo and Go
settings tests) is left untagged: it is not smoke-sized.

## Scenario model

A scenario (`src/scenarios/types.ts`) is data, not a test file: an id, tags, the repo settings it
needs, which credential it uses, and the `Outcome` (`'ok' | 'unauthorized' | 'forbidden' |
'conflict' | 'rejected'`) expected for a publish and a consume attempt. `src/scenarios/catalog.ts`
holds the one shared catalog every protocol draws from; `scenariosFor(catalog, protocol)` filters it
to the scenarios that protocol applies to (a scenario can restrict itself to specific protocols via
its `protocols` field — see `maven-releases-off`/`maven-snapshots-off`, maven-only).

`fixtures.ts`'s `world(scenario, protocol)` fixture turns a scenario into a ready-to-test `World`
(`src/scenarios/world.ts`): a fresh repo with the scenario's settings applied, the credential
materialised through the panel API (expired = past `expirationDate`, revoked = create then revoke,
rotated-old = create, rotate, and deliberately keep the _old_ value, other-repo = a token from a
second seeded repo, user-password = a seeded `USER`-role user, wrong-password = a real username with
a wrong password, anonymous = no credential at all), and, for a scenario whose own credential cannot
publish but is still expected to consume successfully, a package pre-published with the admin
credential first. Everything created is tracked by the `Seeder` and removed in test teardown.

A spec is then a loop over `scenariosFor(SCENARIOS, protocol)` (see
`tests/maven/publish-consume.spec.ts`): for each scenario, seed the `World`, publish with it,
assert the expected `Outcome`, then consume with it and assert that `Outcome` too. On top of the
outcome, every maven scenario checks what a status cannot show: the real `mvn` exit code agrees with
the outcome (a refused deploy fails the client, an accepted one does not); a refused publish left the
repository byte-for-byte as it was (see "Nothing stored" below); and a consumer that succeeded got the
very jar that was deployed (the deploy's own jar, or the pre-published one when the scenario's own
publish was refused). Every deploy packs a fresh random marker into its jar, so two deploys of one
coordinate never share a digest.

### Two coordinates, or one

`World` carries `publishTarget` and `consumeTarget` (both `{ packageName, version }`), not a single
package. For most scenarios they are the same coordinate. A scenario whose own publish is expected to
fail while consume still succeeds pre-publishes (with the admin credential, before the scenario's
`repo` settings are applied) a _separate_ coordinate of the same package, so the scenario's own
(doomed) attempt is a genuine first deploy of a version that does not exist yet: that is what
`maven-releases-off`/`maven-snapshots-off` are about, and it gives their "nothing stored" check a
version that must not exist anywhere afterwards.

A scenario with `reuseCoordinates: true` is about a **redeploy** instead: the pre-publish puts the
very coordinate the scenario's own publish then targets, and `consumeTarget === publishTarget`. These
are `no-override`/`override` (a second write to existing coordinates is exactly what `allowOverride`
gates), the RPS-1174 scenarios `redeploy-snapshots-off`/`redeploy-releases-off`, and
`snapshot-redeploy`/`snapshot-redeploy-no-override`. A scenario's `repo` settings are always applied
_after_ its pre-publish, which runs on a fresh repo's permissive defaults, so "deploy while the kind
was still allowed, switch it off, deploy again" needs no extra field.

Before RPS-1174, Repsy's release/snapshot check skipped a redeploy of an existing version entirely
(only the allow-override check applied), so a scenario had to keep a separate coordinate or its
"publish a prohibited version kind" attempt would silently turn into a redeploy that succeeded. Since
RPS-1174 the `releases`/`snapshots` switches judge a redeploy exactly like a first deploy, and the
`redeploy-*-off` scenarios pin that. RPS-1176 makes the version-level snapshot `maven-metadata.xml`
judged by its own `<version>`, exactly like the artifact files of that directory.

### Scenario outcomes pinned against a running instance

Every `expect` in `catalog.ts` was pinned by probing `./run.sh local up` with `curl`, not assumed
from the plan's table (see that file's header comment for the full detail and reasoning):

| scenario                              | publish (real)           | consume (real)           | plan guessed instead                                             |
| ------------------------------------- | ------------------------ | ------------------------ | ---------------------------------------------------------------- |
| token-ro                              | `401 unauthorized`       | `200 ok`                 | publish: forbidden (403)                                         |
| no-override (2nd publish)             | `403 forbidden`          | `200 ok`                 | publish: conflict (409)                                          |
| maven-releases-off (RELEASE push)     | `403 forbidden`          | `200 ok`                 | publish: "rejected", unspecified status                          |
| maven-snapshots-off (SNAPSHOT push)   | `403 forbidden`          | `200 ok`                 | publish: "rejected", unspecified status                          |
| snapshot-deploy                       | `200 ok`                 | `200 ok`                 | — (not in the plan)                                              |
| snapshot-redeploy                     | `200 ok`                 | `200 ok`                 | — (not in the plan)                                              |
| snapshot-redeploy-no-override         | `200 ok`                 | `200 ok`                 | — (a refusal was the fear, see below)                            |
| redeploy-snapshots-off (RPS-1174)     | `403 forbidden`          | `200 ok`                 | — (not in the plan)                                              |
| redeploy-releases-off (RPS-1174)      | `403 forbidden`          | `200 ok`                 | — (not in the plan)                                              |
| token-rw-any-username (RPS-1716)      | `200 ok`                 | `200 ok`                 | — (not in the plan; maven and npm both, over Basic)              |
| republish-without-keywords (RPS-1717) | `200 ok`                 | `200 ok`                 | — (not in the plan; confirms RPS-1211 stays fixed on a redeploy) |
| everything else                       | matches the plan's table | matches the plan's table | —                                                                |

In short: `ProtocolAuthService.authorizeDeployToken` (a read-only token attempting a write) throws
the same plain `UnAuthorizedException` it throws for "no credentials at all", so `token-ro`'s publish
gets a 401, not a distinct "forbidden" status — Repsy has no separate "authenticated but
insufficient permission" status for a deploy token. Rejecting an override, a release version or a
snapshot version throws `AccessNotAllowedException`, which `ErrorHandler` maps to 403 — not the
plan's 409/"conflict".

### SNAPSHOT and redeploy behaviour, as probed

A real `mvn deploy` PUTs all artifact files first (the POM, the jar, each followed by its
checksums), then all metadata, and stops at the first refusal. A snapshot deploy uploads timestamped
files (`lib-1.0-20260921.101010-1.jar`), the version-level `g/a/1.0-SNAPSHOT/maven-metadata.xml`
(`<version>`, `versioning/snapshot` timestamp and buildNumber, `snapshotVersions`) and the
artifact-level `g/a/maven-metadata.xml` (`<versions>`). Every redeploy writes new timestamped files
with buildNumber + 1 and uploads both metadata files again. The consumer (`dependency:get` of
`X-SNAPSHOT` into a clean local repo) resolves through the version-level metadata to the timestamped
jar; `snapshot-deploy`/`snapshot-redeploy` assert the metadata's buildNumber, the resolved
timestamped file name, that every deploy's own jar is still stored, and that the resolved jar is the
deployed one.

What the server does, per rule (all pinned above or in the Java ITs `MavenVersionTypeRedeployIT`, `MavenLiteralSnapshotRedeployIT`, `MavenArtifactPathIT`, `MavenChecksumRulesIT` and `MavenMetadataUploadIT`; the raw-PUT spec `upload-rules.spec.ts` was removed in RPS-2738):

- **A switched-off kind** (`releases: false` / `snapshots: false`) refuses an upload of that kind
  with `403` (`releaseVersionsAreProhibited` / `snapshotVersionsAreProhibited`) on the first file of
  the deploy, whether the version is new or already exists (RPS-1174). The other kind keeps working.
- **Metadata**: the version-level snapshot `maven-metadata.xml` is judged by its `<version>` (RPS-1176:
  refused under `snapshots: false`, accepted under `releases: false`); the artifact-level file lists
  both kinds and is never judged. A checksum (`.sha1`/`.md5`/`.sha256`/`.sha512`) is judged by the
  file it belongs to (RPS-1183): the layout check (`400 invalidArtifactPath`), the kind switches and
  the override rule apply to it as to that file, so it no longer creates the directory of a version
  whose file is refused. A metadata checksum holds a hash, not XML, so it is judged by its
  directory: `g/a/<X-SNAPSHOT>/maven-metadata.xml.sha1` is a snapshot; the artifact-level and
  group-level ones are not judged. The same holds for the `.asc` signature of a metadata file
  (`maven-metadata.xml.asc`, which no official client writes but Maven Central serves): it is
  stored unparsed, judged only by its directory and not verified (RPS-1185); it used to answer
  `400 malformedMetadataFile`.
- **`allowOverride: false`** refuses re-uploading a file of a release or of a timestamped build that
  already exists (`403 artifactOverrideIsProhibited`) and never judges metadata. A normal SNAPSHOT
  redeploy writes new timestamped files and re-uploads the metadata, so it **succeeds** under
  `allowOverride: false` (`snapshot-redeploy-no-override`: real client exit 0, consumer resolves
  buildNumber 2). A non-unique snapshot (sbt, Ivy: the literal `a-<base>-SNAPSHOT.pom/.jar`, their
  checksums and classifier jars) is not an override either (RPS-1328): the redeploy is accepted,
  under the same scenario, and the consumer resolves the second publish's jar. `snapshots: false`
  still refuses it, like any snapshot. A real client never sends a file of an existing timestamped
  build or of a release twice; that is pinned with raw PUTs in the Java IT `MavenVersionTypeRedeployIT`.
- **A literal `-SNAPSHOT` file of a directory that holds only timestamped builds** (`lib-1.0-SNAPSHOT.jar`
  next to `lib-1.0-20260921.101010-2.jar`) is answered with the file of the newest build, and so are its
  checksums, like Maven repository managers do. sbt 2.x publishes timestamped builds and the version-level
  metadata, sends the POM under the literal name too, and then asks for the literal jar: the `sbt-2.1`
  SNAPSHOT scenarios resolve through that and compare the resolved jar's bytes with the newest build's. A
  stored file always wins and a request no build matches stays a 404.
- **A snapshot-directory file named for another artifact or version** (`lib-2.0-SNAPSHOT.jar`,
  `other-1.0-SNAPSHOT.jar`, `lib-1.0-SNAPSHOTX.jar` in `g/lib/1.0-SNAPSHOT/`) is refused with
  `400 invalidArtifactPath` and stores nothing: the file name must start with the directory's
  artifactId and base version, literal or timestamped (RPS-1184). The GAV parser only checks where
  the `SNAPSHOT` marker sits, so the server compares the rest itself.
- **A POM signature** (`<pom>.asc`) is verified against the stored POM **before** it is stored
  (RPS-1186), so a refusal answers `422 artifactSignatureNotVerified` and changes nothing: the
  `.asc` is not stored, and no file, row, other version or `maven-metadata.xml` of the repo is
  touched (the spec compares the whole repo tree before and after, for a release and for a
  timestamped snapshot that has another version beside it). It used to be stored first and the
  version, the artifact and the group deleted on a refusal (a 500 for a timestamped snapshot with
  other versions). A `.pom.asc` that arrives before its `.pom` answers `404 itemNotFound` and stores
  nothing. By default only a `.pom.asc` is verified and a `.jar.asc` is stored as sent, unless the
  repo turns on `pgpVerifyAllSignaturesEnabled` (RPS-1188, see `pgp-signature.spec.ts`): on such a repo a
  signature that arrives before its file is parked (200, not served) and verified when the file arrives, and a
  real parallel `mvn deploy:deploy-file` of a signed release, with a 4 MB javadoc jar, is pinned in
  `parallel-signed-deploy.spec.ts`. The pin sends an `.asc`
  with no signature packet, which is refused before any key server is asked, so no network and no
  `gpg` are needed; a signature that verifies (or fails against a real key) is covered by
  `MavenPomSignatureIT` on the backend side, and end to end, with a real `gpg` key and the real
  clients (`maven-gpg-plugin`, Gradle's `signing`), by `gpg-signed-deploy.spec.ts` (RPS-1316,
  tag `@gpg`: `./run.sh test --protocol maven --grep @gpg`).
  An `.asc` that is not a signature at all (the two armor lines only, a bad CRC, binary garbage)
  answers the same `422 artifactSignatureNotVerified` and stores nothing, where it used to be a
  `500 errorOccurred` (RPS-1191). A `.pom.asc` of a POM that is stored but has no registered version
  answers `404 artifactVersionNotFound` before anything is stored (RPS-1191); such a POM can no
  longer be uploaded (next point), so that case is pinned by `MavenPomSignatureIT` on the backend
  side, not here.
- **A POM whose `<groupId>` is not its directory's** (`<groupId>org.other</groupId>` at
  `g/a/1.0/a-1.0.pom`, or no `<groupId>` and `<parent><groupId>org.other</groupId>`, or an
  expression such as `${g}`, or the group in another case) is refused with `400 pomGroupIdMismatch`
  and stores nothing (RPS-1193). It used to be stored and answered `200` but never registered: the
  file was served, yet invisible and undeletable in the panel, with no artifact row, version event or
  scan. Only the groupId is compared, case-sensitively like the layout; a POM that declares none
  (and has no parent) is not checked, and the artifactId and version are never compared (a
  `${revision}` version or an sbt cross-versioned artifactId is legitimate). `mvn deploy` derives the
  path from the POM, so it never produces a mismatch.
- A raw PUT must send an explicit `Content-Type`, or the body is consumed as form data and the
  server answers 400 (see the comment in `clients/maven.ts`).

The adapter's raw publish probe (what pins the exact status) is a PUT of the deploy's first file: the
release POM for a RELEASE, a fresh timestamped POM (`a-<base>-<now>-9000nn.pom`, a build number no real
deploy reaches) for a SNAPSHOT. It is not the literal `a-<base>-SNAPSHOT.pom`: `mvn` and Gradle never
send that name. sbt and Ivy do send it, so their adapters' probes do too (`literalSnapshot`, see
"Maven runner"); `allowOverride: false` accepts it (RPS-1328), so their
`snapshot-redeploy-no-override` shares the Maven expectation.

### Nothing stored

After every refused publish the spec compares a fingerprint of the whole repository (every file
found by walking the directory listings from the root, hashed by content, read with the admin
credential whatever the scenario's own credential is) with the one taken right before the publish:
they must be equal, so nothing was stored and nothing was overwritten, metadata included. For a
version that did not exist before, it also asserts `404` on the version directory, its
`maven-metadata.xml`, its POM and jar, and that the artifact-level `maven-metadata.xml` is absent or
does not list the version. The directory listing itself answers `404` for a path with nothing under
it, which is what makes "not stored" a plain status check.

### Adding a scenario

Add an entry to `SCENARIOS` in `catalog.ts` with a unique `id`, the repo settings and credential it
needs, and the pinned `Outcome`s — pin them by probing a running instance the way the header comment
of that file describes, don't guess. Restrict it to specific protocols via `protocols` if it only
makes sense for some (like the maven-only settings scenarios), and set `reuseCoordinates` when the
scenario is about redeploying a coordinate that already exists. It is picked up automatically by every
protocol spec that calls `scenariosFor(SCENARIOS, protocol)`.

### Adding a protocol adapter

The scenario loop itself (`scenarios/loop.ts`'s `registerPublishConsumeLoop`) is protocol-agnostic
as of step 3a (RPS-294): a new protocol implements the `ProtocolAdapter` interface
(`scenarios/adapter.ts`) and hands the loop that one object, instead of copying the loop's
machinery. `clients/maven-adapter.ts`, `clients/npm.ts`'s `npmAdapter`, `clients/cargo.ts`'s
`cargoAdapter`, `clients/nuget.ts`'s `nugetAdapter` and `clients/docker.ts`'s `dockerAdapter` are
five worked examples.

1. `src/clients/<protocol>.ts` (+ a `<protocol>-raw.ts` for its raw-HTTP building blocks, built on
   the shared pieces in `clients/raw-http.ts`, and building every repository URL with `repoUrl`/
   `repoPath` from `src/repo-url.ts`, README.md "Repository URLs"): `publish(world)`/`resolve(world)`/`seedPublish(world)`
   (or that protocol's equivalent verbs), each returning an `AdapterResult`
   (`{ outcome, httpStatus, clientExitCode, command, contentSha256?, resolvedFile? }`, `adapter.ts`),
   derived from a **raw HTTP request with the same credential**, not from the client's exit code
   (see `clients/maven.ts`'s file header: a real client hides the HTTP status behind its own exit
   code).
2. `src/clients/<protocol>-adapter.ts` (or inline in `<protocol>.ts`, as `npm.ts` does): the
   `ProtocolAdapter` object itself -- `protocol`, `client` (name/publishVerb/consumeVerb, used only
   in messages), `packageName`/`version` (coordinate generation), `publish`/`resolve`/`seedPublish`
   (from step 1), `fingerprint`/`expectNothingStored` (a snapshot of "what exists" a refused publish
   must leave untouched, and the assertion that it did), and optionally
   `afterSuccessfulRoundTrip`/`knownConsumeFailure` (a known, already-filed backend bug that only
   affects the consume side -- see `npmAdapter.knownConsumeFailure` and RPS-1205 below). Since RPS-1498
   the `known*` hooks (`knownConsumeFailure`, `knownPublishSideEffect`, `knownClientExitDisagreement`)
   get the target's capabilities as their last argument, so a bug of one product is
   `target.kind === 'cloud' ? '<reason>' : undefined` and needs no second adapter.
   An adapter that belongs to the pull-request set lists the scenarios it runs there in `prScenarios` ("The `@pr`
   set", above); most leave it out.
3. `src/packages/<protocol>/`: mustache templates of a tiny publishable project. A template that needs
   the repository takes the rendered URL, never the bare name ("Repository URLs").
4. `runners/<protocol>.Dockerfile`: the toolchain that protocol's client needs, pinned versions as
   build args. See `runners/maven.Dockerfile`'s header comment for why it repeats
   `runners/base.Dockerfile`'s early layers instead of `FROM`ing it as a separately built image.
5. A service in `docker-compose.runners.yml` (copy the `maven` service: same `x-runner-common`/
   `x-runner-environment` anchors, its own named volume for third-party downloads if the client
   caches those -- npm's does not, since its test packages declare no dependencies).
6. A project in `playwright.config.ts` (`testMatch: '<protocol>/**/*.spec.ts'`).
7. `tests/<protocol>/publish-consume.spec.ts`: `registerPublishConsumeLoop(<protocol>Adapter);` (see
   `tests/npm/publish-consume.spec.ts`), plus any real-client test the catalog-driven loop cannot
   express (a scoped-package round trip, for npm).
8. A panel call your protocol needs that the seeder and the existing specs do not have (a delete or a read
   of the protocol's own panel API) is a method of the `PanelBackend` interface (`src/api/panel-backend.ts`),
   implemented in `OsPanelBackend` (`src/api/os-panel-backend.ts`), never a `fetch` in a spec, and typed
   with the models of `src/api/generated`. Another backend then has to implement it or throw
   `UnsupportedPanelOperation` ("Panel backend" under "Targets"): `tests/skeleton/fake-panel-backend.ts`
   fails to compile until it does, which is the reminder.
9. Restrict any scenario your adapter cannot express (or add one only it needs) via the catalog
   entry's `protocols` field, or override its `expect` for your protocol via `expectByProtocol`
   (`scenarios/types.ts`'s `expectationFor`) when the real, probed status differs from maven's.
10. A difference that belongs to a TARGET, not a protocol (what Repsy Cloud answers differently from Repsy
    OS), never goes into the catalog or the adapter: it is the target backend's `expectByTarget` overlay
    (a different outcome) or `knownGap` (a filed bug: the scenario side is pinned as an expected failure and
    fails the run once it passes), and a scenario that cannot apply at all is tagged `@cloud-skip`. See
    "Target capabilities and the target seam" under "Targets". Adding an adapter therefore needs nothing
    for a cloud target: the loop reads the overlay and the gaps from the backend.

### Manage matrix (RPS-1475)

The publish/consume loop cannot express an operation that changes a registry after the publish, so the
permission of those has its own catalog and runner: `scenarios/manage-catalog.ts` (the model, and the
rule that derives an expectation) and `scenarios/manage-matrix.ts` (`registerManageMatrix(operations)`).
A protocol contributes a `ManageOperation` list from `clients/<protocol>-manage.ts` and one spec,
`tests/<protocol>/manage-matrix.spec.ts`, that registers it (npm: `clients/npm-manage.ts`,
`tests/npm/manage-matrix.spec.ts`). Every operation runs once per credential, in a repo of its own
(private; public for `anonymous`), as `<protocol> manage > <operation> > <credential>` with the tag
`@manage` (and `@negative` for a refused cell, which reserves the remote failed-auth budget like the
loop does):

| Permission                                                    | admin-password                                                              | user-password | token-rw | token-ro | anonymous |
| ------------------------------------------------------------- | --------------------------------------------------------------------------- | ------------- | -------- | -------- | --------- |
| `WRITE` (publishing-level: deprecate, dist-tag, yank, unlist) | ok                                                                          | ok            | ok       | 401      | 401       |
| `MANAGE` (removes stored files: unpublish, package delete)    | ok                                                                          | 401           | 401      | 401      | 401       |
| `NO_ROUTE` (the protocol has no such wire operation)          | the operation's own probed status for every credential, and nothing changes |               |          |          |           |

The permissions are the ones the handlers declare (`getProperties()`), decided in RPS-1424 and
RPS-1317: a deploy token is never granted MANAGE, and an operation that only changes what is advertised
stays WRITE. A cell whose real answer differs from the table lists it in the operation's `expectByCell`
(`{ allowed?, status? }`) with a comment; `refusedStatus` changes the status of a refused cell.

- **An allowed cell** seeds the state with the admin credential, runs the REAL client, requires exit 0
  and hands the fingerprint before and after to the operation's `expectEffect`.
- **A refused cell** requires a non-zero client exit, then replays the wire request the client sends
  as raw HTTP (`probe`) and pins the status (a client hides it behind its exit code), and requires the
  fingerprint (packument, dist-tags, deprecations and every tarball's bytes) to be exactly what it was.
- To add an operation, write `prepare(seeder, repo)` (seed as admin, return `bindPrepared({ run, probe,
fingerprint, expectEffect })`) in the protocol's `clients/<protocol>-manage.ts`; it needs no change
  to the framework. A credential is made with `fixtures.ts`'s `materializeCredentialKind`.
- The existing pins of single cells stay where they are (`tests/npm/unpublish.spec.ts`, the Helm R14
  case, the Ruby, Cargo and crane-delete ones); the matrix adds the other credentials and the
  "nothing changed" half.

npm (25 cells, `./run.sh test --protocol npm --grep "npm manage"`): `unpublish-version` (`npm unpublish
<pkg>@<v>`) and `unpublish-package` (`npm unpublish <pkg> --force`) are MANAGE, `deprecate` (`npm
deprecate`) and `dist-tag-add`/`dist-tag-rm` (`npm dist-tag`) are WRITE. Probed live: a USER account
on unpublish answers 401, not 403; an anonymous caller on a public repo gets 401 on every operation
(the real client, given no credential at all, fails on its own, and the raw replay without an
`Authorization` header is refused with 401); a raw replay as admin of each wire request changes the
package exactly like the client does, so the replays are faithful.

Cargo, NuGet and Ruby (`clients/{cargo,nuget,ruby}-manage.ts`, `tests/<protocol>/manage-matrix.spec.ts`;
`./run.sh test --protocol cargo,nuget,ruby --grep " manage "`) are all WRITE: Cargo `yank`/`unyank`
(`cargo yank [--undo]`) and `owner-add`/`owner-remove` (`cargo owner --add|--remove`, 20 cells), NuGet
`unlist`/`relist` (raw `DELETE`/`POST /v3/package/<id>/<version>`, 10 cells) and `unlist-client` (the
same `DELETE` sent by `dotnet nuget delete`, 5 cells; `dotnet` has no relist command), Ruby `yank`
(`gem yank`, 5 cells). Probed live: the owner calls are accepted and change
nothing (Repsy has no owners below the repository), so their allowed cell asserts an unchanged crate;
a USER password may yank/unlist (RPS-1317); an anonymous caller on a public repo gets 401 everywhere.
`gem yank` exits 0 even when it is refused (RubyGems 4.0 `yank_command.rb` prints the body and never
checks the status), so `ruby-manage.ts` reads the outcome from the server's "Successfully yanked gem"
message instead of the exit code.

Helm and Docker (`clients/{helm,docker}-manage.ts`, `tests/{helm,docker}/manage-matrix.spec.ts`; `./run.sh test --protocol
helm,docker --grep " manage "`, 15 cells). MANAGE: the classic Helm chart
`DELETE /<repo>/api/charts/<chart>/<version>` (raw, no Helm command sends it) and Docker
`delete-manifest`/`delete-tag` (the real `crane delete` by digest and by tag, replayed as the token
dance plus `DELETE` for a refused cell). A USER account gets a Docker token (issuance is not scope- or
role-checked) and then a 401 on the `DELETE` with a Bearer challenge, not a 403 (`insufficient_scope`
only comes for a token asked for less than `delete`, R15); a deploy token likewise; an anonymous caller
never gets past the token endpoint (401, Basic challenge, even on a public repo). `NO_ROUTE` (PyPI wheel, Go module zip, Maven jar, Helm OCI manifest `DELETE /v2/<repo>/<chart>/manifests/<tag>`):
no handler exists, so the router answers a plain 404 `unknownPath` to every credential, admin included, whether the
file exists or not, and the file is still served byte for byte. Since RPS-2738 those cells are the Java IT
`ProtocolPathDeleteIT` (RPS-2739), not e2e cells. Removing those is a panel action.

## Maven runner

`runners/maven.Dockerfile` adds a pinned Eclipse Temurin JDK and Apache Maven (build args
`TEMURIN_VERSION`, the exact release such as `21.0.12.1+1`, with its `TEMURIN_SHA256`, and `MAVEN_VERSION` with
its `MAVEN_SHA512`, RPS-1597; the `stack` runner repeats the four), a pinned Gradle (`GRADLE_VERSION`, with its published
`GRADLE_SHA256`, checked at build time), a pinned sbt (`SBT_VERSION`, `SBT_SHA256`, RPS-134), a pinned
Apache Ant and the Apache Ivy jar (`ANT_VERSION`/`ANT_SHA512`+`ANT_LAUNCHER_SHA512`, `IVY_VERSION`/`IVY_SHA512`, RPS-135) and `gpg`
(Debian's GnuPG 2.2, no key server tooling) to the harness image; `gpg` is only for
`gpg-signed-deploy.spec.ts` (below). `clients/maven.ts` renders
`src/packages/maven/{pom,settings}.template.xml` into a per-invocation isolated work directory
(`clients/exec.ts`) and runs the real `mvn` binary:

- **`publish`**: `mvn -B -ntp deploy -s settings.xml` with a fresh, empty
  `-Dmaven.repo.local` and `-Dmaven.repo.local.tail` pointed at a shared cache (below).
- **`resolve`**: `mvn -B -ntp dependency:get -Dartifact=<g>:<a>:<v>:jar
-DremoteRepositories=repsy::default::<repoUrl>` in a separate, also-fresh `-Dmaven.repo.local` —
  never the one `publish` used. `mvn deploy` also runs `install`, which copies the artifact into
  whatever local repo that invocation used, so reusing one repo between a test's own publish and
  resolve would let resolution succeed from that local copy without ever asking the Repsy server.

Third-party downloads (Maven's own core plugins and their dependencies from Maven Central) are kept
separate from that per-test local repo: `MAVEN_SHARED_REPO_DIR` (a named Docker volume,
`docker-compose.runners.yml`) is passed to every `mvn` invocation as `-Dmaven.repo.local.tail`, a
read-only fallback repo Maven consults before going to Central. A tail repo is never written to by a
fresh download (only read from), so `clients/maven.ts`'s `ensureSharedCacheWarm` primes it once —
guarded by an exclusive-create of a marker file, so it happens at most once per volume, not once per
test or per worker — with a throwaway `mvn package` (compiler/jar/install/deploy plugins) and a
throwaway `dependency:get` (the dependency plugin itself). This harness's own test artifacts never
end up in that shared cache: they always live under the unique `io.repsy.e2e.<runid>` groupId, which
a tail lookup can never already hold.

**Signed deploys with a real `gpg` (`gpg-signed-deploy.spec.ts`, RPS-1316).** `clients/gpg.ts`
generates a passphrase-protected key with `gpg --batch --gen-key` in its own, short `GNUPGHOME` per
test (stopped and deleted afterwards), and the spec registers its exported public key on a repo with
`pgpVerifyAllSignaturesEnabled` (and the key server lookup off) through the panel API.
`clients/maven-signing.ts` then deploys a tiny project with `maven-gpg-plugin` bound to `verify` (six
files, three `.asc`) and, separately, publishes one with Gradle's `maven-publish` + `signing`
(`useGpgCmd()`; the jar, sources, POM and Gradle module metadata, each with an `.asc`). Parallel
workers share nothing but the read-only Maven cache tail: each has its own `GNUPGHOME`, Maven local
repository, and Gradle user home (`--no-daemon`, no daemon outlives a test). Gradle's `maven-publish`,
`signing` and `java-library` plugins ship with the distribution, so a Gradle run needs no network
beyond the Repsy stack. Pinned outcomes, per client: a deploy signed with the registered key ends
`signed`; an unsigned deploy is accepted (every file stored, no `.asc`, not `signed`); a deploy signed
with a key that is not registered fails with a 404 (see `pgp-signature.spec.ts`; on an `.asc`, or on the
file a parked `.asc` belongs to, whichever the client sent second), stores no
signature and leaves the version not `signed` (the files sent before the failure stay).

Because `mvn` hides the HTTP status behind its own exit code, `clients/maven.ts` also does a raw
HTTP PUT (publish) or GET (consume, of the repo root — see that file's comment on why the repo root
rather than the artifact's own resolved path) with the same credential, and derives the `Outcome`
from that raw status, not from `mvn`'s exit code (the spec asserts the two agree). Each `publish` also
packs a fresh random marker resource into the jar and reports the built jar's sha256; `resolve` reports
the sha256 and file name of the jar `dependency:get` left in its clean local repo (for a SNAPSHOT the
timestamped file, not the literal `-SNAPSHOT` copy Maven also writes), so a test can prove the consumer
got the very bytes that were deployed. The fixture's pre-publish runs only the real client (no raw
probe), so a later "repository unchanged" comparison sees exactly what a real deploy stored.

**The Gradle client, in the Groovy and the Kotlin DSL (`gradle-{groovy,kotlin}.spec.ts`, RPS-133).**
Repsy serves Gradle through the Maven protocol, so the same repository, credentials and catalog are
driven by a second real client. `clients/gradle.ts` renders `src/packages/gradle/*.template.gradle`
(Groovy) or `*.template.gradle.kts` (Kotlin) into an isolated work directory and runs the real
`gradle` binary of the maven runner, and `gradleAdapter(dsl)` (`clients/gradle-adapter.ts`) hands it to
the same `registerPublishConsumeLoop` as `mvn`: two more protocol keys, `gradle-groovy` and
`gradle-kotlin`, both creating `RepoType.MAVEN` repos, and the catalog's Maven-repository scenarios
(release/snapshot switches, SNAPSHOT deploys and redeploys) list them next to `maven`
(`MAVEN_CLIENTS` in `catalog.ts`).

- **`publish`**: `gradle --no-daemon publish` of a `java-library` + `maven-publish` project (a marker
  resource, the jar, the sources jar, the POM and the Gradle module metadata). The credential is the
  `repsyUsername`/`repsyPassword` project property, from `ORG_GRADLE_PROJECT_*`; the anonymous
  credential renders no `credentials` block.
- **`resolve`**: a `java-library` consumer that declares only the Repsy repository and the dependency
  line the panel shows (`implementation 'g:a:v'`, `implementation("g:a:v")`); `fetchDependencies`
  copies what was resolved into `build/resolved`. Every run has its own `HOME` and `GRADLE_USER_HOME`,
  so a resolve never finds the artifact in a cache a publish filled.
- Like `mvn`, Gradle hides the HTTP status behind its exit code, so the `Outcome` is the raw probe of
  `clients/maven.ts` (`rawPublishCheck`/`rawConsumeCheck`), and the exit code has to agree with it.
- A resolved SNAPSHOT keeps the name `a-1.0-SNAPSHOT.jar` in Gradle's cache (Maven's is the
  timestamped file), so `expectSnapshotFollowedThroughMetadata` compares the resolved jar's bytes with
  the latest timestamped jar stored, and expects the module metadata (`module`) among the files a
  Gradle publish lists in the version-level `maven-metadata.xml`.
- `scenarios/gradle-extras.ts` adds what the catalog cannot say: the sources jar, POM and module
  metadata a Gradle publish stores (the module metadata's listed jar digest is the stored jar's), and
  the credential coming from `gradle.properties` instead of the environment.

**Repsy as a Gradle plugin repository (`gradle-plugin-{groovy,kotlin}.spec.ts`, RPS-133).** The way a
team uses a private plugin repository: `clients/gradle-plugin.ts` builds a tiny plugin
(`java-gradle-plugin` + `maven-publish`, `src/packages/gradle/plugin/`) and publishes it with
`gradle publish`, which stores the plugin jar and the plugin marker artifact
(`<plugin id>:<plugin id>.gradle.plugin`, a POM depending on the jar) that a `plugins { id ... }`
block resolves through; a consumer build then applies it, from a `settings.gradle[.kts]` whose
`pluginManagement { repositories { maven { ... } } }` names Repsy as the only plugin repository. Naming
one switches Gradle's default, the Gradle Plugin Portal, off, so a plugin can only come from Repsy.
Mirroring the portal itself through a proxy repository (RPS-2977) is not covered.

The plugin jar carries a random marker resource, and the plugin's `e2eMarker` task prints it: the marker
a consumer's build printed proves which published jar it applied, the way the jar digest does for a
library (`contentSha256` is the marker's digest on both sides). The adapters `gradle-plugin-groovy` and
`gradle-plugin-kotlin` run the catalog's RELEASE scenarios with it (authentication and tokens, override,
the releases switch: `MAVEN_RELEASE_CLIENTS` in `catalog.ts`; the SNAPSHOT scenarios stay with the
library adapters). `scenarios/gradle-plugin-extras.ts` adds: the legacy
`resolutionStrategy.eachPlugin { useModule(...) }` route, which needs no marker artifact; a plugin
published without its marker artifact (`plugins { id }` fails with Gradle's "was not found", the legacy
route still applies the same jar); and a plugin id Repsy does not have, whose search names Repsy and
never `plugins.gradle.org`. The shared Gradle home is also primed with a plugin build (compiling the
plugin class generates the Gradle API jar), and its ready marker is versioned (`WARM_VERSION`) so a
volume primed by an older harness is primed again.

**Dependency locking (`gradle-locking-{groovy,kotlin}.spec.ts`, RPS-133).** Locking pins what a dynamic
version (`1.+`) resolved to in `gradle.lockfile`, so it also checks that Repsy keeps the artifact-level
`maven-metadata.xml` right after every Gradle publish and every version delete: a dynamic version is
resolved through it. Unlike `resolve`, which starts every build from nothing, locking is about what
survives between builds, so `clients/gradle-consumer.ts`'s `GradleConsumer` keeps one project
directory and one `GRADLE_USER_HOME` for a whole test (and, because that home caches what it
resolved, a test that has to see the repository as it is now creates a second consumer). The tests
(`scenarios/gradle-locking.ts`) pin: `--write-locks` pins the newest version and a newer publish does
not move it (a control build without locking does see it), until `--update-locks` (with
`--refresh-dependencies`: the home caches a dynamic version's metadata for 24 hours) moves it; an
artifact outside the lockfile fails a locked build, and STRICT mode fails a build with no lock state;
and a locked version deleted through the panel API fails a fresh build until the lock is updated.
Dependency verification (`verification-metadata.xml`) is not covered.

A cold Gradle home costs tens of seconds of CPU per build (native libraries, the generated Gradle API
and Kotlin DSL jars, the plugin accessors), which a dozen parallel workers turn into timeouts. Like
Maven's shared cache tail, `clients/gradle.ts` therefore primes one Gradle user home per volume
(`GRADLE_SHARED_HOME_DIR`, the named volume `gradle_home_shared`; `gradle help` on both DSLs'
templates, guarded by a lock file and a ready marker so one worker warms and the rest wait) and copies
it into each run's own `GRADLE_USER_HOME`. The warm-up resolves nothing, so no run can find a Repsy
artifact there, and nothing a run writes reaches the shared copy. Both specs still raise the per-test
timeout to 6 minutes, for a machine that is busy with something else.

**The sbt client (`sbt.spec.ts`, RPS-134).** A third real client of the same Maven repository, with a
wire behaviour of its own. `clients/sbt.ts` renders `src/packages/sbt/*.template.*` (a tiny Scala
project) into an isolated work directory and runs the real `sbt` launcher; `sbtAdapter`
(`clients/sbt-adapter.ts`) hands it to the same `registerPublishConsumeLoop`: one more protocol key,
`sbt`, creating `RepoType.MAVEN` repos, and the catalog's Maven-repository scenarios (`MAVEN_CLIENTS`)
run for it. sbt 1.x only; sbt 2.x rewrote its SNAPSHOT publishing and is RPS-1327. What sbt does, seen
on the wire (a fake server logging every request, then this suite):

- The artifactId carries the Scala binary version, `lib_2.13` or `lib_3`, so the adapter's
  `packageName` is the artifactId sbt publishes (`sbt-<scenario>_2.13`) and every helper that builds a
  path from the world's coordinates (`repoTree`, `expectNothingStored`, the probes) points at the real
  files. The build's `name` is that without the suffix.
- Every file is followed by a `.sha1` and a `.md5`: the POM first, then the jar, then (when the project
  publishes them) the sources and Scaladoc jars. All PUTs are `Content-Type: application/octet-stream`.
  The templates switch the sources and Scaladoc jars off (a Scaladoc run is a compile); the file-set test
  switches them on.
- sbt sends NO `maven-metadata.xml`, at either level. A SNAPSHOT is published NON-uniquely, under the
  literal names `lib_2.13-1.0-SNAPSHOT.pom/.jar`, with no timestamps. Coursier resolves it through the
  literal name. So `sbt` is in `snapshot-deploy`/`snapshot-redeploy`, and `afterSuccessfulRoundTrip`
  (`clients/sbt-checks.ts`) asserts the literal jar is the resolved one and that no version-level
  metadata exists (Repsy never generates that one), instead of Maven's metadata walk. The
  artifact-level file is not stored either, but Repsy answers it from the registered versions (RPS-1369),
  which is what `latest.release` reads.
- The first request of a publish is answered 401 with Repsy's `WWW-Authenticate: Basic realm="Repsy"`
  (every Basic challenge of every protocol, npm and Go included, uses the one short realm `Repsy`,
  since RPS-1372; only Docker's Bearer challenge names its token URL as realm; a build written for the
  longer realms of earlier versions has to change it), and sbt then sends the credential: its
  `Credentials(realm, host, user, password)` has to name that realm and the repository's host. Coursier (the resolver) sends it the same way.
- Like `mvn`, sbt hides the HTTP status behind its exit code, so the `Outcome` is the raw probe of
  `clients/maven.ts`, with sbt's exit code as evidence; the probe sends the LITERAL `-SNAPSHOT` POM
  (`rawPublishCheck`'s `literalSnapshot`), which is the file sbt itself sends.

The build sets `publishConfiguration.overwrite` to `true`, so the server's own `allowOverride` rule
decides a redeploy (sbt's own default is `true` for a SNAPSHOT and `false` for a release; the
defaults test in `scenarios/sbt-extras.ts` covers it: sbt asks with a `HEAD` whether the file exists,
and Repsy answers 404 for a missing one and 200 for a stored one, RPS-1368). The consumer declares
only the Repsy repository, with `autoScalaLibrary` and `managedScalaInstance` off, so it needs
nothing else from the network and cannot find the library anywhere but Repsy.

Provisioning: sbt's launcher and cache are big and slow to fetch, so the image primes them once at
build time (`runners/sbt-warmup`, `+update +compile +package +makePom` for Scala 2.13.18 and 3.3.8):
the launcher's boot directory and Coursier's cache live in `/opt/sbt-cache`. Each run gets its own
`HOME`, `user.home`, Ivy home, global base and temp directory, and shares only the boot directory
(read for the sbt jars) and, for a publish, the Coursier cache (read for the Scala library and
compiler); a resolve gets an empty Coursier cache of its own. Neither holds a test artifact: every test
publishes to a repository of its own. Keep `SBT_VERSION`, `SCALA_213` and `SCALA_3` in `clients/sbt.ts`
equal to `maven.Dockerfile` and `runners/sbt-warmup`. sbt's boot socket is a unix domain socket in
`<tmp>/.sbt/`, whose path must stay under about 100 characters, which is why the temp directory is a
short `mkdtemp` and not under the work directory (the longest scenario id would overflow it). Every run
also passes `-J-XX:+UseSerialGC -J-XX:TieredStopAtLevel=1`: a run lives for seconds, and on this
project's templates the two flags took a publish from 35-45 s to about 15 s of CPU time, which is what
a dozen parallel workers on a busy machine run out of first (the suite then takes about 4 minutes).

`scenarios/sbt-extras.ts` adds what the catalog cannot say: the exact file set of a publish and its
checksums, `+publish` for Scala 2.13 and 3 (two artifacts, and a Scala 3 build resolves the `_3` one),
the credential coming from `~/.sbt/.credentials`, what the panel shows of an sbt publish, and a dynamic
revision (`latest.release`) resolving an sbt-published library through the artifact-level
`maven-metadata.xml` Repsy generates (RPS-1369; it was a `test.fail` pin until that landed). No
`test.fail` pin is left in this suite.

Not covered: `publishSigned` (sbt-pgp, RPS-1316 covers signing with `mvn`
and Gradle), `sbtPlugin := true` publishing, `publishLocal`, sbt 2.x (RPS-1327).

**The Apache Ivy client (`ivy.spec.ts`, `ivy-client.spec.ts`, RPS-135).** A fourth real client of the same
Maven repository: Apache Ant 1.10.15 with the Apache Ivy 2.5.3 jar (`ivy:makepom`, `ivy:publish`,
`ivy:resolve`, `ivy:retrieve`), both downloaded from Maven Central at image build time (Ant as ant.jar + ant-launcher.jar behind a bin/ant wrapper, Ivy as its jar; archive.apache.org is unreachable from the CI runner host, RPS-2530) and checked
against their published SHA-512 (2.5.3 is the last 2.5.x; the Ivy jar is the plain one, without Apache
HttpClient, so Ivy talks HTTP through its JDK URL handler, as an Ivy dropped into `ANT_HOME/lib` does).
`clients/ivy.ts` renders `src/packages/ivy/*.template.xml` (an `ivysettings.xml`, the module's `ivy.xml`,
a `build.xml` with a `publish` and a `retrieve` target, and the consumer's `ivy.xml`) into an isolated
work directory and runs `ant -noinput -lib /opt/ivy/ivy.jar <target>`; `ivyAdapter`
(`clients/ivy-adapter.ts`) hands it to the same `registerPublishConsumeLoop`: one more protocol key,
`ivy`, creating `RepoType.MAVEN` repos, and the catalog's Maven-repository scenarios (`MAVEN_CLIENTS`)
run for it. Keep `ANT_VERSION` and `IVY_VERSION` in `clients/ivy.ts` equal to `maven.Dockerfile` (a
test compares them with what the image runs). Every run has its own `HOME`, Ivy user directory and
cache, and the one resolver is Repsy's (no default or public chain), so nothing reaches Maven Central
and a resolve never finds what a publish fetched. The credential is only written into the run's
`ivysettings.xml`, never argv. The build sets `overwrite="true"` by default (the README's snippet
leaves Ivy's own default, `false`, which IV7 covers), so the server's own `allowOverride` rule
decides a redeploy, and, like `mvn`, Gradle and sbt, Ivy hides the HTTP status behind its exit code, so the `Outcome` is the raw probe of `clients/maven.ts` (with the LITERAL
`-SNAPSHOT` POM, which is the file Ivy sends), with Ant's exit code as evidence. The setup is the one
the README and the panel's Maven configuration dialog document (RPS-1332): an `ibiblio` resolver with
`m2compatible="true"`, `<credentials realm="Repsy">`, the POM `ivy:makepom` writes
listed next to the jar in `<publications>`, and `ivy:publish` with `publishivy="false"`. What Ivy does,
seen on the wire and confirmed live (Ant 1.10.15, Ivy 2.5.3):

- Repsy is a Maven repository, so only the Maven layout works: Ivy's own layout (`ivy-[revision].xml`,
  an `ivys/` directory) is `400 invalidArtifactPath`. A publish needs its POM: Repsy registers a
  version (and shows it in the panel) only when the POM is uploaded.
- Credentials: Ivy matches a `<credentials>` entry by host (no port) and by the realm of the server's
  challenge. With `realm="Repsy"` (the realm of every Repsy repository, RPS-1372) the credential is sent (a deploy
  token works with an empty username too); an entry with no realm, or another one, is never sent, so the very first PUT
  is answered 401 ("was refused by the server") and nothing is stored.
- The jar is sent first, then the POM, each followed by its `.sha1` and `.md5` (Ivy computes them:
  `ivy.checksums`): jar, jar.sha1, jar.md5, pom, pom.sha1, pom.md5, every one a PUT with
  `Content-Type: application/octet-stream` (seen on a fake server logging the requests). Nothing else
  is sent: no `maven-metadata.xml` at either level and, with `publishivy="false"`, no ivy file. A
  refused first file (every refusal of the catalog) stops the build and stores nothing.
- A SNAPSHOT is published NON-uniquely, under the literal names `a-1.0-SNAPSHOT.jar/.pom`, and a redeploy
  replaces them in place, so `ivy` is in `snapshot-deploy`/`snapshot-redeploy`, and
  `afterSuccessfulRoundTrip` asserts the literal jar is the resolved one (`expectLiteralSnapshotStored`,
  shared with sbt) and that the stored jar, POM and checksums are what Ivy built (`clients/ivy-checks.ts`).
  The same file names are why `allowOverride: false` had to leave a non-unique snapshot alone for
  `snapshot-redeploy-no-override` to hold for Ivy (RPS-1328).
- Dynamic revisions work through the generated `maven-metadata.xml` (RPS-1369): Ivy looks for the
  artifact's `maven-metadata.xml` first and only reads the HTML listing of the artifact directory when
  there is none; Ivy stores none, so Repsy answers it from the registered versions. With 1.0, 1.1, 1.2,
  1.10 and 2.0-SNAPSHOT published, `1.+` and `latest.release` resolve 1.10 (numeric order, a SNAPSHOT is
  not a release), `latest.integration` resolves 2.0-SNAPSHOT (through its literal file name: the
  version-level metadata is not generated) and `[1.0,1.2)` resolves 1.1. Before RPS-1369 no other client
  of this repository could resolve a dynamic revision of such an artifact; Maven's `LATEST`, `RELEASE`
  and version ranges and Gradle's `1.+` do now (IV9).
- Resolving reads the POM. A bare `<dependency org name rev/>` has a default configuration mapping that
  also looks for the `sources` and `javadoc` artifacts, which do not exist. Ivy locates an artifact with
  a HEAD: while Repsy answered 200 for any path it then failed with "FAILED DOWNLOADS"; since it answers
  404 (RPS-1368) Ivy skips them and the bare line resolves too. The panel's version page still shows the
  line with `conf="default->default"` (RPS-1395), which asks for the jar only: `ivy-client.spec.ts`
  retrieves with that line exactly as the panel shows it (`dependencyLine`) and with the bare one
  (`retrieve` copies to `lib/`).
- `ivy:makepom` writes the module's dependencies as optional unless it is given
  `<mapping conf="default" scope="compile"/>`; only a mapped dependency is resolved transitively.
- `publishivy="true"` (Ivy's default) makes Ivy also send its own ivy file, as `ivy-<revision>.xml`
  after the jar and the POM: Repsy answers `400 invalidArtifactPath`, the build fails, and the jar and
  the POM stay stored and registered. (The first version of the README and the panel's dialog said the
  ivy file went "onto the POM path"; corrected with this suite, RPS-1332.)
- `overwrite="false"` (`ivy:publish`'s default) makes Ivy send a HEAD first and refuse when it is
  answered 200. Repsy answers a HEAD like the GET of the same path (404 for a missing file, RPS-1368),
  so the default publishes a release once and then refuses to replace it with "destination file exists
  and overwrite == false"; `overwrite="true"` is only needed to publish a SNAPSHOT again.
- Version deletes: the panel's delete of one of two Ivy-published versions removes that version and
  keeps the other although Ivy sends no artifact-level `maven-metadata.xml` (RPS-1331, fixed; it used to
  answer 404 after the files were gone and leave the database row).

Repsy stores the `maven-metadata.xml` a client uploads and writes none of its own, and Ivy uploads none, so
an artifact published by Ivy has no stored `<versions>` list. Since RPS-1369 Repsy answers a `GET` or
`HEAD` of the artifact-level `maven-metadata.xml` (and its `.md5`, `.sha1`, `.sha256` and `.sha512`)
from the registered versions when nothing is stored there; a stored file is served as it is, and nothing
is generated for a `.asc` or for the version-level file of a SNAPSHOT. If another client deployed a
`maven-metadata.xml` first, that stored file would not list the versions Ivy adds afterwards, so when a
POM registers a version the stored file lacks Repsy adds it to the file (RPS-1437, IV9: the other order
too, a `mvn deploy` after Ivy finds the generated list, merges its own version into it and stores the
result).

`ivy-client.spec.ts` adds what the catalog cannot say: a deploy token's publish and resolve with the
exact file set (IV1, `@smoke`), Ivy resolving what `mvn deploy` published (a release and a SNAPSHOT
through its timestamped files, IV2) and `mvn dependency:get` resolving what Ivy published (IV3), a
dependency through the POM, an optional one and `transitive="false"` (IV4), the dynamic revisions
above (IV5), an unknown module (IV6), the first-configuration pitfalls above (IV8: no realm, another
realm, `publishivy="true"`, the dependency line with and without its `conf`) and the generated
`maven-metadata.xml` read by other clients (IV9: Maven `LATEST`, `RELEASE` and `[1.0,1.10)` through
`dependency:get`, which accepts a range in `-Dartifact`, Gradle `1.+`, and the artifact-level file a
`mvn deploy` after Ivy stores with all the versions, and an Ivy publish after a `mvn deploy` that puts
its version into the file Maven stored, with its checksum rewritten, RPS-1437). No `test.fail` pin is
left in this suite.

### Maven plugin prefix (`plugin-prefix.spec.ts`, RPS-1438, RPS-1457, RPS-1458, RPS-1589)

`mvn hello:hi` (with the plugin's group in `pluginGroups`) finds a plugin by its prefix in the
group-level `<group path>/maven-metadata.xml`. `mvn deploy` uploads that file for a plugin, but Gradle's
`maven-publish`, sbt, Ivy and a raw `PUT` send only the jar and the POM, and Maven then failed with
"No plugin found for prefix" against a repo that holds the plugin. Repsy answers the file (and its four
checksums) from the plugins it has registered when none is stored, with the plugin's own `goalPrefix`
(read from `META-INF/maven/plugin.xml` in its jar when the jar is stored before the POM) or else the
prefix `maven-plugin-plugin` derives from the artifactId. The spec builds a one-goal plugin once per
worker with the real `mvn package` (`clients/maven-plugin.ts`; `maven-plugin-plugin` and the plugin API come from Central, like the other
Maven builds), uploads its jar and POM by hand, and runs the real `mvn` in a clean local repository:

- **PP1** (`@smoke`): the goal runs; the file lists the plugin, its four checksums are those of the file,
  a `HEAD` has the length of the `GET`, `.asc` is a `404`, and no request stored anything or listed the
  file in the directory.
- **PP2**: the control, a repo with no plugin: the same command fails with the same message and the file
  is a `404`.
- **PP3**: a group-level file a client stored is served as it is and used by Maven, and its checksum is a
  `404` until one is stored.
- **PP4** (RPS-1457): a second plugin (`bye-maven-plugin`, built like the first) is published by hand
  after a group-level file that lists only the first was stored (what `mvn deploy` of it leaves): Repsy
  appends the second plugin's entry to that file, keeps the stored one, rewrites the stored `.sha1` (no
  `.sha256` is created), and the real `mvn bye:hi` finds the plugin, while `mvn hello:hi` still runs.
- **PP5** (RPS-1458): a plugin built with its own `<goalPrefix>` (`tool-maven-plugin`, prefix `tl`) is
  published by hand, jar first and then the POM (Gradle's order), with no group-level file: the file
  Repsy answers lists `<prefix>tl</prefix>`, the real `mvn tl:hi` runs the goal and `mvn tool:hi` (the
  prefix derived from the artifactId) fails with "No plugin found for prefix 'tool'".
- **PP6** (RPS-1589): the same plugin published by hand POM first and then the jar (the order of `mvn deploy`):
  the POM registers the prefix derived from the artifactId, the jar's `plugin.xml` corrects it, so the file lists
  `<prefix>tl</prefix>` once and no `tool`, `mvn tl:hi` runs and `mvn tool:hi` fails as in PP5.

The version-level `maven-metadata.xml` of a SNAPSHOT is not generated (RPS-1438, decided): no client
publishes timestamped SNAPSHOT files without it (Maven and Gradle send it, sbt and Ivy send the literal
`-SNAPSHOT` names, which resolve without it), so the `404` pinned in `ivy-client.spec.ts` stays.

Not covered: an Ivy-native (non-Maven) layout, which Repsy cannot serve (a descriptor named
`<artifact>-<revision>.ivy` is a valid Maven file name and is stored, but nothing registers it), the
Ivy command line (`java -jar ivy.jar`, which always publishes its ivy file), Ivy with Apache HttpClient
on the classpath, Ivy 2.6, and Gradle's or sbt's Ivy publishers (RPS-133 and RPS-134 drive those
clients).

```bash
./run.sh test --protocol maven
```

### Maven reactor, war and plugin deploys (`maven-reactor-plugin.spec.ts`, RPS-1488)

The other specs deploy a source-free jar or upload files by hand; this one runs the real `mvn deploy`
of the other packagings (`clients/maven-reactor.ts`, templates `pom.{parent,module,war,consumer}.template.xml`
and `web.template.xml`; recovered from the step-5 branch, ported from repsy-cloud's `multi_module` and `war`
cases). Every credential is a fresh read-write deploy token; every `mvn` has a fresh local repository and the
shared read-only tail. `-ntp` hides Maven's "Uploaded to" lines, so a deploy is proven by the repo's own tree.

- **RA1** (`@smoke`): a reactor root (`packaging=pom`) with a jar module and a war module (which depends on the
  jar) is deployed by ONE `mvn deploy`. The repo holds the parent POM, each module's POM, the jar and the war,
  each with the `.md5` and `.sha1` Maven uploads (Maven sends no other digest), the stored bytes are the built
  ones, and each artifact's `maven-metadata.xml` lists exactly the version. A second project that depends on the
  jar and the war (`dependency:copy-dependencies`, clean local repository) gets both byte for byte, and the parent
  POM they name, from the server.
- **RA2** (`@smoke`): a hand-built `packaging=war` project (no archetype) is deployed and resolved back with
  the bytes it built; a raw `GET` of the war is `200`, its `.sha1` is the digest of the war.
- **RA3** (`@smoke`): `mvn deploy` of the hello `maven-plugin` (`clients/maven-plugin.ts`'s `deployPlugin`; the
  plugin POM names the repository when given `repoUrl`) STORES the group-level `maven-metadata.xml` and its
  checksums (listed in the directory, unlike the file Repsy generates for a plugin published by hand), which lists
  the plugin by its prefix; `mvn hello:hi` from a clean local repository (the group in `pluginGroups`) finds and
  runs it, and stores nothing.
- **RA4**: a second plugin deployed by `mvn deploy` (Maven downloads the stored group file, adds its entry and
  uploads it) leaves both listed once, the stored `.sha1` is that of the merged file, and both prefixes run.
- **RA5** (RPS-1458, RPS-1589): a plugin with its own `goalPrefix` deployed by `mvn deploy` (the POM before the
  jar, onto a group whose file Maven stored) is listed by it ONCE, with no entry under the prefix derived from its
  artifactId (the jar corrects the one the POM added), and run by `mvn tl:hi`.

```bash
./run.sh test --protocol maven --grep "maven reactor|maven war|maven plugin"
```

## npm runner

`runners/npm.Dockerfile` adds nothing beyond the base image: npm ships with the `node:24-bookworm-slim`
base already used. `clients/npm.ts` renders `src/packages/npm/{package,npmrc,index}.template.*` into
a per-invocation isolated work directory (`clients/exec.ts`) and runs the real `npm` binary:

- **`publish`**: `npm pack --pack-destination <isolated dir>` (deterministic, no network) followed by
  `npm publish <that tarball> --userconfig <isolated .npmrc> --cache <isolated dir> --ignore-scripts`,
  `--force` iff the scenario is about a redeploy (`reuseCoordinates`, correction #1 of the plan: this
  bypasses npm 11's client-side "cannot publish over previous version" pre-flight, so the real request
  reaches the server whether the redeploy is allowed or refused).
- **`resolve`**: `npm install <name>@<version>` in a separate, also-fresh work directory with its own
  isolated `.npmrc`/cache, `--ignore-scripts --no-save --no-package-lock`.
- **`.npmrc`** (correction #4): `registry=<repoBaseUrl>/<repo>/` plus a matching
  `//<host:port>/<repo>/:_authToken=` (a deploy token, `MaterializedCredential.kind === 'token'`) or
  `:_auth=` (a real password, `kind === 'password'`, OR a token with `preferBasic: true` --
  `token-rw-any-username`, RPS-1716: Bearer never puts a username on the wire, so that scenario
  needs Basic to reach the server at all) line — both need the SAME trailing slash to
  match under npm's per-path scoping (verified against
  [the npmrc docs](https://docs.npmjs.com/cli/v11/configuring-npm/npmrc)). **Every value interpolated
  into `.npmrc` or `package.json` uses triple-mustache (`{{{...}}}`), never `{{...}}`**: mustache's
  default double-brace interpolation HTML-escapes `/` and `=` (`&#x2F;`, `&#x3D;`), which is invisible
  inside maven's XML templates (numeric character references there round-trip correctly through any
  XML parser) but corrupts a plain `.npmrc`/`package.json` file outright — this broke every npm
  scenario the first time this step ran it live (a corrupted `registry=` line and a scoped package
  name with a literal `&#x2F;` in it), and is exactly the kind of thing only running the real client
  against a real instance catches.
- **Version scheme** (correction #3): `0.<seconds since 2026-01-01T00:00:00Z>.<seq>`, not a
  14+-digit `Date.now()`-derived number — `NpmPackageUtils.extractVersionNameFromPayload` parses with
  semver4j 3.1.0, which stores each part as a Java `Integer`.
- Because `npm` hides the HTTP status behind its own exit code, `clients/npm.ts` also does a raw HTTP
  companion probe with the same credential: `publish`'s is a `PUT` of the identical publish document
  `npm publish` just sent (same packed tarball bytes, so a successful client publish followed by the
  raw re-PUT is a harmless, byte-identical redeploy of the version it just created, exactly like
  `clients/maven.ts`'s raw POM re-PUT); `resolve`'s is a packument `GET`, deliberately never a tarball
  fetch (see "RPS-1205", below) so its status is a clean authn/authz signal on its own.
- **Fingerprint** (`ProtocolAdapter.fingerprint`/`expectNothingStored`): npm has no repo-wide
  directory listing the way maven's does, so this is scoped to the one package a scenario's publish
  targets — the packument body's hash (`undefined` when the package does not exist at all) plus every
  version's stored tarball hash (by its canonical path, never `dist.tarball`), read with
  `npm-raw.ts`'s `rawGetPackument`/`parsePackument`/`rawGetTarballCanonical`, not the panel API.

```bash
./run.sh test --protocol npm
```

### Scenario mapping onto the shared catalog

Every catalog scenario that is not maven-restricted (`protocols: ['maven']` — the release/snapshot
and SNAPSHOT-redeploy scenarios) applies to npm unchanged, with **no `expectByProtocol` override
needed**: `ProtocolAuthService`/`ErrorHandler` (auth, throttle, status-code mapping) are shared with
maven verbatim, so every auth scenario's `Outcome` bucket (`unauthorized`/`forbidden`/`ok`) is
identical, even though the exact msgId sometimes differs (see below). The override rule
(`AbstractNpmProtocolFacade.publish`) and the malformed-version check
(`NpmPackageUtils.extractVersionNameFromPayload`) were read from source first and then confirmed live
(`tests/npm/registry-rules.spec.ts`):

| scenario (shared catalog)                                                       | real status observed              | msgId / note                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| ------------------------------------------------------------------------------- | --------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `token-ro` publish                                                              | `401 unauthorized`                | same as maven: a read-only deploy token attempting a write throws the plain `UnAuthorizedException` `ProtocolAuthService.authorizeDeployToken`/`authorizeDeployTokenRequest` always throws for that, not a distinct "forbidden"                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| `token-expired`/`token-revoked`/`token-rotated-old`/`token-other-repo` (Bearer) | `401 unAuthorized`, all four      | The raw deploy-token secret is sent as npm's Bearer `_authToken`. `ProtocolAuthService.handleBearerAuth` tries it as a deploy token first (`tryAuthorizeWithDeployToken`) exactly like Basic's password; when that lookup finds nothing (revoked = row gone, rotated-old = value changed, other-repo = wrong repo id), it falls through to JWT verification of that same string, which fails, and `verifiedAuthenticationType` answers `401 unAuthorized` and counts one failure against `AuthFailureThrottle`, exactly like maven's wrong Basic password (RPS-1209; before it answered `accessNotAllowed` and never counted). The shared `expect` needs no override, and the remote budget already reserves one failure slot per `@negative` scenario, so these four now really spend it. A refusal of a token Repsy recognises (an expired raw deploy token, a read-only one on a write, a validly signed but expired JWT, still `sessionExpired`) is not counted, as before |
| `no-override` (2nd publish, `allowOverride:false`)                              | `403 packageVersionAlreadyExists` | `AbstractNpmProtocolFacade.publish`: `packageVersionOptional.isPresent() && !repoInfo.isAllowOverride()`                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| `override` (2nd publish, `allowOverride:true`)                                  | `200 ok`                          | a NEW version of an existing package is _always_ accepted regardless of `allowOverride`; only re-publishing an _existing_ version is checked                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| `token-rw-any-username` (RPS-1716, Basic)                                       | `200 ok`                          | a read-write deploy token authenticates by its secret alone: the credential's own generated username is discarded and replaced with an arbitrary one, sent over Basic (`preferBasic`) so it actually reaches the server -- both publish and consume succeed unchanged                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| `republish-without-keywords` (RPS-1717, `reuseCoordinates`)                     | `200 ok`                          | a redeploy of an existing version whose manifest has no `keywords` field at all (`Scenario.omitKeywords`) -- the exact shape RPS-1211 used to crash on; now a plain, successful override. Cloud's known-gap pin for this id is repsy-mono RPS-1633                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| everything else (`password-admin`, `token-rw`, `anonymous-public`, ...)         | matches the shared `expect`       | unchanged from maven                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |

`registry-rules.spec.ts` additionally pins an invalid/malformed version string at `400
invalidPackageVersion` (`NpmPackageUtils.extractVersionNameFromPayload`, before anything is stored).

### RPS-1205 (fixed): the exact shape the bug used to have

`NpmPackageUtils.fixTarballUrl` (`repsy-protocols/npm/.../shared/utils/NpmPackageUtils.java`) used to
rewrite a version's `dist.tarball` at publish time by splicing the repo name into the URL's path at a
fixed offset, a transform whose own javadoc described a cloud, multi-tenant path shape
(`/npm/username/@foo/demo/-/@foo/demo-0.2.1.tgz`) Repsy OS does not have. On OS, a real npm client's
own `dist.tarball` (computed client-side as `<registry>/<name>/-/<tarballFilename>`, i.e. already
just `/<repoName>/<packagePath>/-/<file>`) got a **second, wrong `/<repoName>/` segment spliced into
the middle of the path**. Live evidence from one run, before the fix (`tests/npm/registry-rules.spec.ts`):

```
canonical path "e2e-y50b4j9002-tarball/-/e2e-y50b4j9002-tarball-0.22833922.2.tgz" -> 200
dist.tarball   "http://localhost:9090/e2e-y50b4j9002-npm-1/e2e-y50b4j9002-tarball/e2e-y50b4j9002-npm-1/-/e2e-y50b4j9002-tarball-0.22833922.2.tgz" -> 404
```

(`e2e-y50b4j9002-npm-1` — the repo name — appeared twice: once correctly, as the request's own repo
segment, and once spliced in mid-path by `fixTarballUrl`.) The **canonical path always served the
real, byte-correct tarball** (confirmed by content hash, not just status); **`dist.tarball` always
answered `404`**, confirmed on unscoped and scoped packages alike (`tests/npm/publish-consume.spec.ts`'s
scoped-package test). This is what made RPS-1205 a URL-construction bug, not a storage one.

**Fixed**: `fixTarballUrl` now rebuilds only the filename after the last `/-/` from the version's own
`name`/`version`, and leaves everything before it — the client-computed path — untouched. That is a
no-op for the URL a real npm client already sends (the shape shown above as "canonical path"), so
`dist.tarball` now matches it and is servable, on unscoped and scoped packages alike. `npmAdapter` no
longer has a `knownConsumeFailure`, and `tests/npm/registry-rules.spec.ts`'s pin and
`tests/npm/publish-consume.spec.ts`'s scoped round trip both assert this for real now instead of
through `test.fail()`.

### RPS-1211 (fixed): redeploying a version without `keywords`

Re-publishing (redeploying, `allowOverride: true`) an **existing** npm version whose manifest has no
`keywords` field used to crash with `400 badRequest`, swallowing a `ClassCastException`:
`NpmPackageUtils.liftFieldsToTopLevel` defaulted an absent version `keywords` onto the **top-level**
packument as a native `new String[] {}`; `NpmPackageService.updateVersionFromMetadata` (reached
only on a re-publish of an _existing_ version, via `AbstractNpmProtocolFacade.publish`'s "already
exists" branch) then called `addKeywords`/`addMaintainers` with that **top-level** payload instead of
the version's own sub-object, and `addKeywords` cast what it found at `"keywords"` to
`ArrayList<String>` — which threw, because the value was a `String[]`, not an `ArrayList`, when it
came from that default. A first-ever publish of a package never hit this (`addPackage`'s DB path
passes the version's own sub-object, which legitimately has no `"keywords"` key, so the read is
`null` and skipped safely); only a **redeploy of an already-existing version** did. This is **not**
the same bug as RPS-1205 (a different bug, a different code path, no relation to tarball URLs).

**Fixed**: `NpmPackageUtils.liftFieldsToTopLevel` now defaults `keywords` to an empty `ArrayList`
instead of a `String[]` (same `[]` on the wire), and `NpmPackageService.addKeywords`/
`addMaintainers` read their input through an `instanceof Collection<?>` guard instead of an unchecked
cast, so no shape can throw there again. `clients/npm-raw.ts`'s `buildPublishDocument` and
`src/packages/npm/package.template.json` still always include `"keywords": []` by default (a real npm
client's own normalised manifest almost always does too). The no-`keywords` redeploy is now a
first-class catalog scenario (RPS-1717, `republish-without-keywords`, `Scenario.omitKeywords`): it
redeploys (`reuseCoordinates`, `allowOverride: true`) an existing version whose manifest carries no
`keywords` field at all -- the exact shape that used to crash -- through both `npm.ts` and every
npm-family client, and pins `200 ok` on both sides, a regression guard for this fix. Cloud's own copy
of this scenario is a known gap (repsy-mono RPS-1633) the id `republish-without-keywords` is chosen to
match, so it can be lifted once Cloud's backend carries the same fix.

### npm login (real interactive client, RPS-1717)

`tests/npm/login.spec.ts` drives a REAL, interactive `npm login` -- unscoped and with `--scope`, the
form repsy-docs documents (`npm login --scope foo --registry ...`) -- instead of writing a `.npmrc`
directly the way every other npm spec does. `npm login`'s prompts (`lib/utils/read-user-info.js`) are
TTY-gated, and this harness vendors no PTY library (no `node-pty` in `e2e/package.json`), so
`src/clients/npm-login.ts` uses the `script(1)` fallback: confirmed present with no Dockerfile change
in the `node:24-bookworm-slim` runner image (`bsdutils`'s `/usr/bin/script`, util-linux 2.39.3), which
allocates a real pseudo-terminal for its child regardless of its own stdin.

**The race that made the first version of this hang, not fail.** Piping both answers to stdin upfront
(the shape execa's `input` option, or `crane auth login --password-stdin`, normally use) worked for
the FIRST prompt (Username) and then hung forever on the second (Password) until the harness's own
timeout killed it -- confirmed live with `--loglevel=silly` and npm's own debug log, which showed a
genuinely stuck process, not a crash. `npm login` calls the `read` package fresh for EACH prompt, and
every call builds its own `readline` interface over the same `process.stdin` and closes it (unsetting
raw mode) once its one line resolves; when both answers are already sitting in the pty's buffer before
the second interface exists, the bytes meant for the password are consumed by -- and lost with -- the
first interface during that close/recreate window, so the second one has nothing left to read.
`npm-login.ts` instead watches stdout for each literal prompt (`Username:`/`Password:`) and writes the
matching answer only once that prompt has actually been rendered, which resolved it: the whole login,
couch `PUT` included, completes in well under a second.

Every "login succeeded" case is proved with a REAL follow-up `npm publish`/`npm install` using exactly
the credential state login itself wrote (a content-hash round trip, the same idiom `npm.ts`'s
`MARKER_FILENAME` uses elsewhere), not just an exit code: an unscoped login's token publishes and then
installs its own package; a `--scope` login's `<scope>:registry=` mapping alone (no `--registry` on the
follow-up call) resolves an install of a pre-seeded scoped package; a deploy-token secret as the
password, with a username that belongs to no real account, still logs in and can install (RPS-1045).
A wrong password is refused (a real `401`/`E401`, not a silent success), and the userconfig file is
asserted to carry no new credential line at all -- `npm login` only calls `config.save('user')` after
a successful read, so a thrown error never touches the file.

## npm-family clients (RPS-1330)

The npm registry under the other package managers that talk to it: **pnpm, yarn classic (1.x), yarn
berry (4.x) and bun**, with **npm as the baseline column**. The plan is `RPS-1330`; this is its first
PR (the harness and provisioning, npm as the only registered client). The other four are installed
and version-smoke-tested here, and each gets its `NpmFamilyClient` in its own PR, which joins
`ENABLED_CLIENTS` (`src/clients/npm-family/registry.ts`) and lights up every matrix cell for it.

```bash
./run.sh test --protocol npm-clients -b       # build the runner image, then everything (about 25 s warm)
./run.sh test --protocol npm-clients --grep @smoke   # one publish + install round trip and one frozen lockfile cell (about 8 s)
./run.sh test --protocol npm-clients --grep @pnpm    # one client (@npm @pnpm @yarn-classic @yarn-berry @bun @deno)
```

It is its own runner and Playwright project, so `--protocol npm` stays exactly as small and fast as it
is. It is opt-in like every protocol runner and is not part of a plain `./run.sh test`.

### Provisioning (`runners/npm-clients.Dockerfile`)

The first layers repeat `base.Dockerfile`'s (see the header of every runner Dockerfile for why), then
each client goes under its own `/opt/clients/<name>`, **before** `COPY src`/`tests` (bind-mounted at run
time anyway, so editing a test never rebuilds a client). The harness always calls a client by its
**absolute path** (`CLIENT_BINARIES` in `clients/npm-family/client.ts`), never through `PATH` (the
node image carries its own `yarn` 1.22 and the harness's own global `pnpm` is a different thing from
the pnpm under test), and there is **no corepack** (it would download at run time and write a
`packageManager` field into a fixture's `package.json`, changing the very tarball a test packs).
Versions are compose build args, exported as `ENV NPM_CLIENTS_*_VERSION`, printed in the build log and
checked against each client's own `--version` at build time and by `tests/npm-clients/versions.spec.ts`.

| Client       | How it is installed                                                                                                                                                  | Pinned version (build arg)                                                                           | Resolved with                                     |
| ------------ | -------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------- | ------------------------------------------------- |
| npm          | the `node:24-bookworm-slim` base's own                                                                                                                               | 11.19.0 (not pinned: printed in the build log, the spec asserts major 11)                            | `npm --version`                                   |
| pnpm         | `npm install -g --ignore-scripts --prefix /opt/clients/pnpm pnpm@…`                                                                                                  | `PNPM_CLIENT_VERSION` = **12.6.0** (one major only, on purpose; the harness's own pnpm stays 12.5.1) | `npm view pnpm dist-tags` (`latest`)              |
| yarn classic | `… --prefix /opt/clients/yarn1 yarn@…`                                                                                                                               | `YARN_CLASSIC_VERSION` = **1.22.22** (the frozen last release of the line)                           | `npm view yarn dist-tags` (`latest`)              |
| yarn berry   | `… --prefix /opt/clients/yarn4 @yarnpkg/cli-dist@…`                                                                                                                  | `YARN_BERRY_VERSION` = **4.18.1**                                                                    | `npm view @yarnpkg/cli-dist dist-tags` (`latest`) |
| bun          | `COPY --from=oven/bun:<v>-debian /usr/local/bin/bun /opt/clients/bun/bin/bun` (the cargo/go/ruby "copy the toolchain" pattern; a glibc binary runs on bookworm-slim) | `BUN_VERSION` = **1.3.14**                                                                           | the newest `1.3.x-debian` tag of `oven/bun`       |
| deno         | `COPY --from=denoland/deno:bin-<v> /deno /opt/clients/deno/bin/deno` (the `bin-<version>` image holds just that glibc binary; consume-only, see "Deno")              | `DENO_VERSION` = **2.9.7**                                                                           | the newest `bin-2.x.y` tag of `denoland/deno`     |

To bump one: change its build arg in `docker-compose.runners.yml` (for bun or deno also run
`runners/bump-pins.sh --write`, which refreshes their `*_IMAGE_DIGEST`, "Runner images and pins"), `./run.sh test
--protocol npm-clients -b` (the Dockerfile fails the build when a client reports another version), then re-run the
suite and read what changed. Every install is `--ignore-scripts`; `/opt/clients` is root-owned and
world-readable, and the runner uses it as the host uid.

### Layout

```
src/clients/npm-family/
  client.ts          # NpmFamilyClient: the interface a matrix spec is written against, Capabilities, RegistryBinding, CLIENT_BINARIES
  config.ts          # renders .npmrc / .yarnrc (yarn classic) / .yarnrc.yml (berry) / bunfig.toml from RegistryBinding[] + the SEALED env
  npm-client.ts      # the npm CLI as an NpmFamilyClient (the baseline / reference implementation)
  yarn-classic-client.ts  # yarn 1.22.22 as an NpmFamilyClient (RPS-1330 PR 3; see "Yarn classic")
  bun-client.ts      # bun: bunClient (bunfig.toml), bunfigOnlyClient, bunNpmrcClient, bunExec()
  deno-client.ts     # deno 2, CONSUME-ONLY (RPS-1486): denoClient (caps all off), denoExec(); see "Deno"
  adapter.ts         # npmFamilyAdapter(client): a ProtocolAdapter (protocol 'npm', label + tag per client) for the shared catalog loop
  registry.ts        # ENABLED_CLIENTS (what the matrix runs against), clientsWith('<capability>'), INSTALLED_CLIENTS, versionOf()
  fixtures.ts        # package builders (single package, lib + app graph, extra manifest fields), publishPackage(), repo/token helpers
  wire-recorder.ts   # in-process HTTP reverse proxy that records method/path/Accept/Authorization/UA/status/caching headers
src/packages/npm-family/   # the mustache templates (header-less, triple-mustache everywhere)
tests/npm-clients/
  npm/publish-consume.spec.ts   # the 13-scenario catalog through the new harness: `npm[npm] > <scenario>`
  pnpm/*.spec.ts                # pnpm: catalog, workspace publish, commands (H-1/H-2), resolution
  yarn-classic/publish-consume.spec.ts  # the catalog with yarn 1 + the yarn-only cells (always-auth, auth keys, scoped publish, tag, ...)
  bun/                          # publish-consume.spec.ts (the catalog), config.spec.ts, commands.spec.ts: see "bun"
  deno/*.spec.ts                # publish-consume (catalog: npm publishes, deno consumes), consume (graph, lockfile, override, age gate), config (auth kinds on the wire, scopes): see "Deno"
  yarn-berry/*.spec.ts          # the catalog with berry + the berry-only cells (PnP, hardened mode, settings, `yarn npm` commands, workspaces): see "yarn berry"
  versions.spec.ts              # --version of every installed client == its pin; config renderers read back by the client
  sealed-network.spec.ts        # the network seal, proven for all five clients
  sealed-env.spec.ts            # the environment is an allow-list: no runner variable reaches a client (RPS-1364)
  matrix/*.spec.ts              # one file per matrix row, iterating clientsWith(...)
```

A matrix spec registers a cell only for a client that HAS the capability (`clientsWith('distTagCmd')`),
never a `test.skip` (a skipped row per missing cell would be noise in every report); the table below
lists the N/A cells. `ProtocolAdapter` gained two optional fields for this: `label` (`npm[pnpm] >
token-rw` in the loop's titles; `protocol` stays `npm`, so `scenariosFor`/`expectationFor` and the
catalog need no change per client) and `tags` (`@pnpm`, ...). `clients/npm.ts` only got `export` on
`fingerprint`, `expectNothingStored` and `MARKER_FILENAME`; the `npm` runner is unchanged.

### The network seal

Every client invocation runs in `sealedEnv()` (`config.ts`) through `runSealed()` (`run()` with
`extendEnv: false`, so the child gets that env and nothing else): an allow-list env (never the runner's own,
which carries the admin password; `sealed-env.spec.ts`, RPS-1364), an isolated HOME, `HTTP_PROXY`/`HTTPS_PROXY` (both cases) at a dead
loopback port and `NO_PROXY` = `new URL(env.repoBaseUrl).hostname` + `localhost` + `127.0.0.1`. The test
packages depend only on each other (OS has no proxy repository), so anything a client reaches for beyond
the registry under test -- registry.npmjs.org, repo.yarnpkg.com, a self-update check -- fails at once
instead of silently succeeding against the internet. `tests/npm-clients/sealed-network.spec.ts` proves
it for every client, by pointing each at `https://registry.npmjs.org/` (which the container CAN reach
unsealed) and asserting a fast connection error to `127.0.0.1:9`; a flip check (empty proxy variables)
makes the npm case reach the internet and go red. What probing found:

- npm, bun and yarn classic honour the proxy environment. npm retries a refused connection with a 10 s
  and then 60 s back-off (`--fetch-retries=0`, and the rendered `.npmrc` sets `fetch-retries=0`, keep a
  test from spending 70 s failing); yarn classic retries three times (about 12 s, `--network-timeout`
  does not shorten it) and `yarn info` exits **0** when it cannot reach the registry, so the case uses
  `yarn add`.
- **yarn berry ignores the proxy environment entirely**: with `HTTP_PROXY`/`NO_PROXY` alone it fetched
  left-pad from registry.npmjs.org, and it has no `NO_PROXY`. Its seal is in `.yarnrc.yml`: dead
  `httpProxy`/`httpsProxy`, a direct connection for each registry host (`networkSettings.<host>.
httpProxy: ""`, the only way found to exempt one host from a global proxy) and `httpRetry: 0`.
- **pnpm 12 is a native binary** with its own CLI (`--fetch-retries` is an unknown argument) and gives
  up on a refused connection only after 70 s of back-off; `fetchRetries: 0` and `fetchRetryMintimeout`/
  `fetchRetryMaxtimeout` in `pnpm-workspace.yaml` make it fail in about 100 ms.

The seal cases prove the failure side. Each client's success side (its `NO_PROXY` exemption for the
registry under test) is exercised the first time that client publishes and installs through
`sealedEnv()`: npm's is every test of this suite; the other four were probed by hand here (pnpm, bun and
berry each answered `whoami` from the stack) and are covered by their own PRs.

### Matrix (npm baseline; each client's cells are added by its PR)

| Row                                                                                                   | Spec                                          | npm cell                                          | yarn classic cell                                                                                                                              | Notes                                                                                                                                                                       | bun cell                                                                                                                                                                                                                                                                                                                            | yarn berry cell                                                                                                                                                                  |
| ----------------------------------------------------------------------------------------------------- | --------------------------------------------- | ------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| catalog loop (15 scenarios, RPS-1716/1717 added `token-rw-any-username`/`republish-without-keywords`) | `npm/publish-consume.spec.ts`                 | pass; `@smoke`: `password-admin`                  | pass, 15/15, no expectation override; `@smoke`: `password-admin`. A publish refused with 401 exits 0 (pinned by `knownClientExitDisagreement`) | the same catalog as `tests/npm`, through the new adapter                                                                                                                    | pass, no override; `@smoke`: `password-admin`; password publishes go through the couch-login token (`bun publish` sends only Bearer, so its own `token-rw-any-username` publish never puts the arbitrary username on the wire -- the raw probe still pins the server-side assertion, see the npm runner's "Scenario mapping" table) | pass, 15/15 with no `expectBy*` override; `@smoke`: `password-admin`                                                                                                             |
| 5b dependency graph                                                                                   | `matrix/lockfile.spec.ts`                     | pass                                              | pass                                                                                                                                           | app -> lib, both in one private repo, read-only token consumer                                                                                                              | pass                                                                                                                                                                                                                                                                                                                                | pass                                                                                                                                                                             |
| 5c lockfile + frozen install                                                                          | `matrix/lockfile.spec.ts`                     | pass, `@smoke`                                    | pass, `@smoke`; `yarn.lock` `resolved` is the registry URL plus `#<sha1>`                                                                      | `package-lock.json` names the registry's own tarball URLs and integrity; `npm ci` in a fresh HOME works                                                                     | pass, `@smoke`; `bun.lock` names the absolute tarball URL and `sha512-` integrity                                                                                                                                                                                                                                                   | pass, `@smoke`; `yarn.lock` records no tarball URL (the packument's is berry's own conventional one), `checksum: 10c0/<sha512 hex>`; `install --immutable` in a fresh HOME works |
| 5d frozen install after an override republish                                                         | `matrix/lockfile.spec.ts`                     | pass (`EINTEGRITY`)                               | pass (`Integrity check failed for`)                                                                                                            | packument `integrity` is recomputed from the stored bytes, so `allowOverride` breaks every lockfile that recorded the version                                               | pass (`Integrity check failed for tarball`)                                                                                                                                                                                                                                                                                         | pass (`YN0018` checksum mismatch)                                                                                                                                                |
| 6 dist-tags                                                                                           | `matrix/dist-tags.spec.ts`                    | pass                                              | pass (`yarn tag add` succeeds since RPS-1362)                                                                                                  | first publish under `--tag beta` also sets `latest`; add/ls/rm; `rm latest` and a tag on a missing version are refused                                                      | N/A (no command); publish `--tag`, a tagged install and `bun info <pkg> dist-tags` are in `bun/commands.spec.ts`                                                                                                                                                                                                                    | pass (`yarn npm tag add/list/remove`); `remove latest` is refused by berry itself, no request is sent; a tag on a missing version reaches the server (400)                       |
| 7 deprecate                                                                                           | `matrix/deprecate.spec.ts`                    | pass                                              | publisher N/A (no command); as consumer: pass, the message is printed as a `warning`                                                           | served in the full and the abbreviated packument, printed on install (`npm warn deprecated`), cleared by an empty message                                                   | publisher N/A (no command); as consumer: pinned, `add`/`install` print nothing (`bun info <pkg>@<v> deprecated` shows it)                                                                                                                                                                                                           | consumer cell: berry does **not** print the message on install (H-19 refuted); `yarn npm info -f deprecated` shows it; no deprecate command                                      |
| 9 view / info                                                                                         | `matrix/view.spec.ts`                         | pass                                              | pass (`yarn info --json`, one `{"type":"inspect","data":...}` line)                                                                            | `dist.tarball` is the registry address (RPS-1333); `time` is ISO UTC and is now (B5 would show here on a non-UTC stack); RPS-1357 pin                                       | N/A for this cell (`bun info --json` is a subset); covered in `bun/commands.spec.ts`                                                                                                                                                                                                                                                | pass (`yarn npm info --json`)                                                                                                                                                    |
| 2 whoami                                                                                              | `matrix/registry-endpoints.spec.ts`           | pass (RPS-1329)                                   | N/A (no command)                                                                                                                               | `admin` for the password, the deploy token's own generated username for a token; anonymous is 401 with a Basic challenge even on a public repo                              | pass (admin password and deploy token); no anonymous call: bun stops client-side                                                                                                                                                                                                                                                    | pass (RPS-1329); also `--publish` and `--scope`                                                                                                                                  |
| ping, search                                                                                          | `matrix/registry-endpoints.spec.ts`           | pass (RPS-1329)                                   | N/A (no command)                                                                                                                               | free-text search, the `author:` qualifier and a qualifier-only text (`[]`, RPS-1343); `size`/`from` (RPS-1344) are raw probes in `tests/npm/search-token-dist-tags.spec.ts` | N/A (no command)                                                                                                                                                                                                                                                                                                                    | N/A: berry has no such command                                                                                                                                                   |
| 10 audit                                                                                              | `matrix/registry-endpoints.spec.ts`           | pass (RPS-1329)                                   | N/A: `yarn audit` always asks registry.yarnpkg.com (`@not-applicable` cell)                                                                    | exit 0, no vulnerabilities, and the recorder sees `POST /-/npm/v1/security/advisories/bulk` answered 200; the scanner is off, no Trivy involved                             | N/A for this cell (`bun audit --json` is the bare advisory map); `bun/commands.spec.ts`: exit 0, `{}`, one bulk POST answered 200                                                                                                                                                                                                   | pass (`yarn npm audit`, advisories/bulk): "No audit suggestions"                                                                                                                 |
| 16 two repos, two scopes                                                                              | `matrix/scoped-routing.spec.ts`               | pass                                              | pass (needs always-auth, the client default)                                                                                                   | the recorder proves token A only ever goes to repo A and token B to repo B, tarball GETs included                                                                           | pass with `[install.scopes]` (matrix) and `.npmrc` scopes (`bun/config.spec.ts`)                                                                                                                                                                                                                                                    | pass (`npmScopes`, with `npmPublishRegistry` for publishing)                                                                                                                     |
| 17 `dist.tarball` host                                                                                | `matrix/tarball-host.spec.ts` (`@local-only`) | pass (RPS-1333)                                   | pass (RPS-1333)                                                                                                                                | published via `127.0.0.1`, consumed via `localhost` on a private repo: installs, and every read names `REPO_BASE_URL`                                                       | pass (RPS-1333); bun sends credentials to another tarball origin anyway (pinned in `bun/config.spec.ts`)                                                                                                                                                                                                                            | pass (RPS-1333)                                                                                                                                                                  |
| 18 abbreviated packument                                                                              | `matrix/abbreviated-metadata.spec.ts`         | RPS-1356 fix; npm skips a mismatched optional dep | RPS-1356 fix; yarn asks for the abbreviated document and still skips the mismatched optional dep                                               | see below                                                                                                                                                                   | RPS-1356 fix: bun INSTALLS the `os:["win32"]` optional dep (it reads the abbreviated document)                                                                                                                                                                                                                                      | RPS-1356 fix; berry sends no `Accept`, reads the full packument and skips the mismatched optional dep                                                                            |
| 19 wire trace                                                                                         | `matrix/wire.spec.ts`                         | pass; RPS-1358, RPS-1359 fix                      | pass; RPS-1358, RPS-1359 fix; asks for the abbreviated packument, no `npm-command`                                                             | Accept, Authorization scheme (Bearer for a token, Basic for a password), User-Agent, `npm-command`                                                                          | pass; RPS-1358, RPS-1359 fix; abbreviated `Accept`, `Bun/1.3.14`, no `npm-command`                                                                                                                                                                                                                                                  | pass; no `Accept`, User-Agent `got (...)`, no `npm-command`; RPS-1358, RPS-1359 fix                                                                                              |
| workspaces (11), login (2b), `unpublish` (8)                                                          | --                                            | not in the npm baseline                           | N/A: no `workspace:` protocol, `yarn login` needs a TTY, no unpublish command                                                                  | 8 is `tests/npm/unpublish.spec.ts`; 11 comes with the pnpm/yarn/bun PRs, 2b is optional                                                                                     | pass (`bun/commands.spec.ts`): `workspace:`/`catalog:` rewritten; login N/A                                                                                                                                                                                                                                                         | 11: pass (`workspace:^` -> `^1.2.3`, `yarn-berry/workspaces.spec.ts`); 2b: not covered (interactive, `--web-login` hangs); 8: no command                                         |

N/A by design: proxy/remote passthrough (row 12: OS has no npm proxy repository, so no fixture ever
depends on a public package).

### Hypotheses probed live (RPS-1330's plan, H-n, observed)

| H               | Plan                                                                                                          | Observed                                                                                                                                                                                                                                                                                                                                                                                                         |
| --------------- | ------------------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| H-9             | the client asks for the abbreviated packument                                                                 | **refuted for npm 11.19**: an install sends `Accept: application/json` (the full packument) and `npm view` the same, so npm never reads the abbreviated document. Pinned in `matrix/wire.spec.ts`                                                                                                                                                                                                                |
| H-14            | a frozen install fails after an override republish                                                            | confirmed for npm: `EINTEGRITY`, nothing installed                                                                                                                                                                                                                                                                                                                                                               |
| H-15            | a client installs an `os:["win32"]` optional dependency on linux because the abbreviated packument lacks `os` | **refuted for npm**: npm still skips it (it reads `os`/`cpu` from the tarball's own manifest after fetching it; the lockfile records them). The abbreviated gap itself is real RPS-1356                                                                                                                                                                                                                          |
| H-16/17 (B1)    | consumers get a foreign tarball host and 401                                                                  | fixed by RPS-1333: publish via `127.0.0.1`, consume via `localhost` on a private repo succeeds                                                                                                                                                                                                                                                                                                                   |
| H-19            | the deprecation message is printed on install                                                                 | confirmed for npm                                                                                                                                                                                                                                                                                                                                                                                                |
| H-11 (partly)   | bun reads `.npmrc`                                                                                            | confirmed by hand: bun 1.3.14 and pnpm 12.6.0 read `registry` + `_authToken` from `$HOME/.npmrc` alone (`whoami`, `view` of a private package)                                                                                                                                                                                                                                                                   |
| H-3             | yarn classic sends no auth unless always-auth                                                                 | confirmed for an unscoped packument GET, and a scoped one does send it; see "Yarn classic". (Also refuted: yarn classic does NOT need a `.yarnrc` for its registry, `.npmrc` alone is read.)                                                                                                                                                                                                                     |
| H-7             | yarn berry needs `npmAlwaysAuth` for an unscoped private read, and scoped uses best-effort auth               | confirmed, asserted (PR 4): unscoped without it is `YN0041` and an anonymous 401; a scoped read still sends the token; see "yarn berry"                                                                                                                                                                                                                                                                          |
| H-18 (B7)       | npm workspaces (`npm publish --workspaces`)                                                                   | confirmed, `tests/npm-clients/npm/workspace-publish.spec.ts`                                                                                                                                                                                                                                                                                                                                                     |
| H-20 (RPS-1717) | `npm login` needs a TTY, so this harness could only reach it through the couch flow's raw HTTP shape          | probed for real: `script(1)` gives the real client a pty (no `node-pty` vendored here); `npm login` prompts Username then Password only (`adduser` is the one that also asks Email) and its default web-login attempt 404s against Repsy and falls back to the same couch prompts `--auth-type=legacy` selects directly. See "npm login (real interactive client, RPS-1717)" below and `tests/npm/login.spec.ts` |

### Backend candidates found (npm baseline; each has its ticket)

- **RPS-1356 (fixed)**: the abbreviated packument (`Accept: application/vnd.npm.install-v1+json`) dropped
  `os`, `cpu`, `libc`, `peerDependenciesMeta` and `funding` (the full one, the control, has all of them).
  `AbstractNpmStorageService.createAbbreviatedMetadata` copies a fixed field list. Pinned in
  `matrix/abbreviated-metadata.spec.ts`. npm 11.19 does not read this document; the alternative clients
  do (their PRs decide the user-visible effect).
- **RPS-1357 (fixed)**: the full packument carried `_attachments` -- the base64 body of the **most recent
  publish's tarball** -- and npm's `_from`/`_resolved` (the publisher's local tarball path) in every
  read; the public registry serves none of them. A packument grows by its latest tarball on every
  read and leaks the publisher's file system paths. Pinned in `matrix/view.spec.ts`.
- **RPS-1358 (fixed)**: npm `HEAD` answered 200 for any path of an existing repository, including a
  package that does not exist (`GET` of it is 404). Pinned in `matrix/wire.spec.ts` (the same class as the
  PyPI/Ruby HEAD findings; B6 of the plan).
- **RPS-1359 (fixed)**: a packument answered with no `ETag`, no `Last-Modified`, no `Vary: Accept` (the
  abbreviated and the full document share one URL) and no compression, so a client cannot revalidate its
  metadata cache. Pinned in `matrix/wire.spec.ts` (B8 of the plan).

**The read side is fixed since** (RPS-1356, 1357, 1358, 1359, 1360, 1363; the pins above were flipped, and
`NpmPackumentReadIT` and `NpmWriteResponseIT` prove each, `tests/npm/packument-read.spec.ts` the gzip answer at the wire): the abbreviated
packument copies `os`, `cpu`, `libc`, `peerDependenciesMeta`, `hasInstallScript`, `funding` and
`acceptDependencies`; `_attachments`, `_from` and `_resolved` are neither stored nor served; `HEAD` of a package
or tarball that does not exist is 404 (the repo itself and `/-/...` endpoints stay 200); the packument carries a
weak `ETag` (of the document served, one per `Accept` variant), a `Last-Modified` (`time.modified`) and
`Vary: Accept`, answers a conditional `GET` with 304, and the protocol port compresses JSON of 1 KB or more
for a client that sends `Accept-Encoding: gzip` (`server.compression`, `SERVER_COMPRESSION_ENABLED=false` turns
it off; the panel port is untouched); undeprecating (`deprecate pkg@x ""`) removes the `deprecated` field; a
tarball download is `Content-Disposition: attachment; filename="<name>-<version>.tgz"`. The wire recorder
(`wire-recorder.ts`) unpacks a gzip packument before it rewrites the tarball URLs.

Still open: RPS-1345 (audit findings query performance). RPS-1343 (search qualifiers; a qualifier-only
text matches nothing) and RPS-1344 (`size=0`, `from` beyond the end, a 400 for a `size`/`from` that is no
number) are fixed and asserted in `NpmSearchQualifiersProtocolIT` and `matrix/registry-endpoints.spec.ts`.

### pnpm (RPS-1330, PR 2)

`src/clients/npm-family/pnpm-client.ts`, pnpm **12.6.0** (one major on purpose), tag `@pnpm`, joined
`ENABLED_CLIENTS`, so every matrix cell above also runs for pnpm (41 `@pnpm` tests in all, 9 of them
pnpm-only). Its own specs are `tests/npm-clients/pnpm/{publish-consume,commands,workspace-publish,
resolution}.spec.ts`.

**Configuration.** pnpm 11+ reads only the registry and the auth keys from `.npmrc`; the rendered
`$HOME/.npmrc` still carries those (a deploy token `_authToken` goes out as `Bearer`, a password `_auth`
as `Basic`, on every request including the tarball GET). Everything else is a `PNPM_CONFIG_*` variable
set in `prepare()`, not a `pnpm-workspace.yaml` (a package rendered under a workspace root it is not a
member of behaves differently): the store and state directories inside the isolated HOME,
`FETCH_RETRIES=0` (default back-off on a refused connection is 70 s), `UPDATE_NOTIFIER=false` and
`MINIMUM_RELEASE_AGE=0`. Both of the last two are probed behaviour, not taste:

- with the update notifier on, every `pnpm add`/`install` sends a stray `GET /<repo>/pnpm` (the
  configured registry is asked for a newer **pnpm**; 404 in Repsy), and it would sit inside every
  wire-recorder count and the "every request to repo B succeeded" check of `scoped-routing`;
- `minimumReleaseAge` defaults to **1 day**: `pnpm add` of a package published seconds ago writes it to
  `minimumReleaseAgeExclude` in `pnpm-workspace.yaml` (and the lockfile), and a `pnpm install
--frozen-lockfile` in a clean directory with only `package.json` + `pnpm-lock.yaml` then **fails**
  (`ERR_PNPM_MINIMUM_RELEASE_AGE_VIOLATION`). That is pnpm's supply-chain policy, not a Repsy problem;
  the policy has its own cell (`resolution.spec.ts`), and is off in the other cells.

**H-1 / H-2 (which commands are native): all of them.** pnpm 12 is a native binary and runs every
registry command itself; nothing is delegated to `npm`, although an `npm` is on the sealed PATH. Every
request of `publish`, `dist-tag`, `deprecate`/`undeprecate`, `view`, `whoami`, `ping`, `search`,
`audit`, `unpublish`, `login` and `logout` carries `User-Agent: pnpm/12.6.0 npm/? node/? linux x64`
(`commands.spec.ts` asserts it for each, on the wire recorder). Only `edit`, `profile`, `token` and
`xmas` answer "Not implemented in pnpm. Use the npm CLI directly". So the plan's `delegatesToNpm` never
applies to this pnpm, and `Capabilities` has no such field: every capability is a real pnpm cell.

| command                    | what it sends to `/<repo>`                                                                          |
| -------------------------- | --------------------------------------------------------------------------------------------------- |
| `publish <tgz>` / `<dir>`  | `PUT /<pkg>` with `npm-command: publish` (a project directory is packed by pnpm itself)             |
| `view <pkg> --json`        | `GET /<pkg>` (`Accept: application/json`)                                                           |
| `whoami`                   | `GET /-/whoami`                                                                                     |
| `ping`                     | `GET /-/ping?write=true`                                                                            |
| `search <text> --json`     | `GET /-/v1/search?text=<text>` (no `size`)                                                          |
| `dist-tag ls / add / rm`   | `GET /-/package/<pkg>/dist-tags` / `PUT .../dist-tags/<tag>` / `GET` then `DELETE .../<tag>`        |
| `deprecate`, `undeprecate` | `GET /<pkg>` then `PUT /<pkg>` (a read-modify-write of the packument)                               |
| `audit --json`             | `POST /-/npm/v1/security/advisories/bulk`, needs a `pnpm-lock.yaml`; answers the npm 6 report shape |
| `unpublish <pkg>@<ver>`    | `GET`, `PUT /<pkg>/-rev/undefined`, and a `DELETE` of the tarball (below)                           |
| `login`                    | `POST /-/v1/login` (web login): 404, and without a terminal it cannot prompt (below)                |
| `logout`                   | `DELETE /-/user/token/<token>`: 200 for a login token, 403 for a deploy token (below)               |

**pnpm column of the matrix** (every cell is a real pnpm run; "pass" is asserted, see the specs):

| Row                                           | pnpm cell                                       | Notes                                                                                                                                                                                                                              |
| --------------------------------------------- | ----------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| catalog loop (15 scenarios, RPS-1716/1717)    | pass, no override                               | `npm[pnpm] > <scenario>`; `--force` for the republish scenarios, like npm                                                                                                                                                          |
| 5b dependency graph                           | pass                                            | pnpm links only direct dependencies into `node_modules`; a transitive one is read from `node_modules/.pnpm/<name>@<ver>.../node_modules/<name>` (`readInstalledFile`)                                                              |
| 5c lockfile + frozen install                  | pass, `@smoke`                                  | **`pnpm-lock.yaml` records no `tarball:` for a Repsy package**, only `resolution: {integrity}`: the tarball is at the conventional `<registry>/<name>/-/<name>-<ver>.tgz`, which pnpm rebuilds (the plan's prediction, confirmed)  |
| 5d frozen install after an override republish | pass (`ERR_PNPM_TARBALL_INTEGRITY`)             | nothing installed                                                                                                                                                                                                                  |
| 6 dist-tags                                   | pass                                            | native `pnpm dist-tag`; `rm latest` and a tag on a missing version are refused (non-zero)                                                                                                                                          |
| 7 deprecate                                   | pass, one difference                            | native `deprecate`/`undeprecate`. pnpm 12.6 prints `[WARN] deprecated <pkg>@<ver>` **without the message** (its changelog: a registry-controlled message is untrusted terminal output); pinned per client in `deprecate.spec.ts`   |
| 9 view / info                                 | pass                                            | `time` is ISO UTC and now; `dist.tarball` is the registry address; RPS-1357 pin holds for pnpm-published packages too (`_attachments`)                                                                                             |
| 2 whoami, ping, search, 10 audit              | pass (RPS-1329)                                 | audit: pnpm answers `metadata.vulnerabilities.{info,low,...}` and `metadata.totalDependencies` (npm 6 shape), the spec reads both shapes                                                                                           |
| 16 two repos, two scopes                      | pass                                            | each token only ever goes to its own repository, tarball GETs included                                                                                                                                                             |
| 17 `dist.tarball` host                        | pass (RPS-1333)                                 | published via `127.0.0.1`, consumed via `localhost` on a private repo; the lockfile has no host at all                                                                                                                             |
| 18 abbreviated packument                      | RPS-1356 fix; pnpm skips the win32 optional dep | **pnpm reads the abbreviated document** (H-9, unlike npm 11.19), yet does not install an `os: ["win32"]` optional dependency on linux (H-15 refuted for pnpm too)                                                                  |
| 19 wire trace                                 | pass; RPS-1358, RPS-1359 fix                    | `Accept: application/vnd.npm.install-v1+json; q=1.0, application/json; q=0.8, */*`, `User-Agent: pnpm/12.6.0 npm/? node/? linux x64`, no `npm-command` on install (`publish` on publish), Bearer for a token, Basic for a password |
| 11 workspaces                                 | pass                                            | below                                                                                                                                                                                                                              |
| 8 unpublish, 2b login                         | pass / pin                                      | below                                                                                                                                                                                                                              |

**Workspaces (`workspace-publish.spec.ts`).** `pnpm -r publish` needs one `pnpm install` first (it refuses
to resolve a `workspace:` range of a dependency it has not linked). A `a-app -> m-lib -> z-base` workspace
(alphabetical order is the reverse of dependency order) is published in dependency order, `base, lib, app`
(the recorded PUTs); the stored packument carries `^1.2.3` for `workspace:^`, `~1.2.3` for `workspace:~`
and `1.2.3` for `workspace:*`, and no `workspace:` anywhere; a consumer installs the whole graph from the
registry alone; a second `-r publish` GETs each packument, prints "no new packages", sends no PUT.

**Resolution (`resolution.spec.ts`).** `^1.0.0` picks the newest 1.x, `@next` the tag, `pnpm update`
moves a locked dependency. pnpm 12 resolves a range to the newest version that is **not deprecated**, from
the `deprecated` field of the abbreviated packument; an exact deprecated version still installs.
`minimumReleaseAge` needs publish times, which the abbreviated packument has none of (nor has the public
registry's), so pnpm asks for the full packument too (a second `GET` with `Accept: application/json`); a
strict 5-minute policy refuses a package published seconds ago and its message names the exact publish time
Repsy served, the non-strict default installs it and records the exclusion.

**`unpublish`, `login`, `logout`.** `pnpm unpublish <pkg>@<ver>` works for an admin: the version leaves the
packument and its tarball is 404. Removing a version needs MANAGE (the ADMIN role, as in the panel), which a
deploy token never has, so a read-write token is refused (`401`, pnpm exits non-zero, the version stays;
RPS-1424) while its `deprecate` and `dist-tag` still work. pnpm has no `_rev` to send (a Repsy packument has none), so the PUT is
`/<pkg>/-rev/undefined`; it then also sends a `DELETE /<pkg>/-/<file>.tgz/-rev/undefined` **without the
repository path** (pnpm keeps only the registry's origin for this URL), a harmless 404, not asserted.
`pnpm login` first POSTs the web login `/-/v1/login` (404 in Repsy) and, with no terminal, stops with
`ERR_PNPM_LOGIN_NON_INTERACTIVE`; the prompt path needs a TTY the harness has no way to give (P3, as the
plan said). `pnpm logout` sends `DELETE /-/user/token/<token>`. For the token an `npm login` (couch flow) issued
it gets `200 {"ok": true}`, exits 0, and the token is refused from then on (RPS-1361, `commands.spec.ts`). For
the secret of a deploy token (what `tokenBinding` writes) the registry answers 403, pnpm **exits 1**
(`ERR_PNPM_LOGOUT_FAILED`) and the token keeps working: a deploy token is managed in the panel.
The 403 body is `{"error": "<why>", "msgId": "deployTokenNotRevocable"}` (RPS-1391): a deploy token is managed in
the panel, so a CI job that uses one should not run `pnpm logout`/`npm logout` (or should ignore the exit code). `npm logout`
exits non-zero (`E403`, and prints the `error` text) and keeps the token in `.npmrc`. With Basic `_auth`
(`username:password`) there is no token to revoke: `npm logout` stops with `ENEEDAUTH` and `pnpm logout` with
`ERR_PNPM_NOT_LOGGED_IN`, both before they call the registry (observed with the pinned clients, RPS-1391).

**Backend candidates found here** (new; not filed yet, the parent files them and replaces the `NCn` keys):

- **RPS-1360 (fixed)**: after `npm/pnpm deprecate <pkg>@<ver> ""` the packument still served `"deprecated": ""`. The
  existing deprecate cell tolerates that (`[undefined, '']`), but pnpm 12 treats a version that has the field
  at all as deprecated, so a range keeps skipping the un-deprecated version (`resolution.spec.ts`).
  Serving no field is what npm's own semantics ask for.
- **RPS-1361** (fixed): `DELETE /-/user/token/<token>` revokes the token of a login; a deploy token is refused
  (403) and can only be revoked in the panel (`commands.spec.ts`). The 403 explains itself in an npm-shaped `error` text (RPS-1391).

Still open and only observed, not asserted as fixed: RPS-1345 (RPS-1343, 1344 and 1356 to 1360 are fixed).

### Yarn classic (1.22.22, RPS-1330 PR 3)

`yarn-classic-client.ts` (`/opt/clients/yarn1/bin/yarn`, tag `@yarn-classic`) is registered in
`ENABLED_CLIENTS`, so every matrix cell above runs for it, plus `tests/npm-clients/yarn-classic/
publish-consume.spec.ts` (the 13-scenario catalog and the yarn-only cells). `--grep @yarn-classic`
selects all of it (36 tests including the version, config and network-seal smokes, about 19 s warm).

**What a user must configure (B11: the panel's npm instructions cover npm only).** The panel's
snippet (`npm config set registry <url>/<repo>/` and `//<host>:<port>/<repo>/:_authToken=<token>` in
`~/.npmrc`) is read by yarn 1 as it is, with **one addition it does not mention**:

| Need                                                                        | What yarn 1 does (probed)                                                                                                                                                                                                                       |
| --------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| registry, scopes, credentials                                               | read from `~/.npmrc` (`registry=`, `@scope:registry=`, `//host/repo/:_authToken=`, `:_auth=`); `--registry` works too. No `.yarnrc` needed                                                                                                      |
| **`always-auth=true`**                                                      | **required to read an unscoped package of a PRIVATE repository**: without it yarn sends no `Authorization` on the packument GET, gets 401 and says `Couldn't find package "<name>" on the "npm" registry` (H-3). A scoped package needs nothing |
| the auth key's path                                                         | matched exactly against the registry: `//host:port/<repo>/:_authToken` works (with or without a trailing slash on `registry=`); a host-level `//host:port/:_authToken` or another repository's key sends **nothing** (H-4)                      |
| publish                                                                     | `yarn publish <tarball>` (or none, from the directory); credentials from the same `.npmrc`, no prompt. With no token at all `--non-interactive` stops with "No token found" before sending anything                                             |
| `.yarnrc`                                                                   | only for `dist.tarball` (below) and `yarn config`; `--no-default-rc` must NOT be used, it makes yarn ignore every `.npmrc`, credentials included, and a `_authToken` line in a `.yarnrc` is not read                                            |
| `whoami`, `ping`, `search`, `deprecate`, `unpublish`, `audit` against Repsy | none exists (`yarn whoami` is taken for a script name); `yarn audit` always asks `https://registry.yarnpkg.com/-/npm/v1/security/audits`, even with `--registry`, so Repsy's audit endpoints (RPS-1329) are never used by yarn 1                |

So for yarn 1 the panel needs to say `always-auth=true` (for a private repository, unscoped packages)
and that the `_authToken` key must carry the repository path. `yarn login` is interactive only
(`Can't answer a question unless a user TTY`), which is not a way to sign in from a script either.

**How the harness runs it.** `.npmrc` in the isolated `$HOME` (`writeNpmrc`), `always-auth=true` unless a
binding says `alwaysAuth: false`, `--cache-folder` in that HOME, `--non-interactive`,
`YARN_IGNORE_PATH=1`, `NODE_OPTIONS=--no-deprecation`, no `packageManager` in a fixture. `yarn publish
<tarball>` reads the manifest from the `package.json` of the working directory and the bytes from the
tarball, so it runs in the package directory; it has no `--force` and no client-side "version exists"
check, so an override republish is just another PUT.

**Deviations from the plan and from PR 1** (each observed live):

- **`.npmrc` alone is enough for the registry.** PR 1 read `yarn config get registry` (which prints
  registry.yarnpkg.com) as "yarn ignores `.npmrc`'s registry"; that command reads yarn's own rc chain.
  `add`, `install` and `publish` use the npm registry object, which reads `.npmrc`. The `.yarnrc`
  renderer of PR 1 stays (and is exercised by `@publish` and `@scoped-publish`).
- **`--no-default-rc` + `--use-yarnrc` (the plan's flags) do not work with credentials**: with
  `--no-default-rc` yarn ignores every `.npmrc`, and credentials in a `.yarnrc` are not read. The client
  relies on the isolated `$HOME` instead (yarn walks up from the working directory, then `$HOME`; the
  temp directory has no rc above it).
- **`yarn publish` exits 0 and prints "Published." when the registry answers 401** (and 400 or 404):
  its `request` resolves those as `false`, a "soft rejection" `publish` never checks (`cli.js`). Only 403,
  409 and 5xx fail the command. Nothing is stored (asserted by the loop's `expectNothingStored`). The
  catalog loop got one optional hook for it, `ProtocolAdapter.knownClientExitDisagreement`, which
  replaces "a refused request fails the client" with the pinned quirk for exactly that side and outcome
  (a publish answered 401 with a credential sent; with none, yarn fails before sending). A consume is
  unaffected: an unauthorised packument GET fails `add` with exit 1.
- **An auth failure and a missing package read the same**: 401 on the packument (no credential, a wrong
  token, a host-level key) is reported as `Couldn't find package`. A 401 on a TARBALL fetch is retried
  three more times ("trouble with your network connection", about 12 s) before it fails (seen once with
  a tarball on another host than the registry, not asserted: it costs 12 s).
- **`dist.tarball` in a publish is built from yarn's own `registry` option**, so with the registry in
  `.npmrc` alone (default or scope) it names `registry.yarnpkg.com`
  (`http://registry.yarnpkg.com/<name>/-/<name>-<v>.tgz`, and for a scoped package `@scope/name/-/
@scope/name-<v>.tgz`, the scope repeated in the file name: H-5); only a `.yarnrc` registry makes it
  the repository. Since RPS-1333 the registry ignores it: the served `dist.tarball` is
  `<REPO_BASE_URL>/<repo>/@scope/name/-/name-<v>.tgz`, and the scoped install works
  (`@scoped-publish`, three configurations; the PUT is one `@scope%2fname` path segment, the attachment
  is named `@scope/name-<v>.tgz`). Before RPS-1333 every yarn 1 user without a `.yarnrc` would have been
  served that foreign host.
- **The packument is asked for in abbreviated form** (`Accept: application/vnd.npm.install-v1+json;
q=1.0, application/json; q=0.8, */*`, `User-Agent: yarn/1.22.22 npm/? node/v24.x linux x64`, no
  `npm-command`), so RPS-1356 (the abbreviated document drops `os`/`cpu`/...) is what yarn 1 reads, unlike
  npm 11.19 (H-9 is confirmed here). It still skips a `win32`-only optional dependency on linux (H-15
  refuted for yarn 1 too: the tarball's own manifest decides, and `yarn.lock` records no `os`).
  `yarn info` asks for the full document.
- **`yarn tag add` (RPS-1362, fixed)**, in `matrix/dist-tags.spec.ts` and `@tag`: yarn 1 only accepts an
  answer whose body has an `ok` field, and `PUT /-/package/<pkg>/dist-tags/<tag>` used to answer 200 with an
  EMPTY body, so it printed "Couldn't add tag" and exited 1 although the tag was set. The registry now
  answers `{"ok": true, "id": ..., "dist-tags": {...}}` and `yarn tag add` exits 0. `tag list` and `tag remove` work; `tag rm latest` and a tag on a missing version
  are refused by the registry (400), which yarn reports as a failure. Use the spellings `list`/`remove`
  (`ls`/`rm` warn that they are deprecated).
- **`yarn.lock`**: `resolved "<REPO_BASE_URL>/<repo>/<name>/-/<name>-<v>.tgz#<sha1>"` plus `integrity
sha512-...`, both from the packument (`@lockfile`); an override republish makes a frozen install fail
  with `Integrity check failed for "<name>" (computed integrity doesn't match our records ...)`, nothing
  installed.

**Hypotheses** (plan H-n): H-3 confirmed (unscoped GET carries no `Authorization`, scoped does; the
credential is per-registry). H-4 confirmed (exact repository path; see above). H-5 confirmed with the
nuance above (the URL yarn sends is not the repository's, and the registry normalises it). H-9 confirmed
for yarn 1 (abbreviated). H-14 confirmed. H-15 refuted. H-16/17 fixed by RPS-1333. H-17 (republish
pre-flight): yarn 1 has none, the request always reaches the server. H-19 confirmed (a `warning` line on
`add`).

**Backend gap found here**: **RPS-1362**, the empty dist-tag `PUT` answer above (fixed). Open backend tickets this client meets, asserted as observed: RPS-1356 (`matrix/
abbreviated-metadata.spec.ts`, and yarn asks for that document), RPS-1357 (`matrix/view.spec.ts`; yarn
adds no `_resolved`), RPS-1358 and RPS-1359 (`matrix/wire.spec.ts`).

### bun (1.3.14; RPS-1330 PR 5)

`bun-client.ts` is bun as an `NpmFamilyClient`, registered in `ENABLED_CLIENTS` (so every matrix cell
below is lit for it). Commands: `bun pm pack` + `bun publish <tarball>`, `bun add --no-save`, `bun install
[--frozen-lockfile]` (`bun.lock`, text), `bun info --json`, `bun pm whoami`, `bun audit --json`. bun has
no `dist-tag`, `deprecate`, `ping` or `search` command, so those capabilities are off; `viewCmd` and
`auditCmd` are off too, because `bun info --json` (the latest manifest plus `versions`, no
`dist-tags`/`time`) and `bun audit --json` (the bare advisory map) are not npm's document shapes: the
matrix cells that parse those shapes do not fit, and `bun/commands.spec.ts` covers both commands against
what bun does print. Config: env `BUN_INSTALL_CACHE_DIR`/`BUN_INSTALL` in the isolated HOME, `DO_NOT_TRACK=1`,
`NO_COLOR=1` (Playwright's workers set `FORCE_COLOR`, which bun honours over `NO_COLOR`; it no longer
reaches bun since the environment is a real allow-list, RPS-1364, so colour codes stay out of every message a
test matches on).

Three configurations, all exercised: `bunClient` reads `$HOME/.bunfig.toml` (the matrix column),
`bunfigOnlyClient` is the same with nothing else, `bunNpmrcClient` reads **only** `$HOME/.npmrc` (H-11).
`bunfig.toml` has no read-back command, so each is asserted by what crosses the wire. Facts probed on 1.3.14:

- bun reads `registry` + `_authToken` (Bearer) or `_auth` (Basic) from `.npmrc` alone, and a bunfig
  `[install]`/`[install.scopes]` `url` + `token` (Bearer) or `username`/`password` (Basic); both send it
  to the packument and the tarball. It asks for `Accept: application/vnd.npm.install-v1+json; q=1.0,
application/json; q=0.8, */*` (the ABBREVIATED packument) on an install and `application/json` for
  `bun info`, with `User-Agent: Bun/1.3.14` and no `npm-command`.
- **`bun publish` sends only a Bearer token, whatever the configuration.** A bunfig `username`/`password`,
  an `.npmrc` `_auth`, `username` + `_password`, all stop at `missing authentication (run bunx npm login)`
  before a request is made, and a password as `_authToken` is refused (401 `unable to authenticate`). A person
  with a Repsy password gets a token the way bun's hint says: the registry's couch login
  (`PUT /-/user/org.couchdb.user:<name>`) answers a Bearer JWT that bun publishes with. `bunClient.publish`
  does exactly that for a password binding (the catalog's `password-*` scenarios and every admin seed publish),
  so the catalog runs with no `expectBy*` override; installs still send the password as Basic.
- A republish needs no flag to reach the server (H-17): bun sends the PUT and the server decides (`override` /
  `no-override` in the catalog). `--tolerate-republish` does the opposite: bun GETs the packument first, warns
  `Registry already knows about version 1.0.0; skipping` and never sends the PUT (stored bytes untouched).
- **bun sends the registry credential to whatever host `dist.tarball` names** (H-16 refuted; the plan and the
  RPS-1333 note expected it to withhold it from another origin): with the registry configured as one address
  and the packument naming another, the tarball request to the other host and port still carries
  `Authorization: Bearer`. What keeps a credential at the registry is the registry always naming its own
  address (RPS-1333), not the client.
- A workspace member's `bun publish` needs a lockfile first (`bun install`; otherwise `Failed to resolve
workspace version`, before any request) and then rewrites `workspace:^` to `^1.2.3`, `workspace:~` to
  `~1.2.3`, `workspace:*` to the exact `0.4.0` and `catalog:` to the catalog's range; the stored manifest has
  plain ranges and a consumer of it resolves them from the same repository.
- `bun add`/`bun install` say nothing about a deprecated version (H-19 refuted for bun): only `bun info
<pkg>@<version> deprecated` shows the message. `matrix/deprecate.spec.ts` pins that per client
  (`SILENT_ON_DEPRECATED`).
- **RPS-1356 had a user-visible effect on bun (fixed)**: bun resolves from the abbreviated packument, which
  lacked `os`/`cpu`, so it installed an `os:["win32"]` optional dependency on linux (H-15 confirmed for bun). The
  same install with the request rewritten to the full packument (`wire-recorder.ts` `forwardHeaders`)
  skipped it; now both skip it (`bun/config.spec.ts`, `matrix/abbreviated-metadata.spec.ts`).
- `bun.lock` stores the absolute tarball URL and the `sha512` integrity of each package (H-13); a frozen
  install from it alone, in a fresh HOME and an empty cache, works; after an override republish it fails with
  `error: Integrity check failed for tarball: <name>` and installs nothing.
- Sealed network, success side: every bun test runs under the dead-proxy environment and the registry answers
  through `NO_PROXY`; `bun/config.spec.ts` also proves it is the only reason (the same install with `NO_PROXY`
  emptied fails `ConnectionRefused`). `bun` reaches the registry by `localhost` or `127.0.0.1`.
- `bun pm whoami` and `bun audit` work (RPS-1329): whoami needs a project (`package.json`) in the cwd and a
  credential (with none, bun stops client-side before any request, on a public repository too); audit sends
  one `POST /<repo>/-/npm/v1/security/advisories/bulk` (Bearer, 200) and prints `{}` (`No vulnerabilities
found` in text mode).
- `bun info --json` shows `dist.tarball` (the registry address, RPS-1333), `versions` and the latest
  manifest; `dist-tags`, `time` (ISO UTC and now) and `deprecated` are properties (`bun info <pkg> time
--json`). A bun publisher's manifest has no `_resolved`, and the packument no longer keeps `_attachments`
  (RPS-1357, fixed).

| Cell                                                   | bun result                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| ------------------------------------------------------ | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| catalog loop (15 scenarios, RPS-1716/1717)             | pass, no override; `@smoke`: `password-admin`. Password publishes go through the login token (above); `token-rw-any-username`'s own credential is likewise forced back to Bearer for `bun publish`'s HOME regardless of `preferBasic` (this file's `tokenHome`), since `bun publish` only ever sends a Bearer token -- the scenario's server-side assertion is still pinned by the raw probe, `bun add`/`install`/`whoami` render it as Basic (`_auth`) normally |
| 5b dependency graph, 5c lockfile + frozen (`bun.lock`) | pass; `@smoke`: the frozen install                                                                                                                                                                                                                                                                                                                                                                                                                               |
| 5d frozen install after an override republish          | pass: `Integrity check failed for tarball`                                                                                                                                                                                                                                                                                                                                                                                                                       |
| 6 dist-tags                                            | N/A (no command); publish `--tag`, `pkg@beta` install and `bun info <pkg> dist-tags` are in `bun/commands.spec.ts`                                                                                                                                                                                                                                                                                                                                               |
| 7 deprecate (as consumer)                              | pinned: bun prints nothing on install; `bun info <pkg>@<v> deprecated` shows it                                                                                                                                                                                                                                                                                                                                                                                  |
| 9 view / info                                          | N/A for the npm-shaped cell; `bun/commands.spec.ts` covers `bun info`                                                                                                                                                                                                                                                                                                                                                                                            |
| 2 whoami, ping, search                                 | whoami pass (admin password and deploy token); no ping/search command                                                                                                                                                                                                                                                                                                                                                                                            |
| 10 audit                                               | N/A for the npm-shaped cell; `bun/commands.spec.ts`: exit 0, `{}`, one bulk POST answered 200                                                                                                                                                                                                                                                                                                                                                                    |
| 11 workspace publish                                   | pass (`bun/commands.spec.ts`): the rewrites above                                                                                                                                                                                                                                                                                                                                                                                                                |
| 16 two repos, two scopes                               | pass with `[install.scopes]` (matrix) and with `.npmrc` scopes (`bun/config.spec.ts`): token A only to repo A, tarball GETs included                                                                                                                                                                                                                                                                                                                             |
| 17 `dist.tarball` host                                 | pass (RPS-1333); plus the pin that bun sends credentials to another origin                                                                                                                                                                                                                                                                                                                                                                                       |
| 18 abbreviated packument                               | RPS-1356 fix: bun skips the `os:["win32"]` optional dependency                                                                                                                                                                                                                                                                                                                                                                                                   |
| 19 wire trace                                          | pass: abbreviated `Accept`, `Bun/1.3.14`, Bearer/Basic on packument and tarball; RPS-1358/1359 fix                                                                                                                                                                                                                                                                                                                                                               |

Backend finding from bun, **RPS-1363 (fixed)**: the tarball download was
answered `Content-Disposition: inline;filename=f.txt` (a fixed made-up name, Spring's
reflected-file-download guard) instead of `<name>-<version>.tgz`; seen on every tarball request in
`bun add --verbose`, asserted raw in `bun/commands.spec.ts` (now `attachment; filename="<name>-<version>.tgz"`). No client depended on it.

Harness note found while doing this, fixed by RPS-1364: `sealedEnv()` is documented as an allow-list that
never carries the runner's own environment, but `exec.ts`'s `run()` called `execa` with its default
`extendEnv: true`, so the runner's variables (including `REPSY_ADMIN_PASSWORD`, `FORCE_COLOR`,
`YARN_VERSION` and `NPM_CLIENTS_*`) were merged into every client's environment (`sealedEnv`'s own keys won).
`RunOptions` now has `extendEnv` (default `true`, so every other runner is unchanged) and every npm-family
call goes through `runSealed()` (`config.ts`), which passes `false`; `sealed-env.spec.ts` runs a `node -p`
package script under each client and asserts that a sentinel set in the worker, `REPSY_*`, `NPM_CLIENTS_*`,
`FORCE_COLOR` and `YARN_VERSION` are absent from its environment and that `HOME` is the isolated one.

### yarn berry (4.18.1, RPS-1330 PR 4)

`src/clients/npm-family/yarn-berry-client.ts` drives `/opt/clients/yarn4/bin/yarn` (`@yarnpkg/cli-dist`, no
corepack) by absolute path in the sealed environment, with `YARN_IGNORE_PATH=1`. It is in
`ENABLED_CLIENTS`, so every matrix cell above runs for it; `./run.sh test --protocol npm-clients --grep
@yarn-berry` runs the berry-tagged ones (46 tests: the 13 catalog scenarios, the matrix cells and the
berry-only specs; the berry consumer cell inside the npm-tagged `matrix/deprecate.spec.ts` only runs with
the whole project). `createYarnBerryClient({ nodeLinker, hardenedMode, minimalAgeGate })` builds the
`.yarnrc.yml` variations the berry-only tests use; `yarnBerryClient` is the node-modules default.

How it is driven, and why (all probed live):

- **Config is `.yarnrc.yml`** (`writeYarnBerryRc`), written into the work directory; berry reads no
  `.npmrc` at all (`install-modes.spec.ts` gives it a complete `.npmrc` and it still asks
  registry.yarnpkg.com). Default binding: `npmRegistryServer` + `npmAuthToken` (sent as `Bearer`) or
  `npmAuthIdent` (`Basic`); a scoped one is an `npmScopes` entry, which needs `npmPublishRegistry` too:
  without it `yarn npm publish` of a scoped package goes to registry.yarnpkg.com, not to the scope's
  `npmRegistryServer`.
- **Project root.** Berry takes the nearest `yarn.lock` walking up (else the top-most `package.json`), and
  refuses a package directory that is not part of that project ("The nearest package directory ... doesn't
  seem to be part of the project"). `prepare` puts an empty `yarn.lock` and a `package.json` in `work`, and
  every package to publish gets an empty `yarn.lock` of its own, so it is its own project.
- **`yarn npm publish` (H-8, confirmed).** Berry has no `publish <tarball>`: it packs the project itself and
  throws an Internal Error ("This package doesn't seem to be present in your lockfile; run yarn install")
  unless the project was installed first, so `publish` runs `yarn install` in the package directory (a
  package with dependencies resolves them from the same repository). Its pack is deterministic: the tarball
  the registry stores is byte-identical to `yarn pack`'s. The pack leaves out `yarn.lock`, `.yarnrc.yml`,
  `.pnp.cjs`, `.pnp.loader.mjs`, `.yarn/install-state.gz`, `node_modules` (asserted), but **does include a
  `.npmrc`, a `.env` and `.yarn/cache/`** if the package directory has them (probed, not asserted: a
  client property, not the registry's). There is no client-side republish check: a plain
  `yarn npm publish` of an existing version sends the PUT (Repsy's default `allowOverride` accepts it);
  `--tolerate-republish` reads the packument first and skips ("Registry already knows about version").
- **`npmAlwaysAuth` (H-7, confirmed).** Every binding is always-auth unless it has no credential (an
  anonymous one gets YN0033 with `npmAlwaysAuth: true`) or says `alwaysAuth: false`. Without it an unscoped
  read of a private repository is anonymous (`YN0041 Invalid authentication (as an anonymous user)`, the
  packument GET carries no `Authorization` and is a 401), while a scoped read still sends the Bearer token
  on the packument and the tarball. `yarn npm whoami` sends it regardless.
- **`unsafeHttpWhitelist` (H-6, confirmed).** Berry refuses plain http, `localhost` included
  (`YN0081 Unsafe http requests must be explicitly whitelisted`); the rendered config lists the registry
  host (a remote http deployment needs it too).
- **`npmMinimalAgeGate` (new).** Berry 4.18's default is 1440 minutes: a version published less than a day
  ago is "quarantined" (`YN0016 All versions satisfying ... are quarantined`), so a freshly published test
  package cannot be installed. The rendered config sets it to `"0"` for the registry AND for every scope
  (a scope's own default does not inherit the global one). It reads the packument's `time`, so a wrong time
  zone (plan B5) would show here; the stack's is correct.
- **Wire (H-9 refuted for berry).** It sends **no `Accept` header** on a packument GET, so it is served the
  full document (with RPS-1357's `_attachments`), and identifies itself as `got (https://github.com/sindresorhus/got)`,
  no `npm-command`. The plan expected the abbreviated document.
- **Tarball URL (H-9).** Berry builds `<registry><name>/-/<bare name>-<version>.tgz` itself and records the
  packument's `dist.tarball` as `__archiveUrl` in `yarn.lock` only when it differs. With RPS-1333 it never
  does for a Repsy repository at its own address: unscoped it is byte-identical (scheme included); scoped
  Repsy serves `@scope/name/-/name-1.0.0.tgz` while berry fetches `@scope%2fname/-/name-1.0.0.tgz`, and berry
  counts both spellings as conventional. When the consumer reaches the registry by another host, berry records
  `__archiveUrl=<encoded packument URL>` for every package and fetches the tarball from THAT origin
  **with the configured registry's credential** (the private repository's tarball answers 401 without it and
  the install succeeded; the recorder never sees the tarball GET). With RPS-1333 the packument no longer names
  a foreign origin, so this is documented, not asserted as a leak.
- **Deprecation (H-19 refuted for berry).** The registry serves `deprecated` (`yarn npm info -f deprecated`),
  but neither `yarn add` nor `yarn install` prints anything about it.
- **Commands.** `yarn npm tag list <pkg>` prints a tree, `yarn npm tag remove <pkg> latest` is refused by berry
  itself ("The 'latest' tag cannot be removed", no request), a tag on a missing version reaches the server
  (400). `yarn npm whoami` prints `YN0000: <name>`. `yarn npm audit` (`--json` prints nothing for a clean
  tree, so the client runs it plain) asks `POST /-/npm/v1/security/advisories/bulk` (RPS-1329), answered 200.
  `yarn npm info --json` needs `-f` for a stable subset. `yarn npm login` is interactive and `--web-login` did not
  return within two minutes (it waits for input), so login is not covered (row 2b).
- **PnP (5e).** `nodeLinker: pnp`: no `node_modules`, `.pnp.cjs`, the marker is read with `yarn node -p`
  through `require.resolve`; PnP is strict, a transitive dependency is not visible from the root project.
- **Hardened mode (5f).** A frozen install from a lockfile with `enableHardenedMode: true` re-queries the
  packument of every locked package (recorder: `GET /<repo>/<app>`, `GET /<repo>/<lib>`) before the tarballs;
  plain mode fetches tarballs only.
- **Workspaces (row 11).** `yarn workspaces foreach -A --no-private --topological npm publish` rewrites
  `workspace:^` to `^1.2.3` in the packument and in the tarball's `package.json`, and a consumer installs the
  app with its library.
- **Output.** `enableColors: false` and `enableHyperlinks: false` in the rendered config, otherwise berry wraps
  URLs and numbers in escape sequences that break substring assertions.

No new backend candidate came out of berry: it hits RPS-1357 (full packument on every read), RPS-1359 and,
through the shared cells, RPS-1356/RPS-1358 as pinned above.

### Deno (2.9.7, consume-only; RPS-1486)

Deno 2 installs npm packages (`deno install npm:<pkg>@<version>`, or the dependencies of a `package.json`) and
has no npm `publish`, so it is a **consume-only** client: `denoClient` (`src/clients/npm-family/deno-client.ts`)
is in `ENABLED_CLIENTS` (the sealed-env and version specs use it) with every capability off, because the matrix
cells publish with the client under test. Every package a Deno cell consumes is published by `npmClient`. Its
own cells are `tests/npm-clients/deno/`: `publish-consume.spec.ts` is the 15-scenario catalog (RPS-1716/1717
added `token-rw-any-username`/`republish-without-keywords`) with
`npmFamilyAdapter(npmClient, denoClient)` (`npm[deno] > ...`; `npmFamilyAdapter` gained an optional second
argument, the consumer, whose label and tag name the tests), `consume.spec.ts` the graph, the lockfile, the
override that breaks it and the age gate, `config.spec.ts` the credential kinds and scopes on the wire.
`./run.sh test --protocol npm-clients --grep @deno` runs them (about 25 tests, 13 s).

Probed against 2.9.7 (H24, H25 of the plan, and what came with them):

- **Configuration is `$HOME/.npmrc`**, the same file npm reads, so `writeNpmrc` is all there is: `registry=`,
  `@scope:registry=`, the path-scoped `:_authToken=` (Bearer) and `:_auth=` / `:username=`+`:_password=` (Basic).
  H25: a deploy token works both as `_authToken` (Bearer) and as `_auth` of `<username>:<token>` (Basic), and the
  admin password as `_auth`; credentials go only to the repository they belong to (two-repository cell), and
  Deno sends none to another origin: a tarball whose `dist.tarball` names another host is fetched without
  (probed by hand; the registry always names its own address, RPS-1333).
- **`DENO_AUTH_TOKENS` does not authenticate to an npm registry.** Deno sends the token with its first
  packument request (a 200) and asks the next ones, and the tarball, with no `Authorization`: 401, `Bad
response: 401`. Deno's behaviour, not the registry's; pinned in `config.spec.ts` so a Deno that fixes it
  shows up. Configure `.npmrc`.
- **H24: the abbreviated packument is asked for and served**: `Accept: application/vnd.npm.install-v1+json;
q=1.0, application/json; q=0.8, */*` (bun's and yarn classic's), `User-Agent: Deno/<version>`, and the
  registry answers 200 with the abbreviated document. That holds with the age gate off:
- **`minimumDependencyAge` (Deno 2.9, 24 h by default) blocks a version published minutes ago** (`error: Could
not find npm package ... A newer matching version was found, but it was not used because it was newer than
the specified minimum dependency date`) and makes Deno ask for the FULL packument (`Accept: */*`, it needs
  `time`). Every test publishes seconds before it consumes, so `add`/`install` pass
  `--minimum-dependency-age=0`; the gate has its own cell. A frozen install from a lockfile is not subject to it.
- **`deno.lock` (v5)** records each package's `integrity` (sha512) and its `tarball` URL; `deno install --frozen`
  from `package.json` + `deno.lock` alone, in a fresh HOME and cache, reproduces the install, and after an
  override republish it stops with `Tarball checksum did not match what was provided by npm registry`.
- **A 401 reads as "not found".** With a missing or wrong credential Deno prints `npm:<pkg> was not found` (exit
  1), the same words as for a package that does not exist; the catalog's negative scenarios assert the exit code.
- The layout: `node_modules/<name>` is a symlink into `node_modules/.deno/<name>@<version>/node_modules/<name>`
  and only the project's own dependencies get one (a transitive dependency is read from `.deno/`).
- The network seal is `HTTP_PROXY`/`HTTPS_PROXY` (Deno honours them and `NO_PROXY`); its message for a refused
  connection is the bare `was not found` above, so `sealed-network.spec.ts` turns on `DENO_LOG=hyper_util=debug`
  and asserts the connection to the dead proxy in the log. `deno task <script>` is Deno's `run`, used by
  `sealed-env.spec.ts` to prove no runner variable reaches a client's scripts.

**TLS stack: not wired yet.** Deno's own trust knobs are `DENO_CERT=<ca.pem>` (or `--cert`) and `DENO_TLS_CA_STORE`; it
was not probed whether it also honours the variables `TRUST_VARIABLES` (`src/clients/client-env.ts`) copies for the other
npm-family clients. Against the TLS stack ("TLS stack") Deno therefore needs `DENO_CERT` pointing at the generated CA:
`sealedEnv` does not pass it and the `tls` overlay does not set it for this runner. The `npm-clients` runner is not part
of the TLS smoke, so nothing runs Deno against https today; wiring it is a follow-up of that part.

## Credential invalidation (RPS-1481)

`tests/maven/credential-invalidation.spec.ts` (real `mvn deploy`) and `tests/npm/credential-invalidation.spec.ts`
(real `npm publish`) register the same four tests from `src/scenarios/credential-invalidation.ts`. A successful
deploy with the credential comes first, so that the Basic-auth cache (`VerifiedPasswordCache`, keyed by user,
password and stored hash) is warm and what is proved is invalidation, not a cold miss. Then the credential stops
being valid and a deploy with it must be refused at once:

| Event                                                                        | Old credential | Replacement               |
| ---------------------------------------------------------------------------- | -------------- | ------------------------- |
| `PATCH /api/profile/password` as the user (`PanelBackend.changeOwnPassword`) | refused        | the new password deploys  |
| `DELETE /api/users/{id}` as admin                                            | refused        | none                      |
| deploy token revoked                                                         | refused        | none                      |
| deploy token rotated                                                         | refused        | the rotated token deploys |

"Refused" means the real client exits non-zero, the raw probe of the same credential (`adapter.publish`) answers 401
(not 403 or 404), and an admin sees nothing of the refused version stored. `--grep "credential invalidation"`
selects them, one test per protocol carries `@smoke`.

**The user is the target's own `user-password` credential of the test's repo.** The password and the deleted-user tests
(and the login-token tests below) take their user from `seedInvalidationUser(seeder, repo.name, repoType)`, which asks
`PanelBackend.seedUserCredential` like every catalog scenario does (RPS-1481): on Repsy OS a plain `USER` account (it may use
any repo), on Repsy Cloud a collaborator tenant with a read/write grant on that repo. A tenant that was only registered
(`seeder.createUser()`) has no grant there, so its first deploy and its `npm login` were a `401` for a reason that is not the
one under test. The helper returns the account's `id`, `username` and `password`: the id is the credential's optional `userId`
(`MaterializedCredential.userId`, set by `OsPanelBackend`) or, when a backend leaves it out, looked up by the exact username
through `PanelBackend.listAllUsers({ q })` (Cloud's list answers the tenants that backend registered, its id is the username).
A target that cannot seed the credential (`UnsupportedPanelOperation`, or neither roles nor repo users) skips the test with the
reason. A user that neither deploys nor logs in (the "other user" of a password change, the successor of a reused username)
stays a plain `seeder.createUser()`. `skeleton/credential-invalidation-seed.spec.ts` proves it against a Cloud-shaped fake:
the real tests run in an inner run against a registry that answers `401` to a user without a grant, and fail when the scenario
goes back to `seeder.createUser()`. The admin `reset-password` test is `@cloud-skip` (an OS admin route).

### Login tokens (RPS-1552)

A protocol JWT a user logged in with (Docker `/v2/token`, the token `npm login` stores, the Cargo `/me` token)
carries the user's `token_version` as its `tv` claim, and every request compares it with the user row it reads
anyway. A password change (own or an admin's reset), a username change and an admin edit that renames move the
version on, so the token ends at once instead of when it expires (30 minutes; npm 90 days). Before RPS-1552 a
Docker token minted before `PATCH /api/profile/password` still started a blob upload (202) until it expired.
`registerLoginTokenInvalidation` (same file) pins it per protocol with raw HTTP and the stored token, because a
real docker client exchanges its Basic credentials again for every operation and never holds a stale one:

- `tests/docker/credential-invalidation.spec.ts`: `POST blobs/uploads/` with the `/v2/token` JWT
  (`rawStartUploadWithToken`, which builds its URL with `v2RepoUrl`, so it reaches
  `/v2/<owner>/<repo>/<image>/...` on an owner-scoped registry: without the owner segment the probe was a `404`,
  and a dead session could not read as one, RPS-1520).
- `tests/npm/credential-invalidation.spec.ts`: the real `npm publish` with the login token as `_authToken` (refused,
  nothing stored, and the new login publishes). The raw-request cases are `ProtocolJwtTokenVersionIT` since
  RPS-2738 (`rawTests: false`).
- Cargo: the sparse-index read with the `/me` token is `ProtocolJwtTokenVersionIT` too; the e2e spec keeps only
  the bare-token renewal.

Each registers up to four raw tests: the password change ends the token (`401`, "Session expired.", the same answer as an expired
token and not counted against the client like a wrong password) and a new login works; an admin
`reset-password` ends it; another user's password change leaves it alone; a deploy-token JWT is not tied to any
user (it is checked against its token row) and survives a password change. `--grep "login token invalidation"`
selects them. A token minted before the release that added the claim has none and is accepted until it
expires (the backend IT `ProtocolJwtTokenVersionIT` covers that grace; the e2e stack only mints new ones).

## Cargo runner

`runners/cargo.Dockerfile` copies a pinned Rust toolchain (`rust:1.98.1-slim-bookworm`, latest
stable per the Rust blog, `-slim`: the toolchain stage has no gcc; the final stage adds `gcc` and
`libc6-dev` for `cargo install`, see "Cargo install, add and login") in from that official image's
`/usr/local/{rustup,cargo}` directories rather than installing it by hand — `/usr/local/cargo/bin/
{cargo,rustc}` are rustup proxies that resolve the real toolchain via `RUSTUP_HOME` at run time, so
both directories have to come along, not just the proxies. `clients/cargo.ts` renders
`src/packages/cargo/{Cargo,lib,consumer-Cargo,config}.template.*` into a per-invocation isolated
work directory (`clients/exec.ts`) and runs the real `cargo` binary:

- **`publish`**: `cargo package --no-verify --offline` (deterministic, no network — pre-packages the
  crate so a raw-probe body exists even when the real `cargo publish` never gets far enough to
  produce one itself, e.g. an auth failure refuses the client before it packages anything) followed
  by `cargo publish --registry repsy --no-verify`. `--no-verify` is deliberate on both: verifying
  builds the crate, which needs `rustc` and a linker — a build is the toolchain's concern, not the
  registry's, and this harness's crates are dependency-free and never need to actually compile.
  `CARGO_PUBLISH_TIMEOUT=30` bounds cargo's own post-publish index poll (default 60s) — confirmed
  live, an underscore-named crate's poll resolves on its first attempt (well under a second). A
  hyphenated crate's poll used to burn the whole 30s window before RPS-1212 was fixed (see "H2"
  below); now it also resolves on its first attempt, so nothing here relies on the longer default
  any more — the lower bound is kept as a safety margin, not because anything still needs it.
- **`resolve`**: a fresh, separate work directory (fresh `CARGO_HOME` too) with a minimal consumer
  crate (`[dependencies] <name> = { version = "=<version>", registry = "repsy" }`, an empty
  `src/lib.rs` — cargo refuses a package with no targets at all) and a plain `cargo fetch`. The
  downloaded `.crate` lands at `<CARGO_HOME>/registry/cache/<registry-hash>/<name>-<version>.crate`;
  `cargo fetch` itself verifies its sha256 against the index `cksum`, so a mismatch fails the client
  too, before this harness's own comparison ever runs.
- **`.cargo/config.toml`** (rendered into the work directory, not `CARGO_HOME`'s own global config —
  cargo looks upward from its cwd for this file): `[registries.repsy] index =
"sparse+<repoBaseUrl>/<repo>/"` (the trailing slash is mandatory) plus an explicit `[registry]
global-credential-providers = ["cargo:token"]`.
- **Token delivery**: the credential is delivered ONLY via the `CARGO_REGISTRIES_REPSY_TOKEN` env
  var (never written to a credentials file, never on the command line — nothing for `exec.ts`'s
  redaction to miss). Cargo's `cargo:token` provider sends that env var's value **verbatim** as the
  `Authorization` header, with no `Bearer`/`Basic` prefix of its own; `CargoAuthPreProcessor
.normalizeAuthHeader` on the server prefixes it with `Bearer ` unless it already starts with
  `Basic `/`Bearer `. That is what makes a `password`-kind credential expressible through cargo's
  single "token" concept at all: `cargoAuthHeader`/`cargoToken` (`cargo-raw.ts`) send `Basic
<base64(user:pass)>` as that literal env var value for a real user/admin password — confirmed live,
  not just from the Cargo source citation (`crates-io/lib.rs`'s `check_token` accepts a space
  character, RFC 9110 field-value ASCII, so a Basic header is a syntactically legal cargo token, and
  the server dispatches it to `handleBasicAuth` unchanged since it already starts with `Basic `). A
  `token`-kind credential (a deploy token, what the panel's own cargo docs tell users to `cargo
login` with) is sent raw, with no prefix at all.
- **The publish-side raw probe is NOT a re-PUT of the version the client just published** (unlike
  maven's POM re-PUT and npm's tarball re-PUT): cargo's publish route has no override rule at all
  (confirmed live, see "H1" below — every duplicate-version PUT is refused unconditionally), so
  re-sending the just-published version would always come back `rejected`, never `ok`, breaking
  every scenario whose publish is supposed to succeed. Instead: a non-redeploy scenario probes a
  **prerelease sibling**, `<version>-probe` (accepted — semver orders a prerelease below its bare
  version, so it never disturbs `max_version` and an `=<version>` consumer never resolves to it,
  confirmed live); a redeploy scenario (`reuseCoordinates`, `no-override`/`override`) re-PUTs the
  EXACT version the client just attempted — precisely what a real client would have hit had it not
  refused client-side first (see "H1" below for what that then proves about storage).
- **The consume-side raw probe** is a sparse-index `GET`, deliberately never the crate download,
  mirroring npm's packument-GET reasoning: every consume expectation in the catalog is an authn/authz
  outcome, and an index GET never touches the (possibly storage-corrupted, "H1" below) `.crate`
  bytes.
- **Fingerprint** (`ProtocolAdapter.fingerprint`/`expectNothingStored`): scoped to the one crate a
  scenario's publish targets, like npm's — the served sparse index's own hash (`undefined` when the
  crate does not exist at all) plus every listed version's downloaded `.crate` content hash, read
  with `cargo-raw.ts`'s `rawGetIndex`/`parseIndex`/`rawDownload`, not the panel API.
- **Underscore-only crate names** (`cargoAdapter.packageName`, `cargo-raw.ts`'s `crateName`): the
  catalog loop deliberately never uses a hyphenated name — see "H2" below for why.

```bash
./run.sh test --protocol cargo
```

### Scenario mapping onto the shared catalog

Every catalog scenario that is not maven-restricted applies to cargo unchanged, with the same
`unauthorized`/`ok` buckets as maven and npm (`ProtocolAuthService`/`CargoAuthPreProcessor` share the
same throw-on-any-auth-failure shape), EXCEPT the override pair, which cargo has no rule for at all:

| scenario (shared catalog)                                                                             | real status observed        | note                                                                                                                                                                                                      |
| ----------------------------------------------------------------------------------------------------- | --------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `no-override` (2nd publish, `allowOverride:false`)                                                    | `400 rejected`              | `CargoCrateService.checkExistsVersion` throws unconditionally — `allowOverride` is never read by the protocol at all (`expectByProtocol: { cargo: { publish: 'rejected' } }`, `catalog.ts`)               |
| `override` (2nd publish, `allowOverride:true`)                                                        | `400 rejected`              | deliberately still `rejected`: this is exactly what the scenario pins — `allowOverride: true` does NOT make cargo accept a version override                                                               |
| `token-ro` publish                                                                                    | `401 unauthorized`          | same as maven/npm: `ProtocolAuthService.authorizeDeployToken` throws the plain `UnAuthorizedException`, not a distinct "forbidden"; the client fails at its own index-query preflight before ever PUTting |
| `token-expired`/`token-revoked`/`token-rotated-old`/`token-other-repo`/`wrong-password`/`anonymous-*` | `401`, all                  | fails at the client's OWN preflight index GET (`config.json` is unauthenticated even on a private repo, but the index GET that follows needs the token) before any publish PUT is ever sent               |
| everything else (`password-admin`, `token-rw`, `anonymous-public`, ...)                               | matches the shared `expect` | unchanged from maven/npm                                                                                                                                                                                  |

`registry-rules.spec.ts` additionally pins an invalid/int-overflowing version string at `400` with a
`"not a valid semver format"` detail (`CrateUtils.validateVersion`, semver4j 3.1.0 — the same library
version, and the same Java-`Integer` overflow reasoning, as npm's correction #3; this is why
`coordinates.ts`'s `boundedSemverVersion` is shared between the two adapters), and `config.json`'s
own `dl`/`api`/`auth-required` shape.

### H1 (RPS-1124, fixed): a refused duplicate publish used to corrupt storage

`AbstractCargoProtocolFacade.publish` used to write the `.crate` bytes to storage
(`FileSystemStorageStrategy.write`, `TRUNCATE_EXISTING` — overwrites whatever was already there) and
append an index line to a storage-only index FILE **BEFORE** calling `CargoCrateService.publish`,
where the duplicate-version check (`checkExistsVersion`) lives. When that check threw, the DB
transaction rolled back but the storage write had already happened. Live evidence at the time
(`tests/cargo/registry-rules.spec.ts`):

```
seed publish (bytesA)                              -> 200
download after seed                                 -> 200, equals bytesA
duplicate publish (bytesB, allowOverride: false)    -> 400 "this crate version already exists in this registry"
served (DB-backed) sparse index after the duplicate -> unchanged (still bytesA's cksum)
download after the duplicate                        -> 200, equals bytesB, NOT bytesA   (before the fix)
```

**Fixed** by RPS-1124 (#507: the version rows are written first, in one transaction, and the crate
file only afterwards). The download after a refused duplicate is now bytesA again, and
`registry-rules.spec.ts`'s override test and the catalog loop's `no-override`/`override` scenarios
(`adapter.expectNothingStored`) assert that for real. `cargoAdapter` no longer sets
`knownPublishSideEffect`; the hook itself stays in `scenarios/adapter.ts`/`scenarios/loop.ts`
(the publish-side analogue of npm's old `knownConsumeFailure`) for the next such bug.

### H2, confirmed live: the sparse index serves a crate under its normalised name (RPS-1212)

`CrateUtils.normalizeCrateName` (lower-case, `-` -> `_`) is applied both when a crate is stored
(`CargoCrateService.publish` stores the crate row and its index row under the normalised name)
and whenever it is looked up by name (`getIndexEntries`/`findCrate` normalise their own `name`
argument before querying) — so a raw HTTP GET of a hyphenated crate's sparse index, by EITHER its
hyphenated or its normalised spelling, answers `200` with the SAME entry, whose own `"name"` field
always says the normalised spelling. A real `cargo publish` of a hyphenated name still exits 0 (its
own post-publish index poll looks the crate up by the exact name it sent, and the server-side lookup
normalises that too, so the poll does find an entry) — but slowly: confirmed live, ~30s (the full
`CARGO_PUBLISH_TIMEOUT` window) instead of well under a second for an underscore-only name, before
falling back to a "timed out waiting for ... to be available" WARNING (not a failure). A real `cargo
fetch` of that same hyphenated name, however, does NOT trust the file location the way the raw probe
does: it cross-checks the served entry's own `name` field against the dependency name it declared and
refuses outright — confirmed live:

```
cargo publish (crate "e2e-<runid>-hyphen")  -> exit 0 (slow: ~30s post-publish poll timeout)
raw index GET (hyphenated spelling)         -> 200, "name":"e2e_<runid>_hyphen"
raw index GET (normalised spelling)         -> 200, "name":"e2e_<runid>_hyphen" (same entry)
cargo fetch (dependency "e2e-<runid>-hyphen") -> exit 101, "error: no matching package named
                                                  `e2e-<runid>-hyphen` found"
```

This is why the catalog loop's own crate names are underscore-only (`cargoAdapter.packageName`,
`cargo-raw.ts`'s `crateName` — never `scenarios/coordinates.ts`'s hyphenated `slugify`): a hyphenated
name used to round-trip through the loop under a spelling the server itself never agreed to serve
back. Filed as **RPS-1212**.

**Fixed**: `CargoCrateConverter.toCrateIndexEntry` now maps the served entry's `name` from
`CargoCrate.originalName` (already persisted at publish time, unused by the converter until now)
instead of the normalised lookup key. Lookup stays spelling-insensitive (both the hyphenated and the
normalised spelling still answer `200`), but the served entry's identity is now stable and always
names the spelling the crate was actually published under. `cargo publish` of a hyphenated crate now
confirms on its first post-publish poll (no more ~30s stall), and `cargo fetch` resolves it instead
of refusing with "no matching package". `tests/cargo/publish-consume.spec.ts`'s dedicated real-client
test and `tests/cargo/registry-rules.spec.ts`'s raw-HTTP test both assert this directly now (the
`test.fail()` pins are gone).

### Cargo protocol-specific suite (steps 5b/5c, RPS-294)

`tests/cargo/protocol-specific.spec.ts`, ported from `repsy-cloud`'s own e2e harness (read-only
reference material, never a target this repo modifies) into real `cargo` binaries + hand-built
`World`-less crate layouts, exactly this harness's own conventions — never that harness's own `npx
tsx subprocess`/`shelljs` structure. "Cargo A" (step 5b: `library/test.ts`'s yank/unyank/search parts,
`checksum/test.ts`, `multi_version/test.ts`) uses a fresh `token-rw` deploy-token credential built by
hand around `cargo.publish(world)`; "Cargo B" (step 5c: `dependency_tree`/`platform_deps`/`workspace`)
adds crates with real inter-crate dependencies, published with the real `cargo publish` binary
directly (no `cargo.publish(world)`/`packageCrate()` — see below). Every crate/workspace-member name
in this file is underscore-only, routing around RPS-1212 above by construction rather than
re-tripping it.

- **Yank/unyank** (`DELETE`/`PUT /<repo>/api/v1/crates/<name>/<version>/(yank|unyank)`,
  `AbstractCargoYankProtocolMethodHandler`, `permission: WRITE`): confirmed live with the real `cargo
yank`/`cargo yank --undo` binaries — both exit `0`, the served sparse-index entry's `yanked` field
  flips accordingly, and a **yanked** crate's `.crate` bytes are still downloadable afterwards
  (`AbstractCargoDownloadProtocolMethodHandler` has no yanked check at all) — matching real Cargo
  semantics: yank affects fresh dependency resolution only, never a download of an already-pinned
  version. A read-only deploy token's yank attempt is refused with a real, live `401 unAuthorized`
  (both the real client and a raw probe) — the documented `permission: WRITE` is actually enforced.
- **Search** (`GET /<repo>/api/v1/crates?q=<query>`, `AbstractCargoSearchProtocolMethodHandler`,
  `permission: READ`): confirmed live with the real `cargo search --registry repsy` binary — exit `0`,
  stdout lists the crate, and the raw envelope (`{"crates":[...],"meta":{"total":N}}`) matches.
- **Owners**: `GET/PUT/DELETE /<repo>/api/v1/crates/<name>/owners` used to be one handler
  (`CargoOwnersProtocolMethodHandler` — defined directly in `repsy-backend`, unlike every other cargo
  route, which extends a shared abstract class in `repsy-protocols/cargo`) answering **every** owners
  request, even a GET, with a FIXED body
  (`{"ok":true,"msg":"Ownership is managed at the repository level in this registry"}`) and
  `permission: WRITE` even for the GET (which also meant `getProperties()` omitted `writeOperation`,
  so PUT/DELETE skipped authentication entirely on a public repo). There was no `users` array at all,
  so a real `cargo owner --list --registry repsy <crate>` failed client-side ("missing field `users`",
  exit `101`) even though the raw HTTP GET itself succeeded (`200`) — confirmed live, filed as
  **RPS-1239**.

  **Fixed**: the route is split into `CargoOwnersListProtocolMethodHandler` (GET,
  `permission: READ`) and `CargoOwnersModifyProtocolMethodHandler` (PUT/DELETE, `permission: WRITE`,
  `writeOperation: true`). GET now answers the crates.io `{"users": [...]}` shape with a repo-level
  synthetic owner (`{"id":0,"login":"<repoName>","name":"Ownership is managed at the repository level
in this registry"}"}`, since Repsy has no ownership model finer than the repository); PUT/DELETE
  keep the original `{"ok":true,"msg":"..."}` body, but are now real write operations that
  authenticate even on a public repo — a permission-narrowing behavior change on what was previously
  an (unauthenticated, no-op) "working" path. A real `cargo owner --list` now succeeds.

- **Index `cksum` / multi-version**: confirmed live that a crate's served sparse-index `cksum` equals
  the sha256 of the raw-downloaded `.crate` bytes (and the adapter's own publish hash), and that two
  versions of one crate coexist independently — distinct `cksum`s, distinct downloaded bytes, both
  present in the index simultaneously.
- **Real inter-crate dependencies need an ONLINE `cargo publish`, not `packageCrate()`'s offline
  `cargo package`**: `clients/cargo.ts`'s own `packageCrate()` runs `cargo package --no-verify
--offline` for the catalog loop's dependency-free marker crate — confirmed live that this FAILS
  ("no matching package named ... found ... offline mode ... can sometimes cause surprising
  resolution failures") the moment a crate declares a real dependency on another crate already
  published to the same repo. A plain `cargo publish --registry repsy --no-verify --allow-dirty`
  (online, no separate `cargo package` step at all) resolves the dependency against the registry and
  succeeds. `tests/cargo/protocol-specific.spec.ts`'s own `publishRealCrate()` helper uses this form
  directly — `clients/cargo.ts` itself is untouched (the catalog loop's own dependency-free path never
  needed to change).
- **Dependency tree** (leaf → mid → root, each declaring a Repsy-registry dependency on the previous):
  confirmed live that publishing leaf-first works end to end, and that a same-registry dependency's
  served `deps` entry carries a `req` containing the exact dependency version and has **no
  `"registry"` field at all** — real Cargo's own manifest/publish serialization for a same-registry
  dependency, not a Repsy-specific behaviour.
- **Platform-specific dependency**: a `[target.'cfg(unix)'.dependencies]` entry publishes and is
  served with a `target` field on its `deps` entry containing `cfg(unix)`, confirmed live.
- **Workspace**: a 3-member workspace (utils → core → app, each `cargo publish --package <member>`
  from the workspace root, `--no-verify`: nothing here compiles)
  publishes cleanly member-by-member in dependency order; each member's served `deps` correctly names
  every crate it depends on.

**Newer index fields a newer cargo reads (RPS-1721, epic RPS-1712).** Appended at the end of this
file, plus a dedicated `tests/cargo/transitive-resolution.spec.ts`:

- **Transitive resolution**: a `root` → `mid` → `leaf` chain in one repo (`mid` and `root` declare
  a `^1` requirement, via a new `Cargo.transitive-deps.template.toml` that renders an arbitrary
  version requirement instead of the catalog's exact `=<version>` pin), `leaf` published at 1.0.0,
  1.2.0 and 2.0.0. A REAL `cargo generate-lockfile` against a separate consumer project (depending
  on `root` alone) locks `leaf` at 1.2.0, the highest version satisfying `^1` (2.0.0 does not). `root`
  also declares `[target.'cfg(windows)'.dependencies] win_only`; `Cargo.lock` locks it too even on
  this non-Windows runner, confirmed live as CORRECT cargo behaviour (a lockfile is
  platform-independent by design, holding every platform's dependencies) — not asserted as a bug. A
  subsequent `cargo fetch --target <triple>` (the triple read live from `rustc -vV`'s own `host:`
  line) then does NOT download `win_only`'s `.crate`, confirmed live that `--target` scopes a fetch
  to one platform, unlike a plain `cargo fetch` with no `--target` (which fetches every platform and
  was deliberately not what this test asserts against). Every published version's served index
  `cksum` was also checked live against the sha256 of its raw-downloaded `.crate` bytes.
- **`rust-version`, a renamed dependency and `dev`/`build` dependency kinds**: a real `cargo publish`
  (manifest `rust-version = "1.70"`, checked live against the runner's own `rustc -V` first — see
  `assertRustcAtLeast` — since this pins `rust:1.98.1-slim-bookworm`, well above it), a renamed
  registry dependency (`foo = { package = "<real crate>", version = "1", registry = "repsy" }`) and
  one `[dev-dependencies]`/`[build-dependencies]` entry each, published via a new
  `Cargo.rich-publish.template.toml`. Confirmed live on the served sparse-index entry
  (`CrateUtils.getIndexJsonLine`/`toIndexDep`, `CargoIndexDep`'s `package`/`kind` fields): `rust_version`
  is `"1.70"`; the renamed dependency's `name` is the alias (`foo`) and its `package` is the real
  crate name; the dev/build dependencies are served with `kind: "dev"`/`"build"` (a plain
  `[dependencies]` entry stays `kind: "normal"`). A fresh, separate consumer project's own `cargo
generate-lockfile` then resolves the renamed dependency correctly, locking it under its real crate
  name (never the `foo` alias, which is a source-level `extern crate` rename, not a `Cargo.lock`
  identity).
- **`features2`/`v`, probed live, not assumed**: does a real `cargo publish` of a manifest that uses
  the `dep:` weak-dependency-feature syntax (a feature gating an optional dependency, `with_extra =
["dep:<crate>"]`) actually send a `features2` field on the wire at all? Confirmed live: **yes**, but
  **empty** (`"features2":{}`) — `dep:` alone is fully expressible in the v1 `features` format (the
  feature itself is served there, unmodified from the manifest: `{"with_extra":["dep:<crate>"]}`), so
  cargo has nothing v2-specific to send; the served entry correctly stays at `v: 1`
  (`CrateUtils.getIndexJsonLine`: `v = features2 != null ? 2 : 1`). crates.io's `?` weak-syntax (RFC
  3143), which this manifest does not use, is presumably what a real client sends a non-empty
  `features2` for. A separate, deterministic raw-HTTP test (`buildPublishBodyWithFeatures2`, built
  locally in `protocol-specific.spec.ts`, not added to `cargo-raw.ts`'s own `buildPublishBody`) proves
  the `v=2` mapping directly instead of depending on a real client to trigger it: a raw publish that
  carries a non-null `features2` is served with `v: 2` and that `features2` verbatim.
- **A second, unrelated finding, confirmed live and NOT fixed here**: the served entry's `features2`
  field is **`{}` even when `v` is `1`** — `CargoJsonConverter.jsonToFeatures` (repsy-backend, the
  MapStruct `@Named` method `CargoCrateConverter` calls for both `features` and `features2`) collapses
  a stored `NULL` `features2` to `Collections.emptyMap()`, the coercion it correctly applies to the
  always-present `features` field, but which is wrong for `features2`: `CrateIndexEntry.features2` is
  `@Nullable` with `@JsonInclude(Include.NON_NULL)`, so an absent v2 payload should omit the field
  entirely, not serve `{}`. A real cargo client tolerates this fine (every real-client test in this
  suite, `cargo publish`/`fetch`/`generate-lockfile` alike, passes either way), so this is reported as
  a finding, not fixed here (this step touches only `e2e/`).
- `cargo-raw.ts`'s `ParsedIndexEntry`/new `ParsedIndexDep` gained typed `deps`, `features`, `v`,
  `features2` and `rust_version` fields (previously reachable only through the loose `[key: string]:
unknown` index signature); `parseIndex`'s own body is unchanged.
- **Sparse-index publish-order stable after yank (RPS-1605)**: publishes multiple versions of a
  crate, yanks a middle version (not the last one), and confirms the sparse index's line order
  remains in original publish order — yanking marks it yanked in place, it does NOT reorder or
  remove it from the index. Confirmed live.
- **Crate-name normalization round-trip (RPS-1212)**: publishes a crate with a hyphenated name,
  queries the sparse index with both the original hyphenated and the normalized underscore spelling,
  confirms both return HTTP 200 with the same entry, and that the served entry's `name` field always
  names the original published spelling (not the lookup key). Downloads work with either spelling
  too. Confirmed live.

### Cargo install, add and login (RPS-1486)

`tests/cargo/install-add.spec.ts` runs the commands the panel's Cargo pages tell a user to run,
literally: the registry page's `$HOME/.cargo/config.toml` (`clients/cargo.ts` `renderPanelCargoConfig`,
from `src/packages/cargo/panel-config.template.toml`, with and without the `[registry]` section the
page says a public repo may skip) and `cargo login --registry repsy` (the token is pasted at the prompt), the crate page's
`cargo install <crate> --version <v> --registry repsy` and `cargo add <crate>@<v> --registry repsy`.
`cargoPanelEnv` leaves `CARGO_HOME` unset (so the config, `credentials.toml` and the installed binary
live under `$HOME/.cargo`) and sets `CARGO_REGISTRIES_REPSY_TOKEN` only when a test gives it a token.
This is the one place that compiles Rust: `renderInstallableCrate` renders a `[[bin]]` or `[lib]` crate
whose sources build (`main.template.rs` prints `marker=<uuid>` and its dependency's version), so the
runner image installs `gcc` and `libc6-dev` (the only image change; the first run needs `-b`). Every
hypothesis was probed live before it was pinned:

- **A binary crate with a Repsy dependency installs and runs.** The sparse-index entry lists the
  dependency (`deps`, `kind: normal`, no `registry` key: same registry), its `cksum` is the sha256 of
  the `.crate` cargo itself packaged, and `cargo install --list` names the registry
  (`sparse+<repo url>`). `--index sparse+<repo url>` works too, and matches the token to the registry
  by its index.
- **Yanking drives resolution, not installation of a yanked version.** A dependency's yanked version is
  skipped by a fresh resolution (`dep=1.0.0`) but kept by `--locked`, whose packaged `Cargo.lock` still
  pins it (`dep=1.1.0`, a "is yanked" warning). `cargo install <crate>` with no version takes the highest
  version that is not yanked. The plan expected a yanked version to install when named exactly: **refuted**,
  real cargo refuses it in every spelling (`--version 2.0.0`, `=2.0.0`, `^2`), "it has been yanked", and
  `cargo yank --undo` restores it.
- **Credentials.** A private repo without a token stops in the client ("no token found for `repsy`,
  please run `cargo login --registry repsy`": `config.json` says `auth-required`), a wrong token gets
  Repsy's 401 ("token rejected"), a public repo needs no token and no `[registry]` section, and stores no
  `credentials.toml`. `cargo login` (the stdin form is the panel's command; the argument form is deprecated by cargo 1.98, both
  are run) saves the token verbatim into `[registries.repsy]` of a mode-0600 `credentials.toml`; install and
  publish then work without the environment variable, and `cargo logout` closes the repo again. It never
  asks the server, so a read-only token logs in, installs and gets a 401 on publish (nothing stored).
- **`cargo add`.** Writes `{ version = "1.1.0", registry = "repsy" }`; with no version the newest not
  yanked one; `--features` are checked against the index entry's `features` ("unrecognized feature");
  `cargo generate-lockfile` then locks `source = "sparse+<repo url>"` with a `checksum` equal to the
  published `cksum`, and `cargo fetch --locked` verifies it.
- **`cargo search --limit N`** sends `per_page=N`: `--limit 2` of 3 crates lists two and "... and 1 crates
  more" (from `meta.total`). Raw: pages of 2 give 2, 1 and 0 crates with `total` 3 each, the pages are
  compared as sets (the query has no sort), `per_page` above 100 is clamped, `per_page=many` is a 400
  with cargo's error envelope. `--limit 0` is not pinned: the server clamps `per_page=0` to 1, so cargo
  prints one crate and "... and 3 crates more" (proposed as a follow-up in the PR).

## NuGet runner

`runners/nuget.Dockerfile` copies a pinned .NET SDK (`mcr.microsoft.com/dotnet/sdk:10.0.401-noble`,
current .NET 10 LTS per `dotnet/dotnet-docker`'s `README.sdk.md`) in from that official image's
`/usr/share/dotnet` directory rather than installing it by hand — there is no Debian image for the
.NET 10 SDK at all (`noble`/`resolute`/`alpine`/`azurelinux` only; 9.0 was the last SDK with a
`bookworm-slim` tag), but the noble image itself only untars the portable `linux-x64` SDK build into
that one directory, and Debian 12 is a supported .NET 10 OS, so the copy works unmodified into the
`node:24-bookworm-slim` base every other runner uses.
`DOTNET_SYSTEM_GLOBALIZATION_INVARIANT=1` avoids coupling the image to a specific ICU package
version (this harness's rendered packages/projects carry no culture-sensitive data), the same
approach the official Alpine .NET images take. The image also pre-creates `/tmp/.dotnet/shm/keep`:
.NET creates and removes its named-mutex directories there on every `dotnet` command, the shm directory
itself when it is empty, and two `dotnet` processes starting together (Playwright's two workers on their
first tests) race that and exit 1 with `System.IO.IOException: The system cannot open the device or file
specified. : 'NuGet-Migrations' ... mkdir("/tmp/.dotnet/shm/...") == -1` (RPS-1455); a placeholder keeps
the directory alive. `clients/nuget.ts` builds a `.nupkg` directly with
`fflate` (`nuget-raw.ts`'s `buildNupkg` — **no `dotnet pack`, no build, no `[Content_Types].xml`**:
a zip containing a root `<id>.nuspec` and `content/e2e-marker.txt`, which is all the server's own
`.nuspec`-extraction regex and the real client's package reader need) and runs the real `dotnet`
binary:

- **`publish`**: `dotnet nuget push <nupkg> --source repsy --configfile <nuget.config>
--allow-insecure-connections --no-symbols --timeout 60 [--api-key <k>]` against the pre-built nupkg —
  no packaging step to precede it, unlike cargo/maven, since the nupkg bytes are already on disk
  before the client ever runs. `k` is the raw deploy token for a `token`-kind credential (the panel's
  "Option B" for a token), or the literal string `any` for a `password`-kind credential (the panel's
  "Option B" text VERBATIM — confirmed live to be a dummy value, see "H7" below); `anonymous` gets no
  `--api-key` at all.
- **`resolve`**: a fresh, separate work directory (fresh `NUGET_PACKAGES`/`HOME` too) with a minimal
  consumer **classlib** project (`net10.0`, `<PackageReference Include="<id>" Version="[<version>]"
/>`, no `Program.cs`/apphost needed) and `dotnet restore <consumer.csproj> --configfile <nuget.config>
--packages <isolated dir> --no-http-cache --disable-build-servers -p:NuGetAudit=false -v minimal`.
  `net10.0`'s targeting pack ships inside the SDK image's own `packs/` directory, and `<clear/>` in
  every rendered `nuget.config` guarantees nothing is ever fetched from nuget.org — confirmed live,
  H3 below. The restored `.nupkg` lands at `<NUGET_PACKAGES>/<idLower>/<verLower>/
<idLower>.<verLower>.nupkg`, kept whole (never unpacked into the consumer's own tree), so
  `AdapterResult.contentSha256` is the sha256 of that WHOLE file, exactly like cargo's `.crate`.
- **`nuget.config`** (rendered fresh into an isolated `HOME` per invocation, one shared shape for
  BOTH push and restore — never `dotnet`'s own machine-wide config): `<clear/>` plus one `repsy`
  source (`protocolVersion="3" allowInsecureConnections="true"`) and, whenever the credential carries
  a Basic pair (both `token`- and `password`-kind credentials do — a deploy token's username + token
  value, or a real user/admin username + password), a `packageSourceCredentials` block with that same
  pair. `anonymous` renders no credentials block at all.
- **A real override rule, with a real `409`**: `AbstractNuGetProtocolFacade.publish` refuses
  `!allowOverride && versionExists` with `409 Conflict` ("Version `<v>` of package `<id>` already
  exists.") — the first protocol in this harness where the catalog's `conflict` outcome is exercised
  for real (maven: 403; npm: always refused regardless of `allowOverride`, also 403; cargo: no
  override rule at all, unconditional 400). `checkVersionAllowance` (releases/snapshots) runs BEFORE
  that check, so a redeploy of an existing version under `releases: false`/`snapshots: false` is
  `422`, never `409` — confirmed live, see the registry-rules test below.
- **The publish-side raw probe IS a byte-identical re-PUT** of the exact nupkg the client just pushed
  (the maven/npm pattern, unlike cargo's prerelease-sibling workaround): every `ok`-expected scenario
  runs with `allowOverride: true` (the fixture default), so the re-PUT is an accepted, identical
  replacement; `no-override` gets the same `409` the client got; a releases/snapshots refusal gets
  the same `422`.
- **The consume-side raw probe** is a flat-version-list `GET` (`v3/package/<idLower>/index.json`),
  mirroring npm's packument-GET / cargo's sparse-index-GET reasoning: every consume expectation in
  the catalog is an authn/authz outcome, and this GET never touches the `.nupkg` bytes.
- **Fingerprint** (`ProtocolAdapter.fingerprint`/`expectNothingStored`): scoped to the one package a
  scenario's publish targets, like npm's/cargo's — the flat-version-list body hash (`undefined` when
  the package does not exist at all) plus every listed version's downloaded `.nupkg` content hash.
- **No `knownConsumeFailure`/`knownPublishSideEffect`**: H4 (below) found no RPS-1124-style storage
  corruption on a refused publish, and H5 found no RPS-1205-style broken URL — both checked live
  before being left out, not assumed from the plan.

```bash
./run.sh test --protocol nuget
```

### Scenario mapping onto the shared catalog

Every catalog scenario that is not maven-restricted applies to nuget unchanged, with the same
`unauthorized`/`ok` buckets as every other protocol (`NuGetAuthPreProcessor` throws the same flat
`401` + `WWW-Authenticate: Basic` challenge for every authn/authz failure — there is no separate
"forbidden" outcome here either), EXCEPT the override pair and the four releases/snapshots
scenarios, which nuget has REAL rules for (unlike cargo's "no rule at all" or maven's 403s):

| scenario (shared catalog)                                                             | real status observed        | note                                                                                       |
| ------------------------------------------------------------------------------------- | --------------------------- | ------------------------------------------------------------------------------------------ |
| `no-override` (2nd publish, `allowOverride:false`)                                    | `409 conflict`              | `AbstractNuGetProtocolFacade.publish`, a REAL conflict — the first protocol here to use it |
| `override` (2nd publish, `allowOverride:true`)                                        | `201 ok`                    | the row is replaced and the file is overwritten; no `expectByProtocol` override needed     |
| `maven-releases-off`/`redeploy-releases-off` (added to nuget's `protocols`)           | `422 rejected`              | `checkVersionAllowance` — a nuget "release" is any version without a `-` prerelease label  |
| `maven-snapshots-off`/`redeploy-snapshots-off` (added to nuget's `protocols`, `-pre`) | `422 rejected`              | a nuget "snapshot" is a `-pre` prerelease label, not a Maven-style timestamped SNAPSHOT    |
| `token-ro` publish                                                                    | `401 unauthorized`          | same shape as every other protocol: every auth failure maps to a flat 401                  |
| everything else (`password-admin`, `token-rw`, `anonymous-public`, ...)               | matches the shared `expect` | unchanged                                                                                  |

`snapshot-deploy`/`snapshot-redeploy*` stay maven-only (`protocols: ['maven']`): they are about
Maven's timestamped-SNAPSHOT-file semantics (`buildNumber`, version-level `maven-metadata.xml`),
which nuget has no equivalent of — a nuget "snapshot" is stored once, like any other version.

`registry-rules.spec.ts` additionally pins: a duplicate-version publish leaving storage untouched
(H4); a new version always accepted, an existing one replaced only when `allowOverride: true`; the
redeploy-under-`releases:false` ordering (422 before 409); invalid/too-long/5-part version strings
and non-package/non-multipart bodies at 400; `1.0.0.0` normalized to `1.0.0` on both the flat index
and the download path; the service index's exact `@id`/`@type` shape, now the bare,
client-recognised types RPS-1213 fixed (H6); and `X-NuGet-ApiKey`'s three cases (H7).

### H1-H13, confirmed live

Every hypothesis below was probed against a running instance (`./run.sh local up`) before being
pinned — first with raw HTTP (`tsx` scripts using `nuget-raw.ts` directly), then with the real
`dotnet` client inside the `nuget` runner container. All were confirmed **exactly as the plan
predicted**; none required a workaround or a routing-around hook.

- **H1** (a `password`-kind push succeeds through the 401→Basic retry on a chunked multipart PUT):
  confirmed — every scenario using `admin-password`/`user-password` (`--api-key any` plus
  `packageSourceCredentials`) publishes successfully with the real `dotnet nuget push`; no
  `"Basic <base64>"`-as-api-key fallback was needed.
- **H2** (whether `--allow-insecure-connections` is needed in addition to
  `allowInsecureConnections="true"` on the source): both are present in the final implementation and
  every push/restore succeeds; this step did NOT separately ablate one flag to prove the other alone
  suffices (time-boxed) — left as a known, harmless redundancy rather than an unconfirmed guess about
  which one is load-bearing.
- **H3** (the hand-assembled nupkg both pushes and restores; nothing is fetched from nuget.org):
  confirmed — every scenario's `dotnet restore` exits 0 against a `<clear/>` source with no
  third-party dependency, and the restored file's sha256 matches the published one
  (`expectResolvedContent`, `scenarios/loop.ts`).
- **H4** (no storage side effect on a refused publish): confirmed, live —
  `tests/nuget/registry-rules.spec.ts`'s duplicate-version test shows the stored `.nupkg` unchanged
  (still bytesA, never bytesB) after a refused `409` duplicate. Unlike cargo's RPS-1124, the DB write
  and the storage write happen in the SAME call, after every refusal check throws, so there is
  nothing to corrupt. `ProtocolAdapter.knownPublishSideEffect` is left out entirely.
- **H5** (advertised URLs resolve on the single-tenant layout, one `/<repoName>/` segment): confirmed
  — the registration leaf's `packageContent` and the service index's `PackageBaseAddress/3.0.0`
  `@id` both name exactly `<repoBaseUrl>/<repoName>/v3/package[...]`, and `afterSuccessfulRoundTrip`
  (`nuget.ts`) GETs that exact URL and gets `200` with the published bytes on every successful
  scenario.
- **H6** (`dotnet package search`/registration-based commands fail; push/restore do not): originally
  filed as **RPS-1213** from the service index's exact `@type` shape — `RegistrationsBaseUrl/3.0.0`,
  `SearchQueryService/3.0.0`, `SearchAutocompleteService/3.0.0` and a non-standard
  `PackageDelete/2.0.0`, none of which NuGet.Client's `ServiceTypes.cs` recognised, while
  `PackageBaseAddress/3.0.0`/`PackagePublish/2.0.0` (what push/restore use) were already correct.
  **RPS-1213 fixed the registration type and dropped `PackageDelete/2.0.0`**; its bare
  `SearchQueryService`/`SearchAutocompleteService` replacement was not enough — **RPS-1240** found
  (live, .NET SDK 10.0.401 / NuGet.Client 7.9.0) that NuGet.Client's `ServiceTypes.cs` has no bare
  form for either: `SearchQueryService` is only `/Versioned`, `/3.4.0` or `/3.0.0-beta`,
  `SearchAutocompleteService` only `/Versioned` or `/3.0.0-beta` (only `RegistrationsBaseUrl` has a
  bare form; the service-index docs list the bare names, the client does not use them). Served by an
  otherwise identical index, bare, `/3.5.0` and `/3.0.0-rc` reproduce "The source does not have a
  Search service!" while `/3.0.0-beta` and `/3.4.0` make the client issue `GET
v3/search?q=...&semVerLevel=2.0.0`. The service index now advertises the bare types plus
  `/3.0.0-beta` for both, at the same URLs (the client queries the shared URL once), and
  `tests/nuget/protocol-specific.spec.ts`'s `dotnet package search` test runs the real client to
  completion (`tests/nuget/registry-rules.spec.ts`'s H6 test pins the served shape).
  **RPS-1275** made the search and autocomplete endpoints honour the `semVerLevel` parameter the
  client sends with every search: without it (or below `2.0.0`) SemVer 2.0.0-only versions (a
  dot-separated pre-release label, build metadata) and the packages that only have such versions
  are left out, as the search/autocomplete docs prescribe. `/3.4.0` is still not advertised (the
  docs define no such type for search, and `/3.5.0` would promise the `packageType` filter);
  `tests/nuget/protocol-specific.spec.ts`'s `semVerLevel` test pins the behaviour raw and through
  the real client. The registration index and flat container have no `semVerLevel` parameter in
  the docs and keep listing every version.
- **H7** (`X-NuGet-ApiKey: <user password>` → `401`, contradicting the panel's Option B text):
  confirmed live, exactly as predicted —
  `X-NuGet-ApiKey: <admin password>` → `401`; `X-NuGet-ApiKey: <deploy token>` → `201`;
  `X-NuGet-ApiKey: "Basic <base64(user:pass)>"` → `201` (the workaround, since
  `NuGetAuthPreProcessor.normalizeAuthHeader` leaves an already-`Basic `-prefixed value alone and
  dispatches it to the Basic path). Filed as **RPS-1214** (a frontend-docs fix, or a server-side
  "try the api key as a Basic password" fallback, is left as an open decision — not fixed here).
- **H8** (mixed-case id round trip): confirmed live —
  `tests/nuget/publish-consume.spec.ts`'s dedicated test publishes `E2E-<runid>-MixedCase` with the
  real client, then shows the flat index is only queryable by the LOWERCASED id and the registration
  echoes `catalogEntry.id` as that same lowercased spelling (`findOrCreatePackage` stores
  `packageId.toLowerCase()`), never the mixed-case one it was actually published under. The real
  client itself still round-trips correctly (`Include="E2E-<runid>-MixedCase"` resolves fine — NuGet
  package references are already case-insensitive on the client side).
- **H9** (timing fits the 120s test timeout): confirmed — every scenario in two full catalog runs
  completed in 1-2s (a positive scenario) to ~7-8s (a `@negative` one waiting out the auth
  throttle window), both runs finishing in ~14s total wall time for all 27 tests together, run in
  parallel across 12 workers.
- **H10** (a `-pre` prerelease version restores exactly and is listed): confirmed —
  `redeploy-snapshots-off` (the catalog's only `versionType: 'snapshot'` scenario reused for nuget)
  seeds and later consumes a `-pre` version with the real client end to end.
- **H11** (an anonymous push fails non-interactively, exit 1, no hang): confirmed — `anonymous-private`
  and `anonymous-public`'s publish attempts both fail the real client cleanly (no `--interactive`
  flag was ever needed) well within the timeout.
- **H12** (`0.0.<Date.now()>`, a version no real client could parse, is accepted server-side):
  confirmed live — `201`, listed verbatim as `0.0.<the exact digits>`. Pinned as an observation in
  `registry-rules.spec.ts`, not filed (the client-side bound is exactly why
  `coordinates.ts`'s `boundedSemverVersion` is still used for every real-client scenario).
- **H13** (parallel workers, no cross-test interference): confirmed — every isolated `HOME`/
  `NUGET_PACKAGES`/`NUGET_SCRATCH`/HTTP-cache directory is unique per invocation
  (`isolatedWorkDir`/`nugetEnv`), and two full 27-test runs (12 parallel workers each) both passed
  with no flakiness or leftover-state failures.

### NuGet protocol-specific suite (step 5e, RPS-294)

`tests/nuget/protocol-specific.spec.ts`, ported from `repsy-cloud`'s own e2e harness
(`protocols/nuget/unlist`/`relist`/`search`/the "explicitly older version" case of
`multi_version` — read-only reference material, never a target this repo modifies) into real
`dotnet` binaries and hand-built `World`s, this harness's own conventions — never that harness's
own `npx tsx subprocess`/`shelljs` structure. Every test uses a fresh `token-rw` deploy-token
credential built by hand, exactly like the Cargo protocol-specific suite above.

- **Unlist/relist** (`DELETE`/`POST /<repo>/v3/package/<idLower>/<verLower>`,
  `AbstractNuGetUnlistProtocolMethodHandler`/`AbstractNuGetRelistProtocolMethodHandler`,
  `permission: WRITE` both ways — NuGet's own `PackagePublish/2.0.0` convention, never the
  `PackageDelete/2.0.0` type the service index used to also advertise before RPS-1213 removed it):
  confirmed live — `DELETE` → `204`, the registration leaf's `listed` flips to `false`; `POST` →
  `200`, flips it back to `true`. Real NuGet semantics: unlisted != deleted, so the flat
  `v3/package/<id>/index.json` container keeps serving the version regardless of its `listed` state,
  and a fresh real `dotnet restore` of the exact unlisted version still succeeds end to end (not just
  a raw probe).
- **Search/autocomplete** (`GET /<repo>/v3/search`/`v3/autocomplete`, `permission: READ`): confirmed
  live over raw HTTP — search answers `{"totalHits":N,"data":[{"id","version","registration",...}]}`
  (`NuGetSearchResponse`/`NuGetSearchData`, `data[].id` the lowercased stored spelling, matched
  case-insensitively, same H8 fact as the rest of this runner's suite); autocomplete answers
  `{"totalHits":N,"data":["<idLower>",...]}` (`NuGetAutocompleteResponse`), bare id strings. Both
  routes work fine over raw HTTP — see the next point for why a real client still can't reach them.
- **`dotnet package search` (RPS-1213 + RPS-1240)**: a real `dotnet package search <id> --source
repsy --configfile <cfg>` against a package this suite had just published and proven searchable
  over raw HTTP (previous point) lists it. Before RPS-1240 it did NOT crash and did NOT exit non-zero
  — exit `0`, `error: The source does not have a Search service!`, no `v3/search` request — because
  NuGet.Client has no bare-type form for search (see H6 above for the exact vocabulary). The service
  index now advertises `SearchQueryService/3.0.0-beta` and `SearchAutocompleteService/3.0.0-beta`
  next to the bare types.
- **Explicitly older version restores**: publishing version B after version A, then explicitly
  restoring A (`renderConsumerProject`/`nuget.resolve` always pin an exact bracketed
  `Version="[<version>]"`) returns exactly A's bytes, never B's — confirmed live, no "latest wins"
  behaviour leaks into an explicit restore.

### NuGet transitive resolution (RPS-1479)

`tests/nuget/transitive-resolution.spec.ts` publishes package B (1.0.0, 1.1.0, 2.0.0) and packages A
that declare B in their nuspec (`buildNupkg({ dependencies, emptyGroups })`, one `<group
targetFramework>` per framework), all with the real `dotnet nuget push`, then runs a REAL `dotnet
restore` of a project that references A only and reads `obj/project.assets.json`: the resolved graph
is exactly A plus B at the LOWEST version the range admits (`[1.0.0, )` gives 1.0.0, `(1.0.0, )` and
`1.1.0` give 1.1.0, `[2.0.0]` gives 2.0.0), and B's restored nupkg is byte-identical to the pushed one.
`restore` reads the dependencies from the flat-container `.nuspec`, never from the registration.
The consumer is multi-targeted (`net10.0;netstandard2.0`) with `DisableImplicitFrameworkReferences`, so
no targeting pack is downloaded and one restore checks every target-framework group (an empty
`<group targetFramework="net10.0"/>` means "no dependencies" there). Live probes: an UNLISTED B still
satisfies the dependency (`unlist` only flips `listed` on the registration), a SemVer 2.0.0-only B
(`1.0.0-rc.1`) resolves although search hides it from a client without `semVerLevel`, and an
unsatisfiable range fails the restore and names the package. The registration's
`catalogEntry.dependencyGroups` (`NuGetResponseMapper.buildDependencyGroups`) is asserted on the
per-version leaf document (`v3/registration/<id>/<ver>.json`) and on the leaf the registration INDEX
inlines (`parseIndexDependencyGroups`), an empty target-framework group included (no `dependencies`
property, as on nuget.org): both used to lack it (RPS-1555).

### NuGet client commands (RPS-1486)

`tests/nuget/client-commands.spec.ts` runs the real `dotnet` commands that no other spec reaches:

- **`dotnet add package`** in an isolated empty `net10.0` project, with the credential where the
  panel's "Option A" puts it: a user-level `NuGet.Config` (`$HOME/.nuget/NuGet/NuGet.Config`,
  `packageSourceCredentials` with `ClearTextPassword`, never on the command line). Cells: the direct-URL
  form, the plain form that takes the source from the project's `NuGet.Config`, a public repository,
  no `--version` (highest stable) and `--prerelease`, plus two refused ones (no credential, a version
  that does not exist) that must leave the csproj untouched. Asserted: the `PackageReference` line the
  panel's own snippet shows, `obj/project.assets.json` (`libraries`, `projectFileDependencyGroups`) and
  the restored `.nupkg` against the served one.
- **`dotnet nuget delete <id> <version> --source <index.json> --api-key <key> --non-interactive`**,
  NuGet's unlist command: `204`, `listed: false` in the registration, the flat container still lists and
  serves the version byte for byte, and `dotnet restore` of `[version]` still resolves it. It is also a
  client cell of the permission matrix, `unlist-client` (`nuget-manage.ts`, `dotnetNuGetDelete`), for
  every credential: WRITE, a read-only token and an anonymous caller get a 401.
- **Symbol packages.** A real `dotnet pack --include-symbols -p:SymbolPackageFormat=snupkg` output
  round-trips (`dotnet nuget push x.nupkg` sends the `.nupkg` alone, the package restores and a
  consumer compiles against it: the first real, not hand-built, package of the suite).
  `dotnet nuget push x.snupkg --source repsy` exits 0 and sends nothing, because Repsy's service index has no
  `SymbolPackagePublish` resource. A `PUT` of a `.snupkg` sent some other way is tested in
  `tests/nuget/registry-rules.spec.ts` under RPS-1569.
- **`dotnet nuget push --skip-duplicate`** on a duplicate version: the first push succeeds (exit 0),
  a second push without the flag fails with `409 Conflict` ("Version ... already exists"), and a
  third push WITH `--skip-duplicate` succeeds (exit 0, the client silently skips) without changing
  the served bytes. Confirms that `--skip-duplicate` is idempotent and does not overwrite.
- **`dotnet tool install`** with a real `.NET tool` package (a classlib with `<PackAsTool>true</PackAsTool>`
  and `<ToolCommandName>cmd</ToolCommandName>`): build with `dotnet pack`, push, then install via
  `dotnet tool install --tool-path <dir> <id> --add-source <index.json> --version <v>` with credentials
  in an isolated user-level `NuGet.Config` (following the direct-URL test's pattern for plain-HTTP
  `allowInsecureConnections` handling). Run the installed tool command and verify its output. Confirms
  the registration API returns the package info correctly (and that the `packageType` field would be
  `DotnetTool` if the backend has been updated to parse and serve it).

Probed live and not pinned (panel text, proposed as a story): the panel's Option A install snippet
`dotnet add package <id> --version <v> --source repsy` fails with `NU1301: The local source
'<cwd>/repsy' doesn't exist` (`dotnet add package --source` takes a URL or a folder, not a source
name), and over plain HTTP the direct-URL snippet needs the source configured with
`allowInsecureConnections="true"` (`NU1302`), so "no NuGet.Config needed" only holds over HTTPS.

## Docker runner

`runners/docker.Dockerfile` copies the single static `crane` binary (go-containerregistry v0.22.1,
`/ko-app/crane` in its own distroless image) into the harness image — **no daemon, no
`docker.sock`, no `--privileged`, no DinD anywhere in this runner.** `clients/docker-image.ts`
builds a tiny, fully hand-assembled OCI image layout directly (`buildImage`: a hand-written ustar
tar with one `e2e-marker.txt` file, gzipped with `node:zlib`; a JSON config; a JSON manifest;
`index.json`; `oci-layout` — deliberately never `docker build`/`crane append`, the nuget/cargo
precedent of never shelling out to a tool this harness does not control the exact bytes of), and
`clients/docker.ts` runs the real `crane` binary against that directory:

- **`publish`**: `crane push <oci-layout-dir> <ref> [--insecure]` against the pre-built layout — no
  packaging step to precede it, like nuget's pre-built nupkg. `ref` is
  `<registryHost>/<repoName>/<image>:<tag>` (`docker-raw.ts`'s `imageRef`), matching exactly what
  the panel's own Docker config screen tells a user (`docker login <domain>` /
  `docker pull <domain>/<repo>/<image>:<tag>`).
- **`resolve`**: a fresh, separate work directory (fresh `DOCKER_CONFIG`/`HOME` too) with
  `crane pull --format=oci <ref> <dir> [--insecure]`. The resolved manifest blob is read back out of
  the written OCI layout's `index.json` (`manifests[0].digest`) plus `blobs/sha256/<hex>`, and its
  OWN sha256 is checked against that filename before it is trusted (`readResolvedImage`).
- **`DOCKER_CONFIG/config.json`** (rendered fresh into an isolated `HOME` per invocation, one shared
  shape for BOTH push and pull — never a machine-wide config): a Basic-transport credential (both
  `password`- and `token`-kind, same as every other protocol here) renders one
  `auths["<registryHost>"]` entry with a base64 `user:secret` `auth` value — the exact shape
  `crane auth login --password-stdin` itself writes, pinned literally by the "D2" test.
  `anonymous` writes `{"auths":{}}` directly (not through the template — see `renderDockerConfig`'s
  own comment for why a conditionally-present entry is a code decision, not a mustache section: the
  template's raw, UNRENDERED file has to stay valid JSON for `prettier`, exactly like every other
  protocol's own `*.template.json`).
- **A genuine two-hop auth model**, the first in this harness: every operation is preceded by a
  Bearer _token exchange_ (`GET /v2/token?service=repsy&scope=...`) against a `WWW-Authenticate`
  challenge `GET /v2/` returns. `docker-raw.ts`'s `dockerRequest` wraps both hops and reports which
  one answered (`hop: 'token' | 'request'`) so the loop still sees one plain HTTP status. Confirmed
  live (H6): a read-only/other-repo deploy token's own token-exchange still succeeds (`200` — the
  scope is never checked at issuance), and only the WRITE request itself is refused (`401`, at the
  OPERATION hop) — so `publish`'s raw companion probe (`rawPutManifest`, a byte-identical re-PUT of
  the exact manifest `crane push` just sent, under the same tag, with the same credential — the
  maven/npm/nuget re-PUT pattern) gets the SAME status at the SAME hop a real client would fail at.
- **The override rule is the SAME `403`** (`packageOverrideDisabled`) the shared maven pin already
  uses (`AbstractDockerProtocolTxFacade.checkRepoAllowOverride`) — no `expectByProtocol` override
  needed anywhere in `catalog.ts` for docker. **`releases`/`snapshots` are never read by the Docker
  protocol at all** (grep-confirmed), so docker is never added to
  `maven-releases-off`/`maven-snapshots-off`/`redeploy-*-off`/`snapshot-*`.
- **Fingerprint** (`ProtocolAdapter.fingerprint`/`expectNothingStored`): scoped to the ONE
  `<image>:<tag>` a scenario's own publish targets — the fingerprint does not use `tags/list` (RPS-1489
  added it; `_catalog` is still no route) — a raw manifest GET by tag (`tagDigest`, a body hash) plus a
  `HEAD` of every blob digest the served manifest names (`'present'`/`'status:N'`). A refused
  publish's own blobs are allowed to be present (protocol-inherent: blobs go up before the manifest,
  confirmed live — see "R6" below), so `expectNothingStored` only additionally asserts the tag
  itself was never created when it did not exist before.
- **No `knownConsumeFailure`**: docker's `resolve` companion probe is a manifest GET, which never
  touches blob bytes, so there is no RPS-1205-style broken-URL failure mode to route around.
  **No `knownPublishSideEffect`** either: unlike cargo's RPS-1124, a refused manifest push never
  writes/overwrites the manifest itself (only pre-existing, already-uploaded blobs are affected, and
  that is by protocol design, not a bug — see "R6").

```bash
./run.sh test --protocol docker
```

### Why no daemon (host socket / DinD both rejected)

- **A bind-mounted host `docker.sock`** would let the HOST's own Docker daemon perform the actual
  push/pull — a host-native execution path this harness's own rule forbids (tests only ever run
  inside a runner container). It would also pollute the host's own image cache (a pull right after a
  push could be served from that cache, proving nothing about the server), cannot set
  insecure-registries for a remote plain-HTTP target without touching host-level daemon config, and
  needs docker-group socket access a `user: HOST_UID` container is not given.
- **Docker-in-Docker** needs `--privileged` and a root-started daemon (the official
  `docker:<ver>-dind`/`-dind-rootless` images both say so), a shared image store across this
  harness's parallel workers (a pull right after a push proves nothing unless the image is `rmi`'d
  first, adding synchronization this harness does not otherwise need), and ties every pinned
  manifest-media-type expectation to a DAEMON's own default image store (classic vs. containerd)
  instead of to Repsy's behaviour.
- Both are left as an explicit, opt-in follow-up ("docker-cli smoke", a later step) rather than part
  of this one. `crane` alone — daemonless, static, the same wire protocol `docker-raw.ts` probes
  raw — covers everything this step needs to pin.

### Scenario mapping onto the shared catalog

Docker needed **no changes to `catalog.ts`'s data at all**: every non-maven-restricted scenario
applies unchanged, with the SAME shared `expect` maven already pins.

| scenario (shared catalog)                                                | docker status observed      | note                                                                             |
| ------------------------------------------------------------------------ | --------------------------- | -------------------------------------------------------------------------------- |
| `no-override` (2nd publish, `allowOverride:false`)                       | `403 forbidden`             | the SAME `packageOverrideDisabled` the shared pin already expects                |
| `override` (2nd publish, `allowOverride:true`)                           | `201 ok`                    | the tag is re-pointed to the new digest                                          |
| `token-ro` publish                                                       | `401 unauthorized`          | token-endpoint issuance succeeds (`200`); the WRITE request itself fails (`401`) |
| `anonymous-public` consume                                               | `200 ok`                    | an anonymous Bearer token, issued for a public repo's `pull` scope               |
| `maven-releases-off`/`maven-snapshots-off`/`redeploy-*-off`/`snapshot-*` | n/a                         | `protocols` excludes docker — no releases/snapshots/SNAPSHOT-file concept exists |
| everything else (`password-admin`, `token-rw`, ...)                      | matches the shared `expect` | unchanged                                                                        |

`registry-rules.spec.ts` additionally pins (R1-R13, mirroring the plan's own hypothesis numbering, plus R14 and R15):
the ping challenge's exact `realm`/`service` and no `scope`, and the scope every other challenge names
for what its request needs (R1, R1b, RPS-1588); the token-endpoint matrix — issuance is
never scope-checked, only an expired/revoked/wrong credential fails at the token hop, and every
`scope` value of an anonymous request is judged, not the first (R2); a
read-only token's write refusal at the OPERATION hop, reads still working (R3); monolithic/chunked
blob upload, a wrong digest, and dedup (R4); the OCI `digest-algorithm` hint of a blob upload
start — `sha256`/`sha512` start a session and a sha512 blob (monolithic or chunked) is stored under its
`sha512`, any other algorithm is `400 DIGEST_INVALID` with no session (R4b, **RPS-1594**); manifest push validation — missing blobs, a wrong
`sha256:` reference, an unknown `Content-Type` (R5, **B4**; now `DockerRegistryRulesIT`, as are R6, R6a and R15b, RPS-2738); the override rule and an orphaned blob
after a refusal (R6); overriding a tag leaving the OLD manifest pullable by digest (R7, **B2, fixed by RPS-1216**);
`HEAD` vs. `GET` by digest (R8, **B1, fixed by RPS-1215**); retagging the same digest under a second tag (R9); a
config blob missing `os`/`architecture` (R12, **B5**); a multi-arch index referencing a
digest-pushed child (R13); a manifest being addressable by both its `sha256` and its `sha512`
digest, with `Docker-Content-Digest` (and the push's `Location`) reporting the algorithm the client
used and no tag ever created by a digest push (R14, **RPS-1244**); the protocol `DELETE` of a
manifest or a tag (R15, **RPS-1216**): `DELETE /v2/<repo>/<image>/manifests/<digest>` (`sha256` or
`sha512`) answers `202`, removes the manifest and every tag that pointed at it (both then `404`
`MANIFEST_UNKNOWN`) and leaves the others alone; `DELETE .../manifests/<tag>` answers `202` and removes
only that tag (the manifest stays pullable by digest); an unknown tag or digest is `404`
`MANIFEST_UNKNOWN`, an unknown image `404` `NAME_UNKNOWN`, a malformed reference `400`; a deleted
manifest can be pushed again; and both need MANAGE (an admin), so a deploy token (read-write or
read-only) is `401` with a Bearer challenge at the request hop and an anonymous caller is refused at
the token hop even on a public repo, and an admin's token asked for `pull` or `push,pull` cannot delete
(`401` `UNAUTHORIZED`, a challenge naming `scope="repository:<repo>/<image>:delete"` with
`error="insufficient_scope"`, **RPS-1434**); and that even a PUBLIC repo still
needs real credentials to WRITE, refused at the token hop with an OCI `UNAUTHORIZED` body naming the
cause (RPS-1435: the generic `unAuthorized` text for a wrong password and an unknown user alike,
`Deploy token expired.` for an expired token; it used to be empty, which the client printed as
`unauthorized: `) and a Basic challenge (an operation-hop 401 has a Bearer one).

### H1-H14, confirmed live

Every hypothesis was probed against a running instance (`./run.sh local up`) before being pinned —
first with raw HTTP (`node`/`tsx` scripts using `docker-raw.ts`/`docker-image.ts` directly, and
`curl`), then with the real `crane` binary (both via `docker run --network host` directly against
the stack, and inside the `docker` runner container). Where a result differed from the plan's own
prediction, the actual observed behaviour is what got pinned, not the guess.

- **H1** (no `--insecure` needed for `localhost:9090`; the ping challenge shape): confirmed —
  `GET /v2/` (no auth) answers `401` with
  `WWW-Authenticate: Bearer realm="http://localhost:9090/v2/token",service="repsy"` (no `scope`: the ping
  addresses no image; RPS-1588 dropped the constant `scope="repository:*:pull"` it used to carry, and a
  request that addresses an image now names the scope it needs, see R1b);
  `crane push`/`pull` against `localhost:9090` succeed with no `--insecure` flag at all (ggcr's own
  `pkg/name/registry.go` resolves `localhost`/loopback/RFC1918 hosts as plain HTTP automatically);
  the token GET carries `service=repsy` and ggcr's OWN scope (`repository:<repo>/<image>:push,pull`
  or `:pull`) — confirmed with `crane -v`'s
  request trace.
- **H2** (the push wire sequence): confirmed, and MORE DETAILED than the plan's own guess —
  `crane -v push` traced live shows `GET https://.../v2/` (TLS attempt, fails) → `GET http://.../v2/`
  (`401`) → `GET .../v2/token` (`200`) → **`HEAD` the MANIFEST by tag first** (an existence check the
  plan's own H2 did not call out) → `HEAD` BOTH blobs in parallel → only the MISSING ones get
  `POST`/`PATCH`/`PUT ?digest=` → `PUT` the manifest. No `mount=`/`from=` in this harness (never a
  cross-repo `MountableLayer`, confirmed by source and by the trace).
- **H3** (a byte-identical manifest re-PUT with `allowOverride:true` succeeds, no duplicate rows):
  confirmed live (`registry-rules.spec.ts`'s R6/R9) — a re-PUT of the identical bytes under an
  existing tag with overriding allowed answers `201`, and every `ok`-expected catalog scenario's own
  publish-side raw probe (the SAME re-PUT pattern) passed across two full suite runs.
- **H4** (`GET manifests/<tag>` serves exact bytes + exact media type, no charset suffix): confirmed
  — `afterSuccessfulRoundTrip` asserts `Content-Type` equals the pushed manifest media type
  (`.split(';')[0]`, defensively) and the served body's sha256 equals the published one, on every
  successful catalog scenario.
- **H5** (`crane pull --format=oci` writes an `index.json` whose digest matches, and matching blob
  files): confirmed — `resolve`'s `readResolvedImage` verifies the resolved manifest blob's OWN
  sha256 against its filename on every consume, and `expectResolvedContent` (the shared loop) compares
  that against the published digest on every successful round trip.
- **H6** (token-ro/token-other-repo: token-hop `200`, first WRITE `401`; crane fails cleanly, no
  hang): confirmed — `registry-rules.spec.ts`'s R3, and the catalog's own `token-ro`/`token-other-repo`
  scenarios via the real client (`crane push` exit 1, no prompt, well within the timeout).
- **H7** (anonymous-public consume works with an anonymous Bearer token; anonymous publish fails at
  the token hop, no prompt): confirmed — `anonymous-public`'s `crane pull` succeeds; `anonymous-private`/
  `anonymous-public`'s own publish attempts both fail cleanly (`crane push` exit 1).
- **H8** (`no-override`: `crane push` fails, the seeded tag is unchanged, the refused push's OWN
  blobs are present): confirmed live — R6.
- **H9** (`override`: the new digest is served; the OLD digest's pullability, left open by the plan
  pending a live check): confirmed the new digest is served (R6); the OLD digest turned out to be
  **UNPULLABLE** — **B2 (RPS-1216)** (R7). Since RPS-1216 it stays pullable (R7 no longer carries
  `test.fail`): manifests are content-addressed, an override only moves the tag.
- **H10** (`HEAD` vs. `GET` by digest): confirmed live at the time — `HEAD` by digest was `404` even
  right after a `GET` by that same digest served `200` — **B1, filed as
  [RPS-1215](https://repsyio.atlassian.net/browse/RPS-1215) and since fixed** (R8). `HEAD` now
  resolves through the same `dockerFacade.getManifest(...)` GET uses, for both a tag and a digest
  reference, and mirrors GET's status/headers exactly. Fixing it surfaced one more, genuinely
  separate, previously-masked bug: `AbstractDockerProtocolTxFacade#findPlatformManifests` (building
  a manifest-list index) resolved each child by a digest-generated storage filename directly, which
  only ever found a child that had ALSO been independently re-pushed under its own digest as a
  distinct reference -- exactly what a real client's `HEAD`-then-fallback-`PUT` behavior used to do
  as a side effect of B1 itself, masking this. A second, separate ordering bug in the same area
  (`ManifestRepository#findByRepoIdAndImageIdAndDigestList`'s `.getFirst()`, after `ORDER BY
createdAt DESC`, could pick a DB-only "this manifest is also part of that multi-platform tag"
  tracking row over the original storage-backed one once a digest was shared by both) was fixed
  alongside it, in the same PR. Both are covered by `DockerManifestCheckIT`/`DockerManifestPushIT`
  and this suite's own "HD-1"/"docker-empty-base" (`tests/docker/protocol-specific.spec.ts`) and "D3"
  (`tests/docker/publish-consume.spec.ts`) tests, all green.
- **H11** (timing fits the 120s test timeout): confirmed — the whole 29-test catalog completed in
  ~7-8s total wall time across 12 parallel workers, both full runs.
- **H12** (running the whole `docker` suite twice without resetting the stack): confirmed — both
  runs passed identically (29/29, the same 4 tests showing their expected `test.fail` glyph), no
  leftover-state interference.
- **H13** (an unsupported manifest `Content-Type` → 500, after the `Image` row was already created;
  RPS-1110 has since fixed it, the 500 below is the historical finding and R5 now pins a `4xx`):
  confirmed live — `text/plain` with an otherwise-valid manifest body answers a flat
  `500 {"errors":[{"code":"UNKNOWN",...,"detail":"errorOccurred"}]}`, not a `4xx` — **B4 (RPS-1110, pre-existing -- see below)**
  (R5). A config blob missing `os`/`architecture` answered the same flat `500` — **B5 (RPS-1116, fixed since: R12 pins `400 MANIFEST_INVALID`)** (R12).
- **H14** (`Seeder.cleanup()` on a docker repo with images/tags/layers succeeds; a sweep afterwards
  lists nothing): confirmed — every catalog scenario's own repo (images, tags, layers included)
  deleted cleanly in `afterEach`, and `./run.sh sweep --dry-run` found nothing left behind after a
  full suite run.

### Backend bug candidates found while reading, and confirmed live (do not fix here)

- **B1 (filed as [RPS-1215](https://repsyio.atlassian.net/browse/RPS-1215), fixed)** — `HEAD` a
  manifest by digest used to answer `404` for a manifest a `GET` of that SAME digest served fine
  (distribution spec: "HEAD MUST be identical to GET without the body"). Fixed by making
  `AbstractDockerManifestCheckProtocolMethodHandler` resolve through the same
  `dockerFacade.getManifest(...)` GET uses, instead of the old tag-only `findTagAndManifest`
  (removed, along with its one now-unreachable caller and its dead 404 branch). See "H10" above for
  the two further, previously-masked bugs this fix's own live verification surfaced and fixed in the
  same PR (a manifest-list's child-by-digest resolution, and a shared-digest row-ordering bug).
- **B2 (filed as [RPS-1216](https://repsyio.atlassian.net/browse/RPS-1216), fixed)** — Overriding a tag
  (`allowOverride: true`) used to make the PREVIOUS manifest unpullable BY DIGEST, even though nothing
  ever explicitly deleted it: the tag's one `Manifest` row was reused in place, so the row's own digest
  simply became the NEW one. A manifest is now content-addressed (one `docker_manifest` row per image
  and digest, its file stored once at `manifests/<sha256 digest>`), and a tag is a pointer to it: an
  override moves the pointer and the old manifest stays pullable by its digest. `registry-rules.spec.ts`'s
  R7 pins that: `GET manifests/sha256:<old digest>` is `200`, byte-identical, before AND after an
  accepted override of the same tag (it used to be `test.fail`-pinned). Nothing deletes the old manifest
  automatically: it stays untagged (and charged to the repo) until someone deletes it.
- **B3 (fixed by RPS-1216)** — Pushing the SAME already-existing digest under a SECOND tag
  (`registry-rules.spec.ts`'s R9) was probed while this suite was written: both tags resolved with a
  plain `GET`, byte-identical, so a byte comparison could not tell "one shared row, re-parented" from
  "each tag has its own row"; the deeper repro (deleting one tag, checking the other) was left open.
  It was real: the second tag re-parented the first tag's manifest row and the two tags shared one
  storage file named after a tag. A manifest is now one row and one file per digest and a tag only a
  pointer, so a second tag adds a pointer and deleting a tag (panel `DELETE .../tags/{tag}`, which only
  removes the pointer) cannot affect another tag. The protocol has no `DELETE`, so this is pinned by the
  backend integration test `DockerManifestOverrideIT.retagSharesOneRowAndOneFile`, not by R9.
- **sha512 manifest digests (filed as [RPS-1244](https://repsyio.atlassian.net/browse/RPS-1244), fixed)** —
  RPS-1242 made a `sha512:` reference routable, but a manifest pushed by it was stored as a tag-like row
  named `sha512:...` and every response reported the `sha256`. A manifest now stores both digests
  (`digest_sha512` is filled at push time and, for a row an earlier version wrote, by the manifest-layout
  repair job or the next identical push), so it is served by either, and `Docker-Content-Digest` (and the
  push's `Location`) carry the algorithm the client used: a reference by `sha512` gets the `sha512` digest
  back, a tag or a `sha256` reference the `sha256`. A push by digest never creates a tag. A wrong `sha512`
  reference is still `400 DIGEST_INVALID`. `registry-rules.spec.ts`'s R14 pins it with raw HTTP.
- **B4 (fixed by RPS-1110, #461; R5 now pins the refusal; the text below is the original finding) (pre-existing story, [RPS-1110](https://repsyio.atlassian.net/browse/RPS-1110) — commented with
  this live evidence, not a new ticket)** — An unknown manifest `Content-Type` (anything outside the
  5 known docker/OCI types) answers a flat `500 UNKNOWN`, not a `4xx`: `saveManifest`'s `switch`
  throws a bare `IllegalArgumentException("unsupportedMediaType")`, which has no `ErrorHandler`
  mapping. The repo's `Image` row for that image name is ALSO already created by this point
  (`getOrCreateImage` runs before the `Content-Type` switch), so even the failed attempt leaves
  a row behind. Confirmed live: `registry-rules.spec.ts`'s R5.
- **B5 (fixed by RPS-1116; R12 now pins `400 MANIFEST_INVALID`; the text below is the original finding) (pre-existing story, [RPS-1116](https://repsyio.atlassian.net/browse/RPS-1116) — commented with
  this live evidence, not a new ticket)** — A config blob missing BOTH `os` and `architecture`
  crashes the manifest push with the same flat `500`: `extractPlatform`'s `org.json`
  `getString("os")`/`getString("architecture")` throws a bare `JSONException`, also unmapped. Low
  real-world impact (every real client always sends both), but the same class of bug as B4.
  Confirmed live: `registry-rules.spec.ts`'s R12.
- **B6** — _Not a bug, a protocol-inherent design point, flagged for the coordinator's awareness
  only_ — a refused manifest push (403/404/400/500 alike) leaves any blobs it uploaded JUST BEFORE
  the refusal stored, with `Layer` rows, and no GC path except deleting the whole image/tag (the
  `DELETE /api/docker/images/{repo}/{image}` /`.../tags/{tag}` routes). This is inherent to the
  Registry v2 wire protocol itself (blobs always go up before the manifest that references them can
  even be validated) — not something the Docker protocol implementation could avoid without
  deviating from the spec. Confirmed live, `registry-rules.spec.ts`'s R6 (`expectNothingStored`
  deliberately does NOT assert the refused blobs are absent, for exactly this reason).

### Docker protocol-specific suite (step 5g, RPS-294)

`tests/docker/protocol-specific.spec.ts` ports `repsy-cloud`'s own e2e harness's docker
"multi-platform" case — with one deliberate, evidence-backed deviation from what that file actually
does, decided by the gating hypothesis (HD-1) below.

- **`repsy-cloud`'s own "multi-platform" case does NOT use `crane index append`.** It shells out to
  `docker buildx build --platform linux/amd64,linux/arm64 --push` (its `util.ts`'s
  `dockerBuildxAndPush`), fronted by `docker buildx create` with a `docker-container` driver — a
  full BuildKit daemon, needing exactly the `--privileged`/root-started-daemon/shared-image-store
  machinery this runner's own "Why no daemon" section above already rejects. Porting that literally
  was never an option here; the implementation plan's own HD-1 asked instead whether the daemonless
  `crane` binary this runner already uses everywhere else could build a genuine multi-arch index on
  its own.
- **HD-1 (gating), confirmed live**: `crane index append -m <ref1> -m <ref2> -t <indexRef>` is
  entirely daemon-free and needs nothing beyond the plain manifest-PUT wire calls this server
  already supports for a single-platform image. Read from the source FIRST:
  `AbstractDockerProtocolTxFacade.saveManifest`'s own `switch` (`repsy-protocols/docker`) routes
  `OCI_IMAGE_INDEX`/`DOCKER_MANIFEST_LIST` to `createManifestList`, a genuinely distinct,
  purpose-built code path — not the flat-500 `default -> throw new
IllegalArgumentException("unsupportedMediaType")` branch B4/RPS-1110 above pins for a truly unknown
  `Content-Type`. `createManifestList`'s own `findPlatformManifests` (same file) is what makes "push
  every child by digest FIRST" a hard SERVER rule, not just client politeness: it `getResource()`s
  each `platformManifest.getDigest()` by file name and throws `ItemNotFoundException
("resourceNotFound")` if that digest was never separately stored, so an index referencing a
  dangling child is refused outright, never silently accepted.

  Confirmed against the already-running local stack with `crane -v index append`, traced live: it
  HEADs each platform ref's manifest (already pushed by TAG in an earlier `crane push`), then
  RE-PUTs each one's exact bytes under its OWN digest as the manifest reference (`PUT
.../manifests/sha256:<digest>`, `201` both times — exactly the "a real client always pushes an
  index's children by digest first" comment `registry-rules.spec.ts`'s R13 already left for a
  hand-built RAW probe, here confirmed by a REAL client, unprompted), then `PUT`s the assembled
  index itself under the requested tag — `Content-Type: application/vnd.oci.image.index.v1+json` by
  default (crane's own default family), or `application/vnd.docker.distribution.manifest.list.v2
+json` with `--docker-empty-base` (both media types pinned by this suite's two tests) — `201`,
  `Docker-Content-Digest` echoing the index's own digest. `crane manifest <indexRef>` (no
  `--platform`) then lists both `platform` entries with their exact `architecture`/`os`, matching
  the two earlier pushes' own manifest digests exactly; `crane pull
--platform=linux/arm64 --format=oci <indexRef> <dir>` resolves to the ARM64 child specifically —
  proven by reading the PULLED config blob's own `architecture` field back out, not merely trusting
  the index's platform label.

- **HD-2 (BuildKit attestation manifest inside multi-platform index): fixed (RPS-1731)**. Pushing an
  attestation manifest the real way BuildKit's `docker buildx build --attest` does -- empty config, no
  subject (it is referenced as an entry in an index's `manifests[]` array instead), pushed with a
  real `Content-Type: application/vnd.oci.image.manifest.v1+json` header whose own JSON body omits
  the top-level `mediaType` field (OPTIONAL per the OCI image-spec, and BuildKit does not set it) --
  used to answer HTTP 500: `null value in column "media_type" of relation "docker_manifest" violates
not-null constraint`. `ManifestTxService#createManifest` (`repsy-backend`) took
  `docker_manifest.media_type` from the manifest's own optional JSON field (`manifestInfo.
getMediaType()`) instead of the pushed, required, already-validated `Content-Type` header, so an
  attestation manifest that legitimately omitted it inserted `null` into a `NOT NULL` column. Fixed
  by taking it from the header (`TagForm#getMediaType()`), the same source already used for a
  single-manifest tag's own media type. Proven with a flip-and-fail backend test,
  `DockerManifestPushIT#attestationManifestWithoutBodyMediaTypeIsStored`, and this test (no longer
  `test.fail`-pinned): the index entry's own shape was also corrected to match real BuildKit output
  confirmed against `moby/buildkit`'s attestation-storage spec -- the real OCI manifest media type
  (not a placeholder), platform `unknown/unknown` (present, not omitted), and both
  `vnd.docker.reference.digest`/`vnd.docker.reference.type` annotations.

- No other backend bugs were found while building this suite. R13 (`registry-rules.spec.ts`) had
  already pinned the raw-HTTP shape of an index push; RPS-946 ("Docker image manifest lookup by
  digest fails for per-platform manifests of multi-platform tags", filed independently, status
  Done) turned out to be about the _different_ panel UI endpoint
  (`/api/docker/images/.../manifests/{reference}`), not the registry protocol path `crane`/this
  suite exercises — its own description says the registry path "already resolves such digests"
  (`ManifestService.getManifestByRepoIdAndImageNameAndDigest`), which is exactly what this suite
  confirms live, end to end, with a real client.

### Docker registry API pins: tags/list (RPS-1489), `_catalog`, referrers, `mount=` (RPS-1478 part A)

`tests/docker/registry-api.spec.ts` (RA1, RA1b, RA5 and RA6 remain; raw HTTP through `docker-raw.ts`'s `rawTagsList`/
`rawMountUpload`, no runner change; RA2 to RA4, the `_catalog` and referrers pins, moved to the Java ITs `DockerCatalogIT` and
`DockerReferrersIT`, RPS-2738) pins what the Docker server does
with the distribution spec: `tags/list` (implemented by RPS-1489, RA1) and the parts it does not implement, so the second client family
(skopeo/regctl/oras, RPS-1478 parts B and C) meets a documented, tested surface. Every row was
probed against a live stack first. It is pinned at today's behaviour (no `test.fail`, no ticket
key): a backend story that implements a route flips its own test on purpose (RPS-1489 did for `tags/list`). The proposed story
is in the PR that added this file.

| Request                                                               | Answer (`tags/list`: as listed; the rest: for every caller: admin, deploy token, read-only token, anonymous, unknown repo or image)                                                                                                                                                                                                                                           | Consequence for a real client                                                                           |
| --------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------- |
| `GET /v2/<repo>/<image>/tags/list[?n=&last=]`                         | `200` `{"name": "<repo>/<image>", "tags": [...]}`, tags in lexical order; `n` limits the page, `last` starts after a tag, a `Link: <...?n=N&last=T>; rel="next"` names the next page; `n` that is no number is `400` `PAGINATION_NUMBER_INVALID`; an unknown image is `404` `NAME_UNKNOWN` / `imageNotFound`; anonymous on a private repo is `401` + a `pull` challenge (RA1) | `crane ls`, `skopeo list-tags`, `skopeo inspect <tag>`, `regctl tag ls`, `oras repo tags` list the tags |
| `GET /v2/_catalog[?n=]`, `GET /v2/<repo>/_catalog`                    | the same `404` (RA2)                                                                                                                                                                                                                                                                                                                                                          | `crane catalog`, `regctl repo ls` fail                                                                  |
| `GET /v2/<repo>/<image>/referrers/<digest>[?artifactType=]`           | the same `404`, also for a stored digest (the spec wants `200` + an index, `404` only when the API is unsupported) (RA3)                                                                                                                                                                                                                                                      | `oras discover`, `regctl artifact tree`, `cosign tree` fall back to the referrers tag schema            |
| `GET/PUT manifests/sha256-<hex>` (the tag schema)                     | an absent tag is `404` `MANIFEST_UNKNOWN` / `tagNotFound`; a `PUT` of an OCI image index under it is `201` and reads back byte-identical (RA4)                                                                                                                                                                                                                                | the fallback itself works at the wire level (its `oras attach`/`discover` proof is RPS-1478 part C)     |
| `POST .../blobs/uploads/?mount=<digest>[&from=<repo>]`                | `202` + a new upload session (`Location`, `Docker-Upload-UUID`), never the `201` of a real mount, whether or not the blob exists, in this or another repo, and for a malformed digest too; a read-only token is `401` at the request hop (RA5)                                                                                                                                | copies between two repos of one Repsy upload the bytes instead of mounting them; slower, still correct  |
| `HEAD blobs/<digest>` of a blob another image of the SAME repo pushed | `200`: blobs are stored per repo, not per image (RA6)                                                                                                                                                                                                                                                                                                                         | a same-repo copy never reaches the mount request, a client's own `HEAD` finds the blob                  |

- The `name` of a `tags/list` answer is the repository path of the request URL plus the image, as the
  distribution spec wants: `<repo>/<image>`, and `<owner>/<repo>/<image>` on an owner-scoped registry, where
  the Cloud `UrlParserProperties` overrides `BaseUrlParserProperties.getRepoPath()` (RPS-1520). RA1 builds
  the expected value with `repoPath()`, so it is the same assertion on both targets.
- The unauthenticated `404` of `_catalog` and `referrers` is the router's catch-all (no handler is
  registered for the route), which is why there is not even the `401` Bearer challenge a known route
  such as `GET manifests/<tag>` or, since RPS-1489, `tags/list` gives an anonymous caller (RA1 asserts
  it for `tags/list`; a private repo's real and made-up images get the same `401`, so the route leaks
  nothing), and why a made-up repo cannot be told from a real one. The token endpoint still issues a token for `scope=registry:catalog:*`
  (issuance never reads the scope).
- Helm OCI has its own `tags/list` handler on the same port: `GET /v2/<helm repo>/<chart>/tags/list`
  answers `200` `{"name": "<repo>/<chart>", "tags": [...]}` (RPS-1219; the repository-qualified name
  since RPS-1557) and no pagination; the Docker handler answers the same qualified name and
  paginates. RA1b pins both, side by side (the Helm section's "no `tags/list` handler" notes predate
  RPS-1219).
- `tags/list` is `GET` only: a `HEAD` is still the router's `404` (the spec defines no `HEAD` for
  it). The order is byte order (`v10` before `v2`), computed in Java over the image's tag names, so
  it does not depend on the database collation and `last` pages consistently on PostgreSQL and H2.
  There is no default page size: without `n` every tag of the image comes back in one answer.
- A cross-repo mount never moves a byte: after the `202` the blob is still absent from the
  destination repo (`HEAD` `404`), and appears only once the client's `PUT ?digest=` finishes.
- Not in this file: `oras attach` of an artifact whose layer is the empty descriptor. A manifest
  whose config digest is also one of its layers (`{}` twice, as `oras attach`/`oras push
--config` without files produces) was answered `404` `MANIFEST_BLOB_UNKNOWN` `layerNotFound`
  (RPS-1490, fixed); it is covered in part C (see "Fourth Docker client: `oras`", OR6).

```bash
./run.sh test --protocol docker -b   # -b the first time: builds the docker runner image
```

### Second and third Docker client: `skopeo` and `regctl` (RPS-1478 part B)

`runners/docker.Dockerfile` adds two more daemonless clients next to `crane`, both pinned by ARG (also in
`docker-compose.runners.yml`) and checked at build time (`skopeo --version`, `regctl version`):
`skopeo` v1.24.1, built statically (`CGO_ENABLED=0`, tags `containers_image_openpgp
exclude_graphdriver_btrfs exclude_graphdriver_devicemapper containers_image_docker_daemon_stub`) from the
tag in a throwaway `golang:<GO_VERSION>-bookworm` stage (it publishes no binary, and the distro package
is years old; the build checks out the tag, fails unless `git rev-parse HEAD` is the pinned
`SKOPEO_COMMIT`, and compiles offline from skopeo's own `vendor/`, RPS-1597), and `regctl` v0.11.6, the release binary verified against a pinned sha256 per
architecture. Only the binaries are copied into the runner. `--insecure-policy` makes skopeo need no
`policy.json`/`registries.d`, and nothing else is configured system-wide.

The catalog (password, USER, tokens rw/ro, anonymous public/private, expired/revoked/rotated, override
and no-override) runs unchanged through each client: `skopeo-catalog.spec.ts` and
`regctl-catalog.spec.ts` register `skopeoAdapter`/`regctlAdapter` (`docker-copy-adapter.ts`), titles
`docker[skopeo] > <scenario>`, tags `@skopeo`/`@regctl`. The adapters reuse `docker.ts` for everything
that does not depend on the client (the raw re-PUT/GET probes that give the `Outcome`, the fingerprint,
the round-trip checks) and add only the client's command lines. The published image is the same
hand-built layout `crane push` sends, pushed with its manifest digest pinned (`skopeo copy
--preserve-digests oci:<dir>`, `regctl image copy ocidir://<dir>@sha256:...`; the layout's
`index.json` has no `ref.name`, so regctl needs the digest), so "the consumer got the very image" is the
same digest comparison as for crane. Consuming: skopeo copies into a `dir:` (the registry's manifest
bytes as they are: an `oci:` target would convert a Docker-schema2 manifest and change its digest),
regctl into an `ocidir://`.

Credentials are files, never argv: skopeo reads `REGISTRY_AUTH_FILE` (the `config.json` shape
`renderDockerConfig` already renders), regctl `REGCTL_CONFIG` (`regctl.json`, `{"hosts": {"<host>":
{"tls", "user", "pass"}}}`, mode 0600). The clients run in `clientEnv` allow-list environments
(`sealed-env.spec.ts` has a cell for each). **TLS is decided in one place**, `clients/docker-tls.ts`:
today the stack is plain HTTP, so skopeo gets `--tls-verify=false` (it tries `https://` first and falls
back to `http://` only with it, confirmed: "server gave HTTP response to HTTPS client") and regctl `"tls":
"disabled"` (neither treats `localhost` as insecure the way crane does); an `https:` repo URL turns both
back on, `REPSY_E2E_INSECURE_REGISTRY` makes them skip verification only.

Probed live (skopeo 1.24.1, regctl 0.11.6):

| Behaviour                           | skopeo                                                                                                                                                                                           | regctl                                                                                                                                                                                                                                                                                                      |
| ----------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Token scope                         | `pull,push` for a copy in, `pull` out; `*` for `delete`, accepted for the admin at the first request (no round trip)                                                                             | `pull,push`; never asks for `delete` first                                                                                                                                                                                                                                                                  |
| Delete                              | `delete <tag>` resolves the digest and deletes it: the manifest and EVERY tag go (crane deletes the tag only)                                                                                    | `tag delete` removes the tag only; `manifest delete` needs a digest and removes the manifest and its tags; both get one `401 insufficient_scope` naming `repository:<repo>/<image>:delete`, then `202`                                                                                                      |
| Deploy token (rw)                   | delete refused, `unauthorized`, nothing removed                                                                                                                                                  | both deletes refused, nothing removed                                                                                                                                                                                                                                                                       |
| Blob upload                         | `POST` + one `PATCH` + `PUT ?digest=`                                                                                                                                                            | asks for a mount first and logs `Failed to mount blob ... blob mount returned a location to upload` (WARN, RA5), then uploads                                                                                                                                                                               |
| Copy between two repos of one Repsy | destination has the identical manifest bytes and blobs (`SK1`)                                                                                                                                   | same (`RC2`)                                                                                                                                                                                                                                                                                                |
| Anonymous                           | a public repo pulls (the token endpoint answers `200` to an anonymous `pull` token of a public repo, `401` + `Basic` for a private one); its anonymous push is refused by the catalog's own cell | same                                                                                                                                                                                                                                                                                                        |
| Tag listing                         | `list-tags` prints the tags, sorted (RPS-1489); a plain `skopeo inspect <tag>` works and its `RepoTags` is the same list (it used to fail without `--no-tags`)                                   | `tag ls` lists the tags (RPS-1489); `repo ls` fails with the `404` envelope (no `_catalog`)                                                                                                                                                                                                                 |
| Multi-arch                          | `copy --all` keeps the index digest and children; `inspect --override-arch` picks the child                                                                                                      | `image copy` copies the list and its children; `--platform` resolves the child                                                                                                                                                                                                                              |
| sha512 (RPS-1244)                   | not exercised                                                                                                                                                                                    | an image addressed by its sha512 digest (`regctl image mod --digest-algo sha512`) copies in by that digest and is served under it (`RC4`); copied to a TAG instead it is stored but regctl fails the copy on the sha256 answer of a tag push (`RC4b`, RPS-1594; RPS-1607 decided to keep the sha256 answer) |

`client-tag-list.spec.ts` proves `tags/list` with the real clients (RPS-1489): `crane ls`, `skopeo
list-tags`, `skopeo inspect <tag>` (without `--no-tags`) and `regctl tag ls` list the three tags of a
pushed image in lexical order; `crane catalog` and `regctl repo ls` still fail with the registry's
`unknownPath` (RA2, no `_catalog`). `oras` is in its own section below; not covered: the HTTPS leg (RPS-1474).

```bash
./run.sh test --protocol docker -b               # -b the first time this runner image changes
./run.sh test --protocol docker --grep "@skopeo"  # or "@regctl"
```

### Fourth Docker client: `oras` (RPS-1478 part C)

`oras` v1.3.4 (`ORAS_VERSION`, `ORAS_SHA256_AMD64`/`ORAS_SHA256_ARM64` in `runners/docker.Dockerfile` and
`docker-compose.runners.yml`; a release tarball checked against its sha256, `oras version` checked at build
time) is the OCI ARTIFACT client: it pushes arbitrary files with an `artifactType`, attaches referrers (an
SBOM, a signature) to an image and copies them. `clients/docker-oras.ts` opens a session per credential:
`oras login --password-stdin` into an isolated `--registry-config` file inside the invocation's private `HOME`
(oras's own auth store, the secret on stdin and never in argv), `clientEnv` allow-list environment
(`sealed-env.spec.ts` has a cell), TLS from `docker-tls.ts` (`--plain-http` today; `--from-plain-http`/
`--to-plain-http` for `copy`). It has no scenario-loop adapter: `tests/docker/oras.spec.ts` (tag `@oras`) pins
what it does that the image clients never reach. Probed live (oras 1.3.4):

| Behaviour                                               | What oras does against Repsy                                                                                                                                                                                                                                                                                                                                                                                                                 |
| ------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `push` / `pull` / `manifest fetch` / `blob fetch` (OR1) | an OCI artifact manifest (`artifactType`, config `application/vnd.oci.empty.v1+json`, a file layer with a custom media type and a `title` annotation) is stored as sent and reads back byte-identical, by tag and by digest; `--config <file>:<type>` stores that config and the type becomes the artifact type                                                                                                                              |
| `attach` (OR2)                                          | never asks the referrers API: the `201` of the referrer PUT has no `OCI-Subject` header, which oras-go reads as "no referrers API", so it takes the spec's FALLBACK: `GET manifests/sha256-<hex>` (`404`, then the existing index), `PUT` an OCI image index under that tag listing the referrer                                                                                                                                             |
| the fallback index tag (OR2)                            | an ordinary tag (RA4): raw HTTP and `crane manifest <repo>/<image>:sha256-<hex>` read the same bytes; a read-write deploy token can attach, a read-only one is refused (`401`) and the index does not change                                                                                                                                                                                                                                 |
| `discover` (OR3)                                        | **fails** by default: it asks `GET .../referrers/<digest>`, gets `404` WITH `NAME_UNKNOWN` (RA3) and oras-go reads that code as "repository not found", not as "API unsupported". `--distribution-spec v1.1-referrers-tag` works (`--format json`, `--artifact-type` filter)                                                                                                                                                                 |
| `copy` (OR4)                                            | between two repos of one Repsy the artifact arrives byte-identical (oras asks for a mount, gets the `202` fallback of RA5, uploads); `-r` fails like `discover` unless `--from-distribution-spec` and `--to-distribution-spec` are both `v1.1-referrers-tag`, then the referrer and its index tag are copied                                                                                                                                 |
| `manifest delete` (OR5)                                 | deletes by digest (a tag reference resolves first: every tag of the manifest goes), asked for the `delete` scope up front (token scope `repository:<repo>/<image>:delete,pull`, seen through a logging proxy: no `insufficient_scope` round trip, unlike crane/regctl); a rw deploy token is refused. Deleting a REFERRER fails on the same referrers-API probe unless the tag schema is forced, which also removes its entry from the index |
| `repo tags` / `repo ls` (OR7)                           | `repo tags` lists the tags (RA1, RPS-1489); `repo ls` fails with `unknownPath` (RA2, no `_catalog`)                                                                                                                                                                                                                                                                                                                                          |

Backend follow-up (not built by RPS-1489, which implemented `tags/list` only): implementing `GET /v2/<repo>/<image>/referrers/<digest>`
(or, at the least, answering the missing route with a `404` that does not carry `NAME_UNKNOWN`) makes
`oras discover`, `oras copy -r` and `oras manifest delete` of a referrer work without forcing the tag
schema; the `discover`/`copy -r`/referrer-delete halves of OR3/OR4/OR5 then flip on purpose (with RA3).

**RPS-1490 (OR6).** A manifest whose config digest equals one of its layer digests, or that lists the
same layer digest twice, is stored: `PUT manifests/<ref>` answers `201`. It used to answer `404
MANIFEST_BLOB_UNKNOWN / layerNotFound` although every blob was stored, because `verifyLayers` handed the
duplicate digests to `LayerTxService.isAllExistsByRepoIdAndDigests`, which compared their number with the
number of distinct rows found; both now work on the distinct digests. The OCI spec allows both shapes. Real
clients produce them in three places, each a case here: `oras push --artifact-type X` without files and
`oras attach` with only an annotation (both send `{}` as the config AND the one layer), and `oras push` of
two files with identical bytes; OR6d does the same with raw HTTP.

```bash
./run.sh test --protocol docker -b               # -b the first time this runner image changes
./run.sh test --protocol docker --grep "@oras"
```

## Helm runner

Repsy implements **two independent wire protocols** for Helm on the same protocol port: OCI
distribution-spec (`GET|HEAD|PUT /v2/<repo>/<chart>/manifests|blobs/...`, what `helm push`/`helm
pull oci://` speak) and the classic ChartMuseum protocol (`GET /<repo>/index.yaml`, `GET
/<repo>/charts/<file>.tgz`, `POST /api/<repo>/charts` / `POST /<repo>/api/charts`, `DELETE
/<repo>/api/charts/<name>/<version>`, what `helm repo add`/`helm pull --repo`/the `cm-push` plugin
speak) — different path parsers, different handler classes, different override-check placement,
different error envelopes (an OCI JSON envelope on `/v2/...`, the panel envelope or a bare body
elsewhere). This harness therefore runs the **shared catalog twice**, as two adapters sharing one
runner/project and one `RepoType.HELM` repo:

- **`helmAdapter`** (`protocol: 'helm'`, `clients/helm.ts`) — real `helm push`/`helm pull
oci://...`, both flags `--plain-http` (derived unconditionally from `REPSY_REPO_BASE_URL`'s
  scheme, confirmed live H3: unlike `crane`, Helm has no localhost auto-detection).
- **`helmClassicAdapter`** (`protocol: 'helm-classic'`, `clients/helm-classic.ts`) — real `helm
cm-push` (the chartmuseum/helm-push plugin v0.11.1, installed at build time into a shared,
  read-only `HELM_PLUGINS` dir, `runners/helm.Dockerfile`) and `helm pull --repo`.

The only harness-wiring change either needed: `fixtures.ts`'s `REPO_TYPE_BY_PROTOCOL` maps
`'helm-classic'` to the SAME `RepoType.HELM` as `'helm'` (the seeder derives repo names from the
`RepoType`, so both adapters' repos are named `e2e-<runid>-helm-<n>`, never colliding since every
test gets its own `Seeder`/run id), and `catalog.ts`'s `no-override` scenario gets
`expectByProtocol: { helm: { publish: 'conflict' }, 'helm-classic': { publish: 'conflict' } }` — a
real `409` in both modes, confirmed live (like nuget). Every other scenario's shared, maven-pinned
`expect` already matches both Helm modes unchanged (single-hop Basic auth in both, no
releases/snapshots concept in either — `protocols` excludes helm/helm-classic from
`maven-releases-off`/`maven-snapshots-off`/`redeploy-*-off`/`snapshot-*`, grep-confirmed no Helm
code reads either repo setting).

```bash
./run.sh test --protocol helm -b   # -b the first time: builds the helm runner image
```

### Chart fixture

`clients/helm-chart.ts`'s `buildChart` hand-assembles a chart `.tgz` (one `<name>/` directory:
`Chart.yaml` rendered from a mustache template, `values.yaml`, `e2e-marker.txt` — a fresh random
marker per publish), packed with `docker-image.ts`'s own `buildTar` (a minimal ustar builder, mtime
0, no pax headers) and gzipped — deliberately never `helm package`, the same "own the exact bytes"
reasoning as every other hand-built-artifact adapter here. Confirmed live (H17): Helm 4.3.0's
loader accepts this exact shape for both `helm push` and `cm-push`.

### Two corrections found only by running the real client (not in the original plan)

Both surfaced as every "ok"-expected scenario failing outright the first time the real suite ran
inside the container, and were root-caused with `helm --debug` and hand-built minimal repros
(neither is a Repsy backend bug — both are this adapter's own client-usage mistakes, fixed in
`helm.ts`/`helm-classic.ts` before any test was pinned against them):

- **`helm push` takes a REPO-level ref, not a chart-level one.** `helm push <tgz> oci://<host>/
<repo>` is correct; `oci://<host>/<repo>/<chart>` (this adapter's first attempt, by analogy with
  `helm pull`, which DOES need the chart segment) makes Helm append the chart's OWN name from its
  `Chart.yaml` a SECOND time (`pkg/pusher/ocipusher.go`: `ref = path.Join(<host>/<repo>,
meta.Name) + ":" + meta.Version`), so the blob-upload/manifest requests land on a doubled path
  (`/v2/<repo>/<chart>/<chart>/blobs/...`) that 404s with `NAME_UNKNOWN`/`unknownPath` — confirmed
  live, reproduced with `helm --debug` and fixed by using `ociRepoRef(repoName)` (no chart
  segment) for `helm push`, keeping `ociChartRef(repoName, chart)` (WITH the chart segment) for
  `helm pull`, which has no local chart metadata to derive a name from.
- **`helm pull --destination <dir>` does not create `<dir>` itself.** Unlike `crane pull
--format=oci` (which does), a `helm pull` into a destination directory that does not exist yet
  downloads successfully (prints `Pulled:`/`Digest:`) but then fails to persist the file
  (`Error: open .../<file>.tgz<random>: no such file or directory`), exit 1 — confirmed live. Both
  `resolve()` functions now `fs.mkdir(pulledDir, { recursive: true })` before calling `helm pull`.

### `helm cm-push` repackages the chart -- confirmed live, a genuine plan deviation

The plan assumed `cm-push`, like every other real client here, sends a file's bytes VERBATIM.
Confirmed live that it does **not**: `cmd/helm-cm-push/main.go`'s `push()` always calls
`helm.GetChartByName` (`loader.Load`, for a `.tgz` OR a directory) and then
`helm.CreateChartPackage` (`chartutil.Save`) to build a FRESH package in a temp dir, which is what
actually gets POSTed — so the classic-stored bytes for a `cm-push` are a repackaged chart, never
byte-identical to the file this adapter built (same logical content, different tar/gzip layout).
This does not break the adapter's design (the plan's own byte-identical-re-POST pattern already
overwrites whatever `cm-push` stored with this adapter's own known bytes for every `ok` outcome),
but it does mean `seedPublish()` cannot trust `sha256(tgzBytes)` for what actually landed in
storage — it reads back an admin download right after a successful `cm-push` and hashes THAT
instead (`helm-classic.ts`'s file header has the full reasoning). `helm push`'s OCI chart layer has
no such issue: `pkg/registry/client.go` reads the file's bytes directly, confirmed live (the served
layer digest always equals `sha256(tgzBytes)`).

### Scenario mapping onto the shared catalog

| scenario (shared catalog)                                                | helm (OCI)                  | helm-classic                | note                                                                                                                                                                                                |
| ------------------------------------------------------------------------ | --------------------------- | --------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `no-override` (2nd publish, `allowOverride:false`)                       | `409 conflict`              | `409 conflict`              | `ItemAlreadyExistException("chartAlreadyExists")` in each mode's own override check, confirmed live (OCI: `DENIED`/`chartAlreadyExists` OCI body; classic: the panel `chartAlreadyExists` envelope) |
| `override` (2nd publish, `allowOverride:true`)                           | `201 ok`                    | `201 ok`                    | OCI: the manifest row is updated in place (chart-version row is NOT, see B-H2); classic: `update` overwrites the stored file AND refreshes the version row's digest                                 |
| `token-ro` publish                                                       | `401 unauthorized`          | `401 unauthorized`          | single-hop Basic in both modes, no token exchange to succeed at                                                                                                                                     |
| `anonymous-public` consume                                               | `200 ok`                    | `200 ok`                    | public + READ skips `HelmHeaderPreProcessor` in both modes                                                                                                                                          |
| `maven-releases-off`/`maven-snapshots-off`/`redeploy-*-off`/`snapshot-*` | n/a                         | n/a                         | `protocols` excludes helm/helm-classic — no releases/snapshots concept in either mode                                                                                                               |
| everything else                                                          | matches the shared `expect` | matches the shared `expect` | unchanged                                                                                                                                                                                           |

`registry-rules.spec.ts` additionally pins (R1-R14, mirroring the plan's own numbering, covering
BOTH modes): the `/v2/` ping is Docker's own, not Helm's (R1); the OCI auth matrix — single-hop
Basic, no token exchange (R2); blob upload flows — monolithic, chunked, wrong digest, dedup (R3);
OCI manifest push validation — missing blob, malformed JSON, empty layers, a MISSING (not merely
empty) `Content-Type` (R4, **B-H7**); the OCI override rule (R5; its `DENIED` code is in `HelmRegistryRulesIT`, RPS-2738); `GET tags/list` is served (`200`, R8,
**B-H3**, RPS-1219); classic upload rules — missing `chart` part (plain text, no envelope),
Chart.yaml validation (R11b, minus the missing Chart.yaml, name and version, now `HelmRegistryRulesIT`), uppercase names, both classic routes accepting the same request (R11);
classic read auth — bare 401 on a private repo, 200 with credentials, anonymous 200 on a public one
(R12); `index.yaml`'s shape (R13, **B-H8**); and `DELETE` removing a chart from both the classic
index and, for an OCI-pushed chart, its manifest too (R14).

### H1-H18, confirmed live

Every hypothesis was probed against a running instance (`./run.sh local up`) before any adapter
code was written — first with the real `helm`/`helm cm-push` binaries run directly against the
stack (both from the host and inside the `helm` runner container), then with raw HTTP
(`curl`/`tsx` scripts using `helm-raw.ts` directly). **H1, H4, H3, H9 gated the whole design and
were probed first, as instructed.**

- **H1** (does `helm registry login` fail with a WRONG password?): **the plan's own predicted
  answer was right, confirmed live at the time** — it did NOT fail. `helm registry login
localhost:9090 --plain-http -u <user> --password-stdin` with an intentionally wrong secret used to
  print "Login Succeeded", exit 0, and write the (wrong) credential into `HELM_REGISTRY_CONFIG`
  regardless — see **B-H4** below, now fixed by RPS-1220. A wrong password now genuinely fails the
  login (and the push it fronts).
- **H3** (`--plain-http` required for `localhost:9090`): confirmed — without it, `helm registry
login`/`push`/`pull` all fail with `http: server gave HTTP response to HTTPS client`.
- **H4** (`helm pull oci://... --version <exact>` succeeds against Repsy): confirmed, the gating
  result for the whole OCI consume design — a real `helm push` then `helm pull ... --version
<exact>` round-trips with byte-identical content (sha256 verified).
- **H9** (helm-push v0.11.1 loads under Helm 4.3.0 and `cm-push` works): confirmed, WITH ONE
  ADDITION the plan did not anticipate — `helm plugin install <url> --version v0.11.1` alone
  refuses with `Error: plugin source does not support verification. Use --verify=false to skip
verification` (Helm 4 verifies a plugin's signature by default, and this plugin publishes none);
  `--verify=false` (added to the install command, `runners/helm.Dockerfile`) makes the install
  (and every subsequent `cm-push`) work. See "`helm cm-push` repackages the chart" above for the
  one behavioural surprise found once it was actually exercised end to end.
- **H2** (the push wire sequence): confirmed via `helm --debug` — `HEAD` the manifest by tag,
  `HEAD` each blob, only missing blobs get `POST`/`PATCH`/`PUT ?digest=` (concurrently, both blobs
  at once — not sequential, a detail the plan's guess did not call out), then `PUT` the manifest.
- **H5** (`HELM_REGISTRY_CONFIG` shape after `helm registry login`): confirmed —
  `{"auths":{"localhost:9090":{"auth":"<base64 user:secret>"}}}`, the exact shape
  `renderHelmRegistryConfig` renders by hand (pinned literally by "HL1").
- **H6** (every negative credential fails the real client promptly, no hang): confirmed across the
  whole catalog, both modes, well within the 120s test timeout.
- **H7** (an admin re-PUT of the served manifest under the same tag, `allowOverride:true`, answers
  201 and `helm pull` still works afterwards): confirmed, WITH THE CONFIG-BLOB CAVEAT found live —
  see the next paragraph.
- **H8** (served manifest `Content-Type` has no `;charset=` suffix, `Docker-Content-Digest` equals
  `sha256` of the body): confirmed, asserted on every successful OCI round trip
  (`afterSuccessfulRoundTrip`).
- **H10** (`helm pull --repo` works on a private repo with credentials, anonymous on public):
  confirmed, exercised by every catalog scenario via `helmClassicAdapter`.
- **H11 (B-H1)** (`helm pull --repo` of an OCI-pushed chart → 404): confirmed live, cleanly (a
  chart name that never touched the classic route) — "HL4".
- **H12 (B-H2)** (OCI override leaves `index.yaml`'s digest at the old layer): confirmed live —
  "HL5".
- **H13 (B-H3)** (`GET tags/list` → 404; `helm pull oci://` without `--version` fails): confirmed
  live, then fixed by RPS-1219 — "HL2" and "R8" now pin the working behaviour (`200`; the pull succeeds).
- **H14** (timing fits 120s per test; the whole suite twice without a stack reset passes
  identically): confirmed — 43/43 both runs, ~8s wall time each across 12 workers.
- **H15** (`Seeder.cleanup()` deletes a Helm repo with classic charts, OCI blobs and manifests;
  `./run.sh sweep --dry-run` finds nothing): confirmed.
- **H16** (`helm-classic` as a protocol key works end to end through `fixtures.ts`/
  `registerPublishConsumeLoop`): confirmed — unique titles, `RepoType.HELM` shared with `helm`, no
  name collisions.
- **H17** (Helm 4's loader accepts the hand-built ustar tgz for both `helm push` and `cm-push`):
  confirmed live, reused `docker-image.ts`'s own `buildTar`.
- **H18** (classic refusals leave storage/index byte-identical): confirmed — `expectNothingStored`
  held for every refused classic-mode scenario across two full suite runs.

A discovery beyond the H-numbered list, found while making H7 work: an OCI manifest push handler
never reads the CONFIG blob's own bytes (confirmed live — a manifest whose config digest names a
blob that was NEVER uploaded still gets accepted, `201`), but a real `helm pull`'s own client-side
fetch (`oras`'s `Copy`) DOES resolve every blob a served manifest names, config included, and fails
("not found") if one is missing. `publish()`'s re-PUT therefore also raw-uploads a real config blob
(`helm.ts`'s own `buildConfigBytes`) before referencing it, so every "ok"-expected scenario's own
`resolve()` (a real `helm pull`) keeps working — otherwise this would have looked like a server
bug on every successful scenario, when it is actually this adapter needing to satisfy the CLIENT's
own validation, which is stricter than the server's.

### Helm protocol-specific suite (step 5h, RPS-294): already fully covered, nothing added

Step 5h's own plan included a Helm alias-flow sub-scope (`helm repo add <alias> <repoUrl>` + `helm
repo update` + `helm search repo <alias>/<chart>` + `helm pull <alias>/<chart> --version <v>`).
Checked first, as instructed: `tests/helm/classic-publish-consume.spec.ts`'s existing "C1" test
(added in this Helm runner step, "Scenario mapping onto the shared catalog" above) already drives
this exact flow end to end, real `helm` binary, real `cm-push` by repo alias — so this sub-scope was
skipped as already-covered rather than duplicated; see the PyPI protocol-specific suite section
below for the step 5h work that WAS added (PyPI sdist support).

### Dependency resolution (RPS-1479)

`tests/helm/dependency-resolution.spec.ts` proves that what Repsy serves is enough for the real `helm
dependency update`/`build`. `buildChart` (and `writeChartDir`, an unpacked local chart) take
`dependencies: [{ name, version, repository, alias? }]` for `Chart.yaml`; `version` is a semver range.
Charts B (1.0.0, 1.1.0, 2.0.0, a prerelease) and A (depends on B) go into one repo and a local chart
that names only the dependency is resolved. The tests assert `Chart.lock` (name, version, repository and
the `digest`, which is `sha256` of the JSON of [requested, locked] dependencies) and the fetched
`charts/<b>-<version>.tgz` (bytes equal to what Repsy stores; a `cm-push` repackages, so they are read
back from the download route), never just an exit code. Classic (ChartMuseum): the highest B in `^1.0.0`
from `index.yaml` with a read-only token in the `helm repo add` entry (`@alias` too), `~`, `>=`,
interval, exact and prerelease ranges on a public repo with no repo entry at all, `build` replays the
lock while `update` moves it (an edited `Chart.yaml` is refused), a private repo without the credential
is a bare `401`, an unsatisfiable or missing dependency writes nothing, a locked version deleted from the
repo cannot be rebuilt, and a chart pushed through the OCI API resolves via a classic URL (RPS-1217).
OCI: a real `helm registry login`, then `repository: oci://<host>/<repo>` with `--plain-http` resolves
from `tags/list` (RPS-1219) and the layer is byte-identical to the pushed file; without a login helm
stops at "basic credential not found". `helm dependency update` does not recurse into a dependency's own
`dependencies:` (A's are stored in A's chart and printed by `helm show chart`). Since RPS-1557 the
`index.yaml` entry of a chart carries its `apiVersion` and, when it declares any, its `dependencies`
(asserted next to the resolution, plus a real `helm search repo` over the enriched entries), and
`tags/list` names the chart `<repo>/<chart>` like the Docker handler (R8, RA1b).

### Backend bug candidates found while reading and confirmed live (do not fix here)

- **B-H1 (filed as [RPS-1217](https://repsyio.atlassian.net/browse/RPS-1217))** — `index.yaml`
  (`generateIndex`) lists every chart version a repo has, INCLUDING ones that only ever went
  through the OCI route, at `charts/<name>-<version>.tgz` — but the classic download handler
  (`getChart`) only ever reads the classic storage path, which an OCI-only publish never wrote, so
  `GET charts/<name>-<version>.tgz` (and therefore `helm repo add` + `helm
search`/`install`/`pull <repo>/<chart>`, or a raw `helm pull --repo`) 404s (`chartNotFound`) for a
  chart that was only ever pushed via `helm push oci://`. Confirmed live, cleanly (a chart name that
  never touched the classic route): `tests/helm/publish-consume.spec.ts`'s "HL4".
- **B-H2 (filed as [RPS-1218](https://repsyio.atlassian.net/browse/RPS-1218); related to, but
  distinct from, the pre-existing RPS-1111 — see that ticket's description for how)** — An accepted
  OCI override (`allowOverride:true`, different chart bytes, same name:version) updates only the
  manifest row in place; the chart VERSION row (and therefore `index.yaml`'s `digest` field, and the
  panel's own version-detail DTO) stays at the OLD layer digest. Confirmed live: "HL5".
- **B-H3 (filed as [RPS-1219](https://repsyio.atlassian.net/browse/RPS-1219), fixed; the text below is the
  original finding)** — There was no
  `GET /v2/<repo>/<name>/tags/list` handler at all (`404` with OCI code `NAME_UNKNOWN`, msgId
  `unknownPath`), although `HelmProtocolFacade.listTags`/`HelmOciTagListInfo` exist (used only by the panel's
  own `GET /api/helm/charts/{repo}/{packageName}/tags`). Helm's own `ValidateReference` calls `Tags(...)`
  whenever `--version` is empty or a semver CONSTRAINT, so a real `helm pull`/`install`/`show
oci://.../<chart>` without an EXACT version fails outright against Repsy. Confirmed live: "HL2",
  "R8".
- **B-H4 (filed as [RPS-1220](https://repsyio.atlassian.net/browse/RPS-1220), fixed)** — Lived in the
  DOCKER provider's token endpoint, surfaced through Helm's shared `/v2/` ping: `helm registry
login` used to succeed with a WRONG password. Docker's `/v2/token` answered the ping's own
  OAuth2-form POST (no `Authorization` header at all — oras-go's `ForceAttemptOAuth2` path,
  requesting the wildcard `repository:*:pull` scope) with an ANONYMOUS token, `200`, before any
  credential was ever checked; `helm registry login` treated that `200` as success. Fixed by adding
  a `grant_type=password` branch (gated on `authHeader == null && formCredentials != null`, so the
  existing anonymous/Basic-header paths are untouched) that authenticates the form's
  username/password through the same check the Basic path uses. Confirmed live: "HL1", now genuinely
  failing a wrong-password login (and the push it fronts).
- **B-H5** (observation, resolved as a byproduct of RPS-1215) — used to note that a manifest was
  only addressable by the exact reference it was pushed under (`GET`/`HEAD` by digest of a
  tag-pushed manifest both `404`, affecting any future `helm pull oci://...@sha256:<digest>`).
  RPS-1215's fix (Docker's shared `AbstractDockerManifestCheckProtocolMethodHandler`, which Helm
  OCI rides) makes `HEAD`/`GET` by digest work for a tag-pushed manifest too — not independently
  re-verified with a dedicated Helm-side test here (no real client flow this step drives needs it),
  but the underlying mechanism is the same one `tests/docker/publish-consume.spec.ts`'s "D3" now
  confirms green.
- **B-H6 (closed by RPS-1719, `tests/helm/provenance.spec.ts`)** — Was: not exercised, a repro
  needed a real `helm push` to emit a `.prov` layer, which the harness's own hand-built chart
  fixture never produces. Now exercised with `helm package --sign` (a real GPG key,
  `src/clients/gpg.ts`) + `helm push`: confirmed live, this is NOT a bug. The `.prov` lands as a
  SECOND manifest layer (`application/vnd.cncf.helm.chart.provenance.v1.prov`), AFTER the chart
  layer, never before; `AbstractHelmOciManifestPushProtocolMethodHandler.parseChartLayer` only
  reads `layers[0]` for its own chart bookkeeping and neither rejects nor drops the extra layer;
  the `.prov` blob is stored and served by the same generic by-digest blob routes every other layer
  uses. A real `helm pull --verify` against the signer's public keyring succeeds end to end. One
  client-side (not Repsy) finding: Helm v4.3.0's own `--help` says a `--verify` failure means "the
  chart will not be saved locally" — confirmed live that Helm still writes the unverified files to
  the destination directory despite the non-zero exit and a genuine `openpgp: signature made by
unknown entity` error.
- **B-H7 (pre-existing story, [RPS-1110](https://repsyio.atlassian.net/browse/RPS-1110) — commented
  with this live evidence, not a new ticket)** — An OCI manifest push with NO `Content-Type` header
  at all answers a bodyless `400` — no OCI envelope despite RPS-1039 (`OciErrorBodyAdvice`); RPS-1110
  already lists exactly this handler (`AbstractHelmOciManifestPushProtocolMethodHandler`, "a bare 400
  when ... a header is missing") among its scope. Likewise the classic push handler's `Missing
'chart' part` `400` is plain text, not the panel's own JSON envelope — that one is NOT in
  RPS-1110's scope (the classic route was never meant to carry the OCI envelope, so this is by
  design, not a bug). Confirmed live: `registry-rules.spec.ts`'s R4/R11. (An EMPTY, as opposed to
  ABSENT, `Content-Type` header does not trip this — confirmed live while writing R4: only a truly
  missing header does.)
- **B-H8** (observation) — `index.yaml`'s `digest` field carries a `sha256:` prefix, whereas a real
  `helm repo index` emits bare hex. Low impact: neither `helm repo add`/`update`/`pull`/`install`
  verify it against anything. Confirmed live: `registry-rules.spec.ts`'s R13.

## PyPI runner

`runners/pypi.Dockerfile` copies a pinned CPython (`python:3.14.7-slim-bookworm`'s
`/usr/local/bin/python3.14` + `/usr/local/lib/python3.14` + `libpython3.14.so.1.0`) in from that
official image rather than installing Debian bookworm's own `python3` package (3.11, not pinned to
this story) — the same "copy the toolchain, not the whole image" approach as
cargo.Dockerfile's Rust toolchain / nuget.Dockerfile's .NET SDK. The extra runtime `.so` deps CPython
needs beyond what `node:24-bookworm-slim` already carries were found by `ldd`-ing every stdlib
extension module under `lib-dynload/` and cross-checking against a bare `node:24-bookworm-slim`
container's own `dpkg -l`/`ldconfig -p` (not copied from a generic "python runtime-deps" list): only
`ca-certificates libssl3 libsqlite3-0 libreadline8 libncursesw6 libgdbm6` were missing
(`libbz2`/`libdb5.3`/`libffi8`/`liblzma5`/`libuuid1`/`zlib1g`/`libtinfo6` are already part of the base
image's own dependency closure) — confirmed live, the image built and `python3 -c "import ssl,
hashlib, zlib, bz2, lzma, sqlite3, ctypes, uuid"` succeeded on the FIRST attempt with exactly that
list (H24). `pip==26.2.1`/`twine==7.0.0` are installed once at build time into that same interpreter.
`clients/pypi.ts` builds a wheel directly with `fflate` (`pypi-raw.ts`'s `buildWheel` — **no `python
-m build`/`setuptools`/`wheel`**: a zip with a package dir + marker file, a `.dist-info/METADATA`
carrying only the headers twine 7's `packaging.metadata.parse_email` recognizes, a minimal `WHEEL`,
and a `RECORD` covering every other entry) and runs the real `twine`/`pip` binaries, always as
`python3 -m twine`/`python3 -m pip`, never the console scripts:

- **`publish`**: `python3 -m twine upload --non-interactive --disable-progress-bar --repository-url
<repoBaseUrl>/<repo>/ <wheel>` against the pre-built wheel — no packaging step to precede it, the
  bytes are already on disk. `TWINE_USERNAME`/`TWINE_PASSWORD` carry the credential's
  username/secret for both `token`- and `password`-kind credentials (a token's username is ignored
  server-side either way); `anonymous` leaves both env vars UNSET entirely, which makes twine's own
  `--non-interactive` preflight fail client-side (`NonInteractive: Credential not found for
username.`, exit 1) BEFORE any HTTP request — confirmed live, H4.
- **`resolve`**: `python3 -m pip download --no-deps --only-binary=:all: --no-cache-dir --dest <dir>
<name>==<version>`, with `PIP_INDEX_URL` carrying URL-embedded, percent-encoded Basic credentials
  (`PIP_CONFIG_FILE=/dev/null` so no config file anywhere is ever read). `pip` leaves the wheel under
  `--dest` with its exact original filename (never unpacked), so `AdapterResult.contentSha256` is the
  sha256 of that WHOLE file, exactly like nuget's `.nupkg`/cargo's `.crate`.
- **A real override rule, with the SAME 403 maven already pins**: `AbstractPypiProtocolFacade
.checkOverridePermission` refuses `!allowOverride && isPackageFileExist(...)` with `403
fileAlreadyExists` — matching the shared catalog's `forbidden` pin byte-for-byte, no
  `expectByProtocol` override needed (confirmed live, like docker's/helm's own `no-override`
  bullets). The rule is per FILENAME, not per declared version (see the P3 bug candidate below).
- **The publish-side raw probe IS a byte-identical re-POST** of the exact wheel the client just
  uploaded (the maven/npm/nuget pattern, unlike cargo's prerelease-sibling workaround): every
  `ok`-expected scenario runs with `allowOverride: true` (the fixture default), so the re-POST is an
  accepted, identical replacement; `no-override` gets the same `403` the client got.
- **The consume-side raw probe** is a project-page `GET` (`/<repo>/simple/<name>/`), mirroring
  nuget's flat-version-list-GET / cargo's sparse-index-GET reasoning: every consume expectation in
  the catalog is an authn/authz outcome, and this GET never touches the (possibly P3/P4/P5-affected)
  archive bytes.
- **Fingerprint** (`ProtocolAdapter.fingerprint`/`expectNothingStored`): scoped to the one package a
  scenario's publish targets, like nuget's/cargo's — the project-page body hash (`undefined` when the
  package does not exist at all) plus every listed file's downloaded content hash.
- **No `knownConsumeFailure`/`knownPublishSideEffect`**: none of the confirmed bug candidates (P1-P6
  below) are reachable through the catalog loop's own scenarios (real `twine`/`pip` always send a
  matching filename/version/digest), so no routing-around hook is needed — checked live, not assumed.

```bash
./run.sh test --protocol pypi
```

### Scenario mapping onto the shared catalog

Every catalog scenario that is not maven/nuget-restricted applies to pypi unchanged, with the SAME
`unauthorized`/`ok`/`forbidden` buckets maven already pins — `PypiAuthPreProcessor` throws the same
flat `401` + `WWW-Authenticate: Basic` challenge for every authn/authz failure (no separate
"forbidden" outcome), and `no-override`'s `403 fileAlreadyExists` matches the shared pin exactly. pypi
is never added to `maven-releases-off`/`maven-snapshots-off`/`redeploy-*-off`/`snapshot-*`: the
`releases`/`snapshots` repo settings are never read by any PyPI code at all (grep-confirmed across
both `repsy-protocols/pypi` and `repsy-backend/.../protocols/pypi`, and confirmed live — H23:
`.dev0`/`a1`/`.post1` versions all publish and serve fine regardless of either switch). No data
changes were needed in `catalog.ts` beyond the file-header/inline-comment bullets documenting this
(same as docker's/helm's own "no data change needed" bullets) — verified live, not assumed.

`registry-rules.spec.ts` additionally pins: a read-only token's flat 401 (not 403) with the same
token still able to read (H5); a non-multipart POST answering 404 `unknownPath` and a multipart POST
missing the `content` part answering a bodyless 400 (H11); the no-trailing-slash upload URL spelling
being accepted (H12); invalid archive filenames refused with 400; the 307 redirect to a normalized,
trailing-slashed project page (H14); `HEAD` mirroring `GET`'s status instead of answering 200
unconditionally (RPS-1226, fixed); a pre-release/dev/post version publishing fine
(H23; `releases`/`snapshots` cannot be switched off on PyPI since RPS-1210); and an unknown package/file 404ing. It also pins backend
bugs found while reading the server source and confirmed live (see below), most via `test.fail()`.

### H1-H24, confirmed live

Every hypothesis below was probed against a running instance (`./run.sh local up`) before being
pinned — first with raw `curl`/Node `fetch` probes and a throwaway `python:3.14.7-slim-bookworm`
container (`docker run --network host`), then with the real `twine`/`pip` binaries inside the built
`pypi` runner container. H1-H4 gated the whole design and were probed FIRST, before any adapter code
was written.

- **H1** (twine accepts the real, unknown-field-carrying form; Repsy accepts it): confirmed live, on
  the FIRST attempt — a real `twine upload` of a hand-built wheel against a fresh repo answered `200`,
  twine exit `0`, even with `:action`/`protocol_version`/etc. in the form (Jackson 3's
  `FAIL_ON_UNKNOWN_PROPERTIES` defaults to `false`, as the plan predicted from source).
- **H2** (`pip download` with URL-embedded Basic credentials fetches the wheel from a PRIVATE repo,
  byte-identical): confirmed live — the downloaded file's sha256 matched the uploaded one exactly.
- **H3** (twine streams bytes verbatim): confirmed live — an admin raw download right after upload
  (and after a real `pip download`) both sha256-match the original hand-built bytes exactly.
- **H4** (anonymous fails client-side before any request; pip exits promptly against a private repo
  with no creds): confirmed live — `twine upload` with no `TWINE_USERNAME`/`PASSWORD` and
  `--non-interactive` prints `NonInteractive: Credential not found for username.` and exits 1; `pip
download` with no creds against a private repo exits 1 promptly (`ERROR: Could not find a version
that satisfies the requirement ...`), no hang, no retry storm.
- **H5** (`token-ro` publish is a flat 401, not 403; the same token can still read): confirmed live —
  `401` + `WWW-Authenticate: Basic realm="Repsy"` + the panel's `unAuthorized`
  envelope on publish; `200` on the project-page read with the identical token.
- **H6** (`no-override`: real twine gets 403, raw re-POST gets the same, fingerprint unchanged):
  confirmed live.
- **H7** (`override`: 200, stored bytes AND sidecar replaced; a follow-up `pip download` returns the
  NEW bytes): confirmed live.
- **H8** (the served `href` names exactly ONE repo segment, the RPS-1205 analogue does NOT
  reproduce): confirmed live — `http://localhost:9090/<repo>/<name>/-/<file>`, never a doubled or
  cloud-layout segment.
- **H9** (`data-requires-python=">=3.9"` renders HTML-escaped and pip accepts it): confirmed live —
  `&gt;=3.9` in the served HTML, unescaped back to `>=3.9` by `parseSimplePage`, and every real `pip
download` in the catalog loop succeeds against pages carrying it.
- **H10** (running the suite twice without resetting the stack, both green): confirmed — two
  consecutive `./run.sh test --protocol pypi` runs both passed 29/29 with no stack reset in between.
- **H11** (a non-multipart POST is 404 `unknownPath`, not 400; a multipart POST missing `content` is
  a bodyless 400): confirmed live, exactly as the plan predicted from source (no handler at all
  matches a non-multipart POST, so the router's own catch-all 404 fires, not the upload handler's).
- **H12** (`POST /<repo>` with no trailing slash accepted like `POST /<repo>/`; `POST /<repo>/simple`
  404s `unknownPath`): confirmed live — see RPS-1222 below for why this matters.
- **H13** (the root `/simple/` index has malformed hrefs and no `text/html` content type): confirmed,
  and with an EXTRA quirk beyond the plan's own prediction — the response's `Content-Type` was
  `application/json`, not merely "unset"/defaulted, despite the body being HTML (RPS-1221, fixed).
- **H14** (a non-normalized/no-trailing-slash name 307-redirects to the normalized page): confirmed
  live, both via a raw probe and inside a real-client dedicated test (`publish-consume.spec.ts`'s
  H21 test).
- **H15** (a version/filename mismatch bypasses `allowOverride: false`): confirmed live — see
  RPS-1223.
- **H16** (`badVersionString` used to leave an orphaned, downloadable file+sidecar): confirmed live,
  then fixed by RPS-1124/#508 — see P4.
- **H17** (a missing `sha256_digest` is a 500; a wrong one is served as-is): confirmed live — see
  RPS-1224/RPS-1225.
- **H18** (`HEAD` of a never-published path was 200): confirmed live, then fixed — see RPS-1226.
- **H19** (a real `pip install --no-index --find-links ... --target ...` succeeds and the marker
  survives): confirmed live — `publish-consume.spec.ts`'s dedicated test; the RECORD/WHEEL metadata
  this harness writes is well-formed enough for pip's own installer, not merely for twine's
  `parse_email`.
- **H20** (mixed wheel+sdist upload ordering): NOT built — dropped per the plan's own "if
  time-boxed, drop the sdist entirely" escape hatch; only a wheel fixture exists in this step, so
  `buildSdist`/`src/packages/pypi/` were never created. `twine`'s own `_find_dists`
  wheel-before-sdist ordering is documented in `pypi-raw.ts`'s file header from source, but not
  independently exercised by a dedicated test.
- **H21** (mixed-case/dotted package name round trip): confirmed live — `publish-consume.spec.ts`'s
  dedicated test: a real `twine upload` under `E2E.<runid>.MixedCase`, a raw non-normalized `GET`
  307-redirecting to the normalized page, and a real `pip download` of the same raw name resolving to
  the exact published bytes (pip canonicalizes the requirement name itself before requesting).
- **H22** (negative scenarios in parallel stay under the auth throttle): confirmed — two full
  parallel (12-worker) catalog runs both passed with no 429 observed.
- **H23** (no releases/snapshots rule): confirmed live — `registry-rules.spec.ts`'s dedicated test:
  `1.0.0`/`1.0.0a1`/`1.0.0.post1`/`1.0.0.dev0` all publish and serve fine; since RPS-1210
  `releases`/`snapshots` cannot be switched off on a PyPI repo at all (the settings PUT answers 400
  `releasesSnapshotsUnsupported`, pinned in `ProtocolRepoControllerIT`).
- **H24** (the runner image's stdlib import check passes with the derived apt list): confirmed live
  on the FIRST build attempt — see this section's opening paragraph for the exact package list and
  how it was derived (`ldd` against a live container, not a generic runtime-deps list).

### Backend bug candidates found while reading and confirmed live (do not fix here)

- **RPS-1221 (fixed)** — `packages.ftl` (the root `/simple/` index, rendered by
  `PypiSimpleHandlerPreProcessor`) used to hard-code cloud-layout hrefs,
  `/pypi/<repoName>/simple/<name>/`, that 404 on Repsy OS's single-tenant layout (the real, working
  path is `/<repoName>/simple/<name>/` — no `/pypi/` prefix at all here). A second, narrower quirk
  found only by probing live (not predicted by the plan): the response's own `Content-Type` was
  `application/json`, not `text/html`, despite the body being this same HTML. Low impact — `pip
install`/`download` never fetch the root page, only `/simple/<project>/` — but a real PEP 503 spec
  violation. Fixed: `PypiPackageService.getPackageList` now passes a `repoUri` built the same way
  `PypiStorageService.buildRepoUri` does (`RequestBaseUrlUtils.resolveBaseUrl()` + the repo name),
  `packages.ftl` renders `${repoUri}/simple/${package.getNormalizedName()}/`, and
  `PypiSimpleHandlerPreProcessor` now sets `Content-Type: text/html` explicitly. Confirmed live:
  `registry-rules.spec.ts`'s root-index test.
- **RPS-1222** — The panel's own PyPI config screen (`pypi-config.component.ts`) tells users to
  set `.pypirc`'s `repository=${baseUrl}/${repoName}/simple`, but the upload handler only matches the
  repo ROOT (`POST /<repo>/` or `/<repo>`) — a `twine upload -r <that source>` built from the panel's
  OWN instructions 404s with `unknownPath`. Confirmed live: `registry-rules.spec.ts`'s
  no-trailing-slash/`P2` test.
- **RPS-1662** (fixed) — PEP 440 local versions (`1.0.0+local.1`, `2.1.0+cu118`) were refused with
  `archiveFileNameInvalid`, and once accepted a file would have been read as the release before the `+`. Repsy OS now
  keeps the segment: each `1.0.0+<label>` is its own release, a file belongs to exactly one release (deleting `1.0.0`
  leaves `1.0.0+local.1`, and the other way round), and the upload is refused with `400 archiveVersionMismatch` when
  the form `version` differs from the version in the file name. `local-version.spec.ts`: twine and `uv publish`
  upload a local build, pip and `uv pip` install it by `==1.0.0+local.1` (the project page prints a literal `+`, which
  both clients request as is), `==1.0.0` is PEP 440's to answer (a public pin ignores a candidate's local label, so pip
  may well pick the local build), and the panel lists, describes and deletes a `+` version. The repsy-docs page
  describes the behaviour.
- **RPS-1223** — `checkOverridePermission`/`isPackageFileExist` compares the FORM `version`
  field against the version RE-EXTRACTED from the archive FILENAME (`isFileBelongsRelease`), not the
  filename directly — a form `version` that does not match the filename's own encoded version makes
  an existing file overwritable even under `allowOverride: false`, bypassing the rule entirely.
  Confirmed live: `registry-rules.spec.ts`'s override test (same filename, mismatched declared
  version, `allowOverride: false`, `200` instead of the expected `403`).
  Since RPS-1662 a declared version that differs from the file name's is refused outright, `400
archiveVersionMismatch`, so the same test now pins that answer.
- **P4** (fixed, RPS-1124/#508): `AbstractPypiStorageService.writePackageArchive` (the archive file
  AND its `.sha256` sidecar) used to run BEFORE `PypiPackageService.addOrUpdateRelease`, where
  `ReleaseVersion.of(form.version)` can still throw `badVersionString`, so a validation failure
  after the storage write left an orphaned, directly-downloadable archive+sidecar with no DB row.
  The release rows are now written first, in one transaction, and the archive only afterwards:
  `registry-rules.spec.ts`'s badVersionString test asserts the refused upload is `404` for real.
- **RPS-1224 / RPS-1225** — The `.sha256` sidecar is the client-sent `sha256_digest` form field stored
  VERBATIM, never recomputed or verified against the actual uploaded bytes
  (`uploadForm.getSha256_digest().getBytes()`). A MISSING digest crashes with an unhandled NPE
  (`500`, confirmed live — RPS-1224); a WRONG digest is silently served to every consumer as if
  correct (confirmed live — RPS-1225). Confirmed: `registry-rules.spec.ts`'s two digest tests.
- **RPS-1226 (fixed)** — `HEAD` on ANY path under a pypi repo used to answer `200` unconditionally;
  existence was never checked. Fixed, mirroring the Ruby analogue (RPS-1237):
  `AbstractPypiHeadProtocolMethodHandler` now dispatches per path kind onto existence-only lookups
  (`PypiProtocolFacade.packageExists`/`archiveFileExists`, never `getPackageList`/
  `downloadArchiveFile`) — `/simple/` still always `200` (the path parser already guarantees the repo
  exists), `/simple/<project>/` `200`/`404` on the package's existence (mirroring `GET`'s `307`
  redirect first for a non-normalized name), and `/<project>/-/<file>` `200`/`404` on the archive
  file's existence. Confirmed live: `registry-rules.spec.ts`'s HEAD test.
- **P7** (observation, no test) — `PypiPackageService.updateRelease` (read while investigating
  `addOrUpdateRelease`) throws a bare `IllegalStateException` in what reads as an unreachable branch;
  noted only, not independently confirmed live (no code path in this harness's own scenarios reaches
  it).

### PyPI protocol-specific suite (step 5h, RPS-294)

`tests/pypi/protocol-specific.spec.ts`, ported from `repsy-cloud`'s own e2e harness
(`protocols/pypi/setup.template.py`'s `setup.py sdist bdist_wheel` + `util.ts`'s
`pypiUpload`/`pypiInstall`, which upload a wheel AND an sdist together and never probe an
sdist-only install — read-only reference material, never a target this repo modifies) into real
`twine`/`pip` binaries and a hand-built repo+token layout, this harness's own conventions — never
that harness's own `npx tsx subprocess`/`shelljs`/`setup.py` structure. Goes beyond repsy-cloud's
own coverage: it publishes an sdist-ONLY package (no wheel sibling) and confirms live what a real
`pip install`/`download` does when only a source archive exists — the exact question README.md's
own H20 (PyPI runner section) left open ("dropped per the plan's own 'if time-boxed' escape
hatch").

`buildSdist` (`pypi-raw.ts`) hand-assembles the `.tar.gz` the same way `buildWheel` hand-assembles a
wheel — `docker-image.ts`'s own ustar `buildTar` plus `zlib.gzipSync`, never `python -m build
--sdist`/`setup.py sdist`/`setuptools` (this story's own "own the exact bytes" constraint, and
`runners/pypi.Dockerfile` does not even install `setuptools`). Reading
`PackageStorageUtils.checkArchiveFilename`/`AbstractPypiProtocolFacade.uploadPackage` first showed
why no new server-side probing was needed: the upload grammar already accepts `.tar.gz` alongside
`.whl`/`.zip`, and the handler never reads the form's `filetype`/`pyversion` fields at all — a wheel
and an sdist take the identical server-side code path.

- **A real `twine upload` of a hand-built sdist (no `setup.py`/`pyproject.toml` at all) publishes,
  lists and downloads correctly**: confirmed live — exit `0` on the first attempt (twine's own
  `pkginfo.SDist` metadata parser reads `PKG-INFO` directly and needs neither file); the served
  project page carries the correct `href`/`#sha256=`, and `Requires-Python` (from `PKG-INFO`, via
  twine's form) round-trips through the HTML escape/unescape exactly like a wheel's `METADATA`
  header does.
- **Pip cannot resolve a source-only package on this runner image — live-confirmed, not a Repsy
  bug**: a plain `python3 -m pip download --no-deps --dest <dir> <name>==<version>` (deliberately
  WITHOUT `--only-binary=:all:`, the flag the catalog loop's own `resolve()` always passes) against
  an sdist-only package downloads the archive fine, then refuses to install it OUTRIGHT — `ERROR:
... does not appear to be a Python project: neither 'setup.py' nor 'pyproject.toml' found`, exit
  `1`, promptly, no hang, no build-isolation attempt at all. `buildSdist` (`pypi-raw.ts`)
  deliberately never writes either file (this story's own "own the exact bytes, no setuptools"
  constraint, the sdist analogue of `buildWheel` never invoking `setuptools`/`wheel`), and pip's own
  legacy-vs-PEP-517 project-type detection runs BEFORE it would ever attempt a build — so this is an
  even earlier, simpler failure than a build-isolation dependency fetch (this suite's own initial,
  manual-probe prediction, corrected once the real suite ran — see the spec file's own header). Not
  a Repsy bug — the server already serves the archive correctly (the previous test's own assertions
  prove that); no real client in this harness ships a PEP 517 build backend, that was simply never
  part of `pypi.Dockerfile`'s own toolchain, and this hand-built sdist was never meant to be
  pip-installable from source in the first place. A failed resolve leaves nothing under `--dest`.

The Helm alias-flow sub-scope originally planned alongside this PyPI work (`helm repo add` + `helm
repo update` + `helm search repo` + `helm pull <alias>/<chart>`) turned out to be already fully
covered by `tests/helm/classic-publish-consume.spec.ts`'s existing "C1" test (added in the Helm
runner step) — checked first, confirmed by reading that file, so nothing new was added for Helm in
this step; see the "Helm runner" section above for C1's own coverage.

### uv (RPS-1486)

`uv` is the second PyPI client: the pinned static binary (`UV_VERSION`, copied out of
`ghcr.io/astral-sh/uv` in `runners/pypi.Dockerfile`; `UV_PYTHON` is the CPython the image carries and
`UV_PYTHON_DOWNLOADS=never`). `clients/uv.ts`'s `uvAdapter` (`label: 'uv'`, tag `@uv`, titles
`pypi[uv] > <scenario>`) reuses everything of `pypiAdapter` but the client: `publish`/`seedPublish`
run `uv publish --trusted-publishing never --publish-url <repo>/`, `resolve` runs `uv lock` then
`uv sync --locked` in an isolated project whose `pyproject.toml` names the repo as its default index.
`tests/pypi/uv-catalog.spec.ts` runs the whole shared catalog through it (13 scenarios), and
`tests/pypi/uv-client.spec.ts` (U1-U9) pins what only uv shows:

```bash
./run.sh test --protocol pypi --grep @uv -b   # -b the first time: the runner image gained uv
```

- **Credentials are uv's own**, in a private `HOME` (`clientEnv`, RPS-1446), never argv or a file:
  `UV_PUBLISH_USERNAME`/`UV_PUBLISH_PASSWORD` for a password credential, `UV_PUBLISH_TOKEN` for a
  deploy token (uv sends the username `__token__`; Repsy tries the token by its secret alone), and
  `UV_INDEX_REPSY_USERNAME`/`UV_INDEX_REPSY_PASSWORD` for the named index of the consumer project (so
  neither `pyproject.toml` nor `uv.lock` holds one). `~/.netrc` works too (U3). A plain-http index on
  `localhost` needs no `--allow-insecure-host`; a remote plain-http target gets `UV_INSECURE_HOST`
  under `REPSY_E2E_INSECURE_REGISTRY`, like pip's `PIP_TRUSTED_HOST`. The keyring provider needs the
  `keyring` executable, which the runner does not carry: not covered.
- **`uv publish` sends `sha256_digest`** (and `blake2_256_digest`, ignored server-side), so the
  `sha256DigestMissing` refusal of RPS-1224 does not affect it: it is accepted like twine (captured
  off a local server in U1). A wheel and an sdist in one call are both stored (U2).
- **An anonymous publish** would make uv try "trusted publishing" first (an OIDC request to
  `https://<repo host>/_/oidc/audience`, three retries, then `Missing credentials`); the adapter passes
  `--trusted-publishing never`, so it fails client-side at once, like twine's non-interactive preflight,
  and the outcome comes from the raw companion probe (401).
- **`resolve` is lock + sync**, not `uv pip install`: `uv.lock` records the registry (no credential),
  the canonical download URL and the sha256 the index advertised, and `uv sync` refuses a wheel whose
  bytes differ (U5), so the locked hash is the installed bytes and is what `contentSha256` reports.
  `uv pip install --index-url`, `--require-hashes` (a wrong hash is a hash mismatch, an unpinned
  requirement is refused) and `uv pip compile --generate-hashes` are U4; pip's `--require-hashes` is U9.
- **PEP 691** (U6): uv asks for `application/vnd.pypi.simple.v1+json` first, with HTML fallbacks. Repsy
  has no JSON simple API and answers `200 text/html` to that header and to a JSON-only one (PEP 691
  would also allow a 406 for the latter); uv falls back to the page. Pinned as observed.
- **`uv publish --check-url`** (U7): the same bytes are skipped (exit 0, even on a no-override repo), other
  bytes under the same name are refused by uv before it uploads, and a check URL without credentials
  cannot read a private index, so uv uploads and the repo answers `403 fileAlreadyExists`.
- **A deleted release** (U8; PyPI has no wire delete, the panel is the only way): file, page and HEAD
  404, `uv lock` has no solution, an old lock fails on the 404, and a re-published wheel (fresh bytes)
  is refused by the old lock's hash until it is re-locked. A ranged GET of a wheel answers `206` with
  the right slice.
- **HEAD of a wheel** (U8, U10; RPS-1562, fixed): a `HEAD` answers the `GET`'s `Content-Length`,
  `Content-Type`, `Content-Disposition` and `Accept-Ranges: bytes`, with no body. Before, it answered `200`
  with neither `Content-Length` nor `Accept-Ranges`, so uv's range-request fast path logged "Range
  requests not supported" and streamed the whole wheel; U10 runs `uv pip install -v` and checks the
  message is gone.

## Go runner

Go is the first protocol in this harness with **no official publisher at all**:
`repsy-protocols/golang/README.md`'s "Uploading a Module" section is explicit that Repsy is a push
registry ("Repsy does not run `go mod` commands. You build the zip locally and upload it with a
single `curl`"), and the panel's own `go-config.component.ts` teaches the identical incantation.
So `clients/go.ts`'s `publish`/`seedPublish` drive the REAL `curl` binary directly, and there is
no companion raw-HTTP probe the way pypi's/nuget's/cargo's `publish()` needs one: `curl -w
'%{http_code}'` already reports the raw HTTP status (confirmed live: `--fail-with-body` still writes
the response body to `-o` and prints the status code on a 4xx/5xx, curl exit `22`). `resolve` drives
the REAL `go` toolchain (`go mod download -json`), the consume side every protocol in this harness
gets.

Every module zip is hand-built (`go-raw.ts`'s `buildModuleZip`, `fflate` — never `go build`/
`go mod`), rendered from `go.template.mod`/`hello.template.go` with a fresh random marker packed into
`hello.go`/`e2e-marker.txt`. There is deliberately **no redeploy/prerelease-sibling trick** the way
cargo's adapter needs one: version immutability is unconditional (`allowOverride` is never read
anywhere in either Go package, grep-confirmed), so `no-override`/`override` both simply pin a real
`409` in `catalog.ts` and every scenario's own `publish()` call already IS the real, final attempt.

The decisive design fact, read from `cmd/go/internal/web/http.go` and confirmed live BEFORE any
adapter code was written (H3): a real `go` command refuses outright to pass Basic credentials to an
explicit `http://` `GOPROXY` URL (`refusing to pass credentials to insecure URL: ...`, client-side,
before any request), while the exact same credentials work over `https://` (H4). Since this harness's
own stack is plain HTTP, a credentialed consume needs an in-process HTTPS terminator in front of it —
`clients/go-tls-shim.ts`'s `ensureTlsShim()`, a lazily started, per-worker-process Node
`https.createServer` reverse proxy bound to `127.0.0.1:0`, trusted via `SSL_CERT_FILE` alone (no
`--ca`, confirmed live/H4) pointed at a throwaway certificate/key `runners/go.Dockerfile` generates
ONCE at build time with Go's own `crypto/tls/generate_cert.go`. An anonymous consume, or one already
against `https://` (a remote target), never needs the shim at all (H2).

```bash
./run.sh test --protocol go -b   # -b the first time: builds the go runner image
```

### Scenario mapping onto the shared catalog

Every catalog scenario that is not maven/nuget-restricted applies to go unchanged, with the SAME
`unauthorized`/`ok` buckets maven already pins — `GoAuthenticator` is a bare `ProtocolAuthService`
subclass with no overrides, so every auth outcome (a read-only token's flat 401 on WRITE, an expired/
revoked/rotated/wrong-repo token, a wrong password, anonymous-on-private) matches byte-for-byte,
confirmed live. The ONE data change needed: `no-override`/`override` both get `expectByProtocol: {
go: { publish: 'conflict' } }` — a REAL, UNCONDITIONAL `409` (`goModuleVersionAlreadyExists`),
confirmed live, since `allowOverride` is never read at all (so, like cargo's own deliberate note,
`override: true` does NOT make a redeploy succeed for go either). go is never added to
`maven-releases-off`/`maven-snapshots-off`/`redeploy-*-off`/`snapshot-*`: it has no releases/snapshots
rule at all (grep-confirmed: no Go code reads either repo setting) and no SNAPSHOT-file concept.

`registry-rules.spec.ts` additionally pins (raw HTTP, no `curl`/`go` client): the read-only-token auth
matrix (R1); every accepted upload-URL spelling — no suffix, `.zip`, and even `.mod` with a zip body,
G6 (R2); `Content-Sha256` verified when present (case-insensitively), ignored when absent (R3);
immutability + no storage side effect under BOTH `allowOverride` settings (R4/H9); zip-validation
errors leaving nothing stored (R5); `@v/list`'s real-semver sort and text/plain-404-for-unknown-module
shape (R8, RPS-1428); `@latest`'s DB-backed highest-version selection (R9); a malformed module path's bodyless
400 (R11); `sumdb/supported` 404ing on both ports (R12/G9); over-long module-path/version refusal
(R13); a deleted version's clean re-upload, never a `410` (R14/RPS-1230); `HEAD` answering the status
and headers of its `GET` for every module file (R15/H17, RPS-1465; it was a `404` for every path); and that `releases`/`snapshots` are never read
(R16).

### H1-H20, confirmed live

Every hypothesis below was probed against a running instance (`./run.sh local up`) with raw
`curl`/Node `fetch` and a throwaway `golang:1.27.1-bookworm` container (`docker run --network host`)
BEFORE any adapter code was written — H1-H4 and H12 gated the whole design.

- **H1** (Repsy is push-only: a raw PUT of a hand-built zip lands `.mod`/`.zip`/`.info` and
  `@v/list` lists it; nothing contacts an upstream): confirmed live on the FIRST attempt.
- **H2** (`go mod download -json` against a public repo, no credentials, no shim, succeeds; `Zip`
  bytes sha256 equal the uploaded ones; `Dir/e2e-marker.txt` exists; `Sum`/`GoModSum` equal the TS
  dirhash reference): confirmed live — see `publish-consume.spec.ts`'s dedicated cross-check test.
- **H3** (a credentialed `http://` `GOPROXY` fails client-side, exit 1, "refusing to pass
  credentials to insecure URL"): confirmed live, gating the whole TLS-shim design (see "Go runner"
  above) — also pinned as a real-client test, `publish-consume.spec.ts`'s plain-http-creds test.
- **H4** (through the shim, the same command succeeds on a PRIVATE repo with `SSL_CERT_FILE` alone,
  no `--ca`; both `user:password` and `token:<deploy-token>` work): confirmed live.
- **H5** (`/usr/local/go` copied into `node:24-bookworm-slim` runs `go version`/`go mod download`/
  `go build` with no extra apt packages beyond `curl ca-certificates`; `go run generate_cert.go`
  works at build time): confirmed live — `runners/go.Dockerfile` built clean on the first
  attempt.
- **H6** (`go get`, then `go build`, then running the binary, prints the marker): confirmed live —
  `publish-consume.spec.ts`'s dedicated test.
- **H7** (no toolchain download attempt, no sumdb traffic): not independently wire-traced, but
  inferred with high confidence from `GOTOOLCHAIN=local` (a version mismatch would fail loudly, and
  none did across the whole suite) and `GONOSUMDB=e2e.repsy.test` plus the module domain's own
  non-resolution (the `.test` TLD never dials out at all) — no test failed in a way a toolchain/sumdb
  fetch attempt would produce (timeout/DNS error), across two full local runs.
- **H8/H19** (the wire sequence for an exact-version consume includes `.info`, `.mod` and `.zip`):
  confirmed live — `publish-consume.spec.ts`'s TLS-shim wire-trace test asserts all three routes were
  requested for one `go mod download`.
- **H9** (a duplicate PUT is refused with 409 under both `allowOverride` settings; stored files
  unchanged): confirmed live — `registry-rules.spec.ts`'s R4 test.
- **H10** (every negative scenario fails the client promptly, no retry storm): confirmed — the whole
  negative-scenario `test.describe` block (parallel, 12 workers) completed in under a second per
  scenario across two full runs, and `go` itself has no built-in HTTP retry logic.
- **H11** (`Seeder.cleanup()` deletes a Go repo holding modules/versions; a sweep afterwards lists
  nothing): confirmed by construction — every test in this suite ran under the shared `seeder`
  fixture and left no `e2e-*` repos behind (checked with `./run.sh sweep --all --dry-run` after the
  full verification run, see "Verification" below).
- **H12** (the `fflate` zip, no directory entries, passes both Go's entry-prefix check and its unzip
  check): confirmed live — the very first raw PUT/`go mod download` round trip succeeded.
- **H13** (Repsy's `.info` `Time` parses into a real instant): confirmed live —
  `afterSuccessfulRoundTrip`'s check runs on every `ok`/`ok` catalog scenario.
- **H14** (the panel's literal curl, no `Content-Type`, is accepted): confirmed live while probing
  R2/R3 — every raw upload in this suite that omits `Content-Type` still succeeds; the adapter itself
  sends one explicitly regardless (this file's header, the maven-adapter lesson).
- **H15** (parallel workers each start their own shim on an ephemeral port; two consecutive full
  `--protocol go` runs are green without a stack reset): confirmed — both runs passed 35/35 with
  no port conflict and no stack reset in between.
- **H16** (`v0.<secs>.<seq>` is accepted by both Repsy and Go; `@latest` returns it when it is the
  only version): confirmed live.
- **H17** (what the router answers to `HEAD .../@v/<v>.info`): confirmed live — `404`, not pypi's
  `200` (see R15 above; neither protocol method handler listed `HEAD` among its supported methods, so
  the router had nothing to dispatch to). **RPS-1465 (fixed)**: `AbstractGoHeadProtocolMethodHandler`
  answers a `HEAD` like the `GET` (status, `Content-Type`, `Content-Disposition`, `Content-Length`,
  the plain-text `404`), and R15 now pins that.
- **H18** (a mixed-case module path real round trip): confirmed live —
  `publish-consume.spec.ts`'s dedicated test: a real `go mod download -json` of a module path with a
  mixed-case last segment succeeds and reports back the ORIGINAL (not lower-cased) path in its own
  `Path` field.
- **H20** (`go mod download -json` on a 401 prints a JSON object with `Error` and exits 1): confirmed
  live — the plain-http-creds test's own `Error` field, and every negative catalog scenario's `resolve`
  step parses a JSON object with no `Zip` field on a 401.

### Backend bug candidates found while reading and confirmed live (do not fix here)

RPS-1227 and RPS-1228 are fixed (#447): `registry-rules.spec.ts` now pins `400 invalidModuleVersion` and
`400 goModModulePathMismatch`; the two entries below are the original findings.

- **RPS-1227** — `AbstractGoProtocolFacade.upload` never validated the version string against
  Go's own semver grammar at all: `banana` is accepted (`200`), stored immutably and listed by
  `@v/list`, even though it is not a valid Go semver string a real `go` command's own parser would
  ever produce or accept. Was confirmed live by a `test.fail()`; that test now pins the `400`.
- **RPS-1228** — `GoModFileValidator` never compared the go.mod `module` directive against the
  URL's own module path: a zip whose go.mod names a COMPLETELY DIFFERENT module still uploads
  successfully under the URL's path. A real `go get` of that path then fails once it validates the
  downloaded go.mod against the path it asked for. Was confirmed live by a `test.fail()`; that test
  now pins the `400`.
- **RPS-1231** (observation only, not wire-observable, no test) — `GoModuleHashCalculator`'s
  stored `h1:` hashes are NOT `golang.org/x/mod/sumdb/dirhash.Hash1`-compatible: the real algorithm's
  inner line is `"%x  %s\n"` (hex digest, TWO spaces, then the file/entry name, entries sorted by
  NAME alone before the lines are built — confirmed live by reproducing a real `go mod download
-json`'s own `Sum`/`GoModSum` byte-for-byte, see H2/`dirhashHash1`), while
  `GoModuleHashCalculator.hashMod`/`hashZip` build `"<name>:<hex>\n"` (colon, name FIRST, and for the
  zip hash, sort the already-built lines rather than the entry names — which reorders differently
  whenever two entries' hex digests collide in sort order with their names). Not independently
  observable over the wire: `GoModuleVersionListItem` (the panel API DTO) exposes no hash field at
  all, and the `go` command never reads Repsy's own stored hash, only computes its own from the
  downloaded bytes — noted here from source for the coordinator's own report, not asserted by any
  test in this harness.
- **G4** (fixed, RPS-1124/#511; was an observation only, no test) — the DB row used to commit BEFORE
  the three storage writes in `AbstractGoProtocolFacade.upload` (`goModuleService.publishModule`
  ran first, then `writeModFile`/`writeInputStreamToPath`/`writeInfoFile`), so a failed file write
  left a committed row without its files. The row is now flushed first and stays uncommitted while
  the files are written; a failed write rolls it back and removes the partly written files.
- **G5** (architectural observation from source, not independently forced live; mentioned in the same
  [RPS-1124](https://repsyio.atlassian.net/browse/RPS-1124) comment as G4, same root cause) —
  `@v/list` and `@latest` read DIFFERENT sources of truth: `handleVersionList` lists the STORAGE
  directory, `handleLatestVersion` reads the DB (`findLatestPublishedVersion`). Every scenario this
  harness's own catalog exercises keeps both in sync (a successful upload always writes both), so this
  was not independently forced out of sync live.
- **G6** (not a defect — documented, deliberate behavior, no ticket filed) — `PUT .../@v/<v>.mod`/
  `.info` is silently treated as a `.zip` upload: only the
  LAST path segment's known extension is stripped to find the version, nothing else looks at the
  suffix. Confirmed live: `registry-rules.spec.ts`'s upload-URL-spellings test (R2) — not routed
  around with `test.fail()` since this is documented, deliberate behavior (`GoVersionUtils
.extractVersionFromPath`'s own javadoc), not a defect the catalog loop needs to work around.
- **RPS-1229** (same family as RPS-1214/RPS-1222, docs bugs on other protocols) — the panel's
  own documented `go env -w GOPROXY="<scheme>://user:pass@..."` incantation
  (`go-config.component.ts`) cannot work AT ALL on a plain-http deployment: the `go` command
  itself refuses to send it (H3). Confirmed live: `publish-consume.spec.ts`'s dedicated test.
- **RPS-1230** (resolved) — the `410 Gone`/`GoVersionGoneException` path was DEAD: grep-confirmed
  nothing in either Go package ever threw it, and the `deleted` column `V0002__Golang_Protocol.sql`
  once created was itself already dropped by `V0004__Drop_Deleted_Column.sql`, so only the Java
  scaffolding (the exception class, its unreachable `catch`, and its unreachable
  `@ExceptionHandler`) was left. That scaffolding has now been deleted; hard-delete stays the only
  deletion semantics. Deleting a version through the panel API removes it OUTRIGHT (DB row and all
  three storage files), and re-uploading the exact same version afterwards succeeds cleanly with a
  fresh `200`, never a `410`. Confirmed live: `registry-rules.spec.ts`'s R14 test, unchanged by the
  cleanup since the observable behavior was identical before and after.
- **G9** (not a defect — the observed status is correct on both ports, just by two unrelated code
  paths, no ticket filed) — `sumdb/supported` 404s on BOTH the API port (`GoModuleController
.checkSumdbSupported`, deliberate — the doc comment says so) and the protocol port (the `go` command's
  own probe lands on the download handler and 404s by a plain storage-miss, purely by accident — a
  different code path producing the same status). Confirmed live: `registry-rules.spec.ts`'s R12
  test.
- **RPS-1232** (fixed) — module paths are now case-SENSITIVE for storage/lookup, correctly treating
  them as distinct identities the way real Go does. Confirmed by two tests: a raw-HTTP test
  (`registry-rules.spec.ts`, lines 396–422) that verifies a mixed-case upload is stored and retrieved
  separately from its lower-case spelling (each with its own version history), and a real-client round
  trip (`publish-consume.spec.ts`, lines 193–224, H18/RPS-1232) showing that a real `go mod download`
  of a mixed-case module path succeeds and the server reports back the original mixed-case path.

### Real-client authentication and edge cases (RPS-1720, `tests/go/publish-consume.spec.ts`)

`publish-consume.spec.ts` includes four new real-client tests for authentication and Go's module handling:

- **`.netrc` authentication**: A real `go mod download` authenticates purely from a `~/.netrc` file, no credentials embedded in `GOPROXY` at all. Like URL-embedded userinfo (H3/RPS-1229 above), `cmd/go`'s `web` package refuses to send netrc-sourced Basic Auth over a plain (non-`https`) `GOPROXY` URL either -- the SAME "refusing to pass credentials to insecure URL" policy covers both credential sources, confirmed live. So this test goes through the same TLS shim (`go-tls-shim.ts`) H4/H8 use for embedded credentials over plain http, but with no userinfo in the shim's URL, forcing `go` to fall through to its netrc lookup; the netrc `machine` line names the shim's own `127.0.0.1:<port>`, not the plain-http backend.
- **Escape-encoded module paths with uppercase letters**: Tests that a real `go get` of a module path with uppercase letters (escaped via Go's `!`-encoding mechanism, e.g., `Hello` → `!hello`) correctly resolves and downloads. Verifies that Repsy and Go handle the escape encoding transparently for real module paths.
- **Retract directive behavior**: Probes Go's module retraction mechanism (client-side metadata in `go.mod` files). Confirms that Repsy, having no knowledge of retractions, continues to serve retracted versions normally. Go's `go mod download` succeeds even for versions marked as retracted in a consumer's own `go.mod`, since Repsy is the upstream provider.
- **`GOSUMDB` variations**: Tests the interaction between `GONOSUMDB` and `GOSUMDB` environment variables. Confirms that `GONOSUMDB=<domain>` (set by `goEnv` to skip checksum verification for Repsy's modules) and `GOSUMDB=off` (explicit disable) both allow module download to succeed from a sumdb-less proxy like Repsy.

### Transitive resolution (RPS-1479, `tests/go/transitive-resolution.spec.ts`)

`buildModuleZip({ requires })` (`go-raw.ts`) writes `require` lines into a module's `go.mod` and
a `hello.go` (`hello-deps.template.go`) that imports the dependencies, so a real `go mod tidy` in a
consumer that imports only module A has to walk A's `go.mod` to B through what Repsy serves. Pinned,
against the real `go` (through the TLS shim for the private-repo case): the consumer's `go.mod`
names B at the version A's go.mod names, `// indirect` (minimal version selection: not B's `@latest`
and not an older one), `go.sum` holds the `dirhashHash1` of the uploaded zip and go.mod of A and B,
`go list -m all` / `-versions` report the graph and the version list, the built program runs B's
code, the highest version anyone requires wins (both directions), and a `/v2` major-path module is a
module of its own next to `/v1` in one repo. Probed live for a sumdb-less proxy: the existing
`goEnv` is enough (`GOFLAGS` empty, no `-mod=mod`; `go mod tidy` writes go.mod/go.sum itself), and
`GONOSUMDB=e2e.repsy.test` or `GOSUMDB=off` is REQUIRED: without either, `go` asks the public
`sum.golang.org` and fails with `verifying module: ... 404 Not Found` (Repsy has no checksum
database). A dependency's go.mod is plain `@v/<v>.mod` (`text/plain`); an unpublished one is a
`text/plain` 404, and `go mod tidy` then exits 1 with `module lookup disabled by GOPROXY=off`
(the harness's `,off` fallback) naming the importing chain.

## Ruby runner

This is **step 4e ("ruby") — the LAST protocol adapter of step 4**: the Ruby gem (RubyGems/Bundler)
client adapter and runner. It closes out step 4 with a real-toolchain publisher/consumer pair, like
pypi/go, and it is the protocol whose plan carried the single most consequential gating
hypothesis of the whole harness — refuted live before any adapter code was written (see below).

`runners/ruby.Dockerfile` copies a pinned Ruby toolchain (`ruby:4.0.7-slim-bookworm`, confirmed live
to ship RubyGems 4.0.20 / Bundler 4.0.20 — unified versioning since Ruby 4.0) in from that official
image's `/usr/local/{bin,lib/ruby,lib/libruby.so*}`, the same "copy the toolchain, not the whole
image" approach as pypi's CPython / go's Go toolchain. `clients/ruby.ts` renders
`src/packages/ruby/{Gemfile,lib}.template.*` (plus `metadata.template.yaml` for the hand-built `.gem`
itself, `ruby-raw.ts`'s `buildGem`) into a per-invocation isolated work directory (`clients/exec.ts`)
and runs the REAL `gem`/`bundle` binaries:

- **`publish`**: `gem push <file>.gem --host <repoBaseUrl>/<repo>` (no `--key` — the panel's own
  documented incantation minus `--key`; the credential goes ONLY through `GEM_HOST_API_KEY`), followed
  by a byte-identical raw-HTTP re-POST of the same gem bytes (the maven/npm/nuget/pypi pattern: a real
  override rule exists, confirmed live, so this is a harmless accepted replacement under the fixture
  default `allowOverride: true`, and the same `409` under `false`).
- **`resolve`**: a rendered `Gemfile` (`source "<repoBaseUrl>/<repo>" do gem "<name>", "= <version>"
end`) and a real `bundle install --verbose`, plus an auth-only raw `GET /info/<name>` companion
  probe (never the `.gem` bytes themselves, mirroring pypi's/go's own `resolve()` reasoning).
- **Every publish/seed-publish packs a fresh random marker** into both `lib/<name>.rb` and
  `e2e-marker.txt`; `AdapterResult.contentSha256` is the sha256 of the WHOLE `.gem` file (Bundler's
  cache renames the downloaded gem into place byte-for-byte, confirmed live).
- **`packageName(runId, scenario)` is underscore-only** (`e2e_<runid>_<scenario.id, underscored>`),
  deliberately NOT hyphenated like every other protocol's `packageName` — see "RPS-1236 (fixed)" below
  for why; the helper stays underscore-only regardless of the fix.
- **Credential mapping** (`ruby-raw.ts`'s `apiKeyFor`/`bundleCredentialsValue`, both confirmed live):
  `GEM_HOST_API_KEY` for `gem push` (the raw deploy-token secret for a `token`-kind credential,
  `Basic <base64(user:pass)>` for a `password`-kind one); `BUNDLE_<HOSTKEY>=user:secret` (Bundler's own
  host-keyed `Settings.key_for`, confirmed live/H5 — `BUNDLE_LOCALHOST` for this harness's own
  `localhost` target) for `bundle install`. `anonymous` leaves both entirely unset.

```bash
./run.sh test --protocol ruby -b   # -b the first time: builds the ruby runner image
```

### H1, confirmed live: the plan's central gating hypothesis is REFUTED

The plan's single most consequential prediction was that a real `bundle install` could not
successfully consume from a Ruby repo on Repsy OS at all, because `quick/Marshal.4.8/*.gemspec.rz`
has no backend route (RPS-1233, grep-confirmed: no class extends `AbstractRubyGemspecProtocolMethodHandler`) and
`/info` never advertises `ruby:`/`rubygems:` requirement keys (RB-2). This was probed live FIRST,
before any adapter code was written: a hand-built gem was raw-POSTed to a local stack, then a
throwaway `ruby:4.0.7-slim-bookworm` container (`docker run --network host`) ran `bundle install
--verbose` against it with the Gemfile/env this file's own adapter now uses.

**The real outcome: `bundle install` succeeds completely, exit 0.** Its own verbose trace shows
exactly two server requests — `GET /versions` and `GET /info/<gem>` — followed by "Fetching
probe_gem 0.1.0" / "Downloaded ... / Installed ...", with NO `gemspec.rz` request at all. The gem
file Bundler leaves under `<BUNDLE_PATH>/ruby/4.0.0/cache/probe_gem-0.1.0.gem` is byte-identical
(sha256-equal) to what was published. Bundler's `EndpointSpecification#_remote_specification` (the
mixin that would trigger a `fetch_spec` -> `gemspec.rz` request) is a LAZY fetch, only invoked when
something actually reads `required_ruby_version`/`dependencies` beyond what the compact-index `/info`
line already carried inline — and this harness's own dependency-free fixture gem never does, so the
lazy fetch is simply never triggered. **Consequently `ruby.ts`'s `resolve()` drives the real `bundle`
toolchain with NO `knownConsumeFailure` hook at all** — every scenario's consume side is asserted for
real, exactly like maven/npm/pypi, per the plan's own explicit fallback instruction for a refuted H1.

RPS-1233 was real (confirmed live, `registry-rules.spec.ts`'s R10 test) and broke `gem install
--source .../gem/`; it is now fixed by a concrete `RubyGemspecProtocolMethodHandler` that registers the route, and
both `registry-rules.spec.ts`'s R10 test and `publish-consume.spec.ts`'s dedicated `gem install`
real-client test assert the fixed behavior instead of pinning the failure. `gem fetch` shared the
same route dependency plus its own separate bug (RPS-1234, the zlib/gzip mismatch below); both are
now fixed and `publish-consume.spec.ts`'s dedicated `gem fetch` test asserts a real exit 0 — neither
`gem` subcommand routes through the catalog loop's own consumer (`bundle install`, per H1 above).

### Scenario mapping onto the shared catalog

Every catalog scenario that is not maven/nuget-restricted applies to ruby unchanged, with the SAME
`unauthorized`/`ok` buckets maven already pins — `RubyAuthenticator` is a bare `ProtocolAuthService`
subclass with no overrides (`normalizeAuthHeader` Bearer-prefixes a bare value, the cargo/go
trick), so every auth outcome (a read-only token's flat 401 on WRITE, an expired/revoked/rotated/
wrong-repo token, a wrong password, anonymous-on-private) matches byte-for-byte, confirmed live. The
ONE data change needed: `no-override` gets `expectByProtocol: { ruby: { publish: 'conflict' } }` — a
REAL `409` (`gemVersionAlreadyExists`, `RubyGemService.upsertVersion`: an existing version that is
either yanked or published under `allowOverride:false` is refused), confirmed live. `override` needs
no data change: an existing, non-yanked version under `allowOverride:true` is overwritten in place, so
the shared `ok` pin already matches. ruby is never added to `maven-releases-off`/`maven-snapshots-off`/
`redeploy-*-off`/`snapshot-*`: it has no releases/snapshots rule at all (grep-confirmed: no Ruby code
reads either repo setting) and no SNAPSHOT-file concept.

`registry-rules.spec.ts` additionally pins (raw HTTP, no `gem`/`bundle` client): the auth matrix and
Authorization spellings (R1/R3); the happy-path shape of `/names`/`/versions`/`/info`, including the
RB-2 observation that no `ruby:`/`rubygems:` keys are ever emitted (R2/R9); the override rule's
row-first ordering, re-verifying RPS-1060 still holds for Ruby (R4); malformed-gem 400s leaving
nothing stored (R6); the full yank flow — success, re-yank refusal, a read-only token refused with
401 while a USER-role password may yank (yank is a `WRITE`, RPS-1317), a yanked version's `.gem` file staying
downloadable (R8, RPS-1238, fixed), and a yanked version rejecting even an `allowOverride:true`
re-push (R8); a panel-API delete (not a yank) allowing a clean re-publish (R5/R16); `specs.4.8.gz`'s
gzip framing (RFC 1952, `gunzipSync` succeeds and `inflateSync` throws) and the prerelease/latest
split (R9, RPS-1234, fixed); the `gemspec.rz` route (R10, RPS-1233, fixed); unknown-gem 404s and an
empty repo's listings (R11); `HEAD` mirroring GET's status (R12, RPS-1237, fixed); a platform gem's
filename/info-line shape and yank's explicit-platform requirement (R14); that `releases`/`snapshots`
are never read (R15); and RPS-1236's hyphen-before-digit download case (R13, fixed).

### H1-H20, RPS-1233-RPS-1238: confirmed live

Every hypothesis and backend-bug candidate below was probed against a running instance
(`./run.sh local up`) with raw `curl`/Node `fetch` and throwaway `ruby:4.0.7-slim-bookworm` containers
(`docker run --network host`) — H1-H3, H5, H6 gated the whole design and were probed FIRST, before any
adapter code was written.

- **H1** (a real `bundle install` succeeds against Repsy OS): **REFUTED as predicted** — see the
  dedicated section above. This is the single most consequential finding of this step.
- **H2** (a `.gem` hand-built entirely in TypeScript — `docker-image.ts`'s `buildTar` + `node:zlib`,
  never `gem build` — passes BOTH `gem push`'s client-side `Gem::Package#verify` AND Repsy's own
  `GemspecParser`): confirmed live on the first attempt, no `gem build` fallback ever needed. The
  canonical `metadata.gz` YAML shape (`metadata.template.yaml`) was captured from one real `gem build`
  run in a throwaway container, then reproduced byte-faithfully in TypeScript.
- **H3** (`GEM_HOST_API_KEY=<raw deploy token>` → 200; `GEM_HOST_API_KEY="Basic <b64 user:pass>"` →
  200 for both admin and a USER-role user; an unprefixed raw password → 401): confirmed live — see
  `publish-consume.spec.ts`'s USER-role-Basic test and `registry-rules.spec.ts`'s Authorization-
  spellings test.
- **H4** (anonymous `gem push`, no key, no credentials file, closed stdin, exits promptly, no hang):
  confirmed live — the client's own interactive sign-in hits `POST /api/v1/api_key` on this harness's
  own instance, which 404s (`unknownPath`, that route is not implemented at all), and `gem push` exits
  1 before ever attempting the real push request.
- **H5** (`BUNDLE_<HOSTKEY>=user:secret`, host-keyed — confirmed as `BUNDLE_LOCALHOST` for this
  harness's own `localhost` target — makes Bundler send Basic auth on every request over plain http;
  token AND password credentials both work, including a password containing `!`, unescaped): confirmed
  live against a private repo; no `.bundle/config` file fallback was ever needed.
- **H6** (the copied `/usr/local/{bin,lib/ruby,lib/libruby.so*}` + the `ldd`-derived apt install list —
  `ca-certificates libssl3 libyaml-0-2`, cross-checked against a bare `node:24-bookworm-slim` rather
  than guessed — runs `ruby`/`gem`/`bundle` and the `psych`/`openssl`/`zlib`/`digest`/`fiddle`/
  `bigdecimal`/`etc` smoke line): confirmed live, first build attempt.
- **H7** (`bundle install`'s cached `.gem` is byte-identical to what was published): confirmed live —
  `publish-consume.spec.ts`'s dedicated end-to-end test.
- **H8** (a byte-identical raw re-POST under `allowOverride:true` → 200; under `false` → 409, nothing
  changed on disk): confirmed live — `registry-rules.spec.ts`'s R4 test, and this is exactly the
  catalog loop's own `publish()` companion-probe pattern.
- **H9** (every negative scenario fails promptly): confirmed — the negative `test.describe` block
  (parallel workers) completed well under the per-test timeout across two full runs, and neither
  `gem`/`bundle` retries a refused request by default.
- **H10** (`md5Hex(/info body)` matches `/versions`' own md5 after publish and after yank): confirmed
  live — `registry-rules.spec.ts`'s happy-path-shape test and the yank test both assert it.
- **H11** (`specs.4.8.gz` is zlib not gzip; `gem fetch` fails on it): confirmed live, then **fixed** —
  RPS-1234; the backend now serves real gzip (`GZIPOutputStream`), asserted directly in the
  dedicated `gem fetch` real-client test, which now also exits 0 end to end since RPS-1233 (below)
  removed the other bug `gem fetch` shared with `gem install`.
- **H12** (`gem install --source` failed on the missing `gemspec.rz` route): confirmed live — RPS-1233,
  now fixed; the dedicated `gem install` real-client test asserts the fixed behavior instead of
  pinning the failure.
- **H13** (a yanked version is listed in `/info` prefixed `-`, not omitted): confirmed live — RPS-1235,
  now fixed (`/info` omits it entirely; the `-` prefix stays the `/versions` convention).
- **H14** (a gem named with a `-<digit>` segment publishes but cannot be downloaded): confirmed live —
  RPS-1236, now fixed (`registry-rules.spec.ts`'s dedicated test, no longer `test.fail()`-pinned);
  `packageName()` stays underscore-only regardless, avoiding the case by construction rather than
  relying on the fix alone.
- **H15** (`Seeder.cleanup()` deletes a Ruby repo holding gems; a sweep afterwards lists nothing; two
  full runs without a stack reset are identical): confirmed by construction — every test in this suite
  ran under the shared `seeder` fixture and left no `e2e-*` repos behind (see "Verification" below).
- **H16** (binstubs — `gem`/`bundle`/`bundler` in `/usr/local/bin` — work correctly with overridden
  `GEM_HOME`/`GEM_PATH`): confirmed live (part of H6): every real client invocation in this suite
  overrides both and every one succeeded/failed exactly as expected.
- **H17** (Bundler's checksum store accepts Repsy's `checksum:` with no `ChecksumMismatchError`):
  confirmed live — every `ok`/`ok` catalog scenario's `bundle install` succeeded with no checksum
  complaint, and `publish-consume.spec.ts`'s dedicated end-to-end test asserts it explicitly.
- **H18** (`/versions`' `created_at` differs per request; `/info`'s is stable across an unrelated
  request): confirmed live — this is exactly why `RubyFingerprint` (`ruby.ts`) deliberately never
  includes `/versions`.
- **H19** (a yanked version cannot be re-pushed even under `allowOverride:true`; a panel-deleted
  version can): confirmed live — `registry-rules.spec.ts`'s yank test and panel-delete test.
- **H20** (`1.0.0.pre1`/`2.0.0.beta`-style versions publish; `releases`/`snapshots` are refused on a Ruby repo since RPS-1210):
  confirmed live — `registry-rules.spec.ts`'s R15 test; Ruby has no release/snapshot repo-setting
  concept at all (grep-confirmed).

### Backend bug candidates found while reading and confirmed live (do not fix here)

- **RPS-1233 (fixed)** — `quick/Marshal.4.8/<name>-<version>.gemspec.rz` had no backend route at all:
  no class under `repsy-backend`'s Ruby package extended `AbstractRubyGemspecProtocolMethodHandler` (grep-confirmed),
  even though the abstract handler, `RubyGemspecMarshalWriter` and `RubyProtocolFacade.getGemspec`
  were all already implemented in `repsy-protocols/ruby`. The router's catch-all answered `404
unknownPath`. Broke `gem install --source`/`gem fetch`; did NOT break `bundle install` (H1's
  refutation, the headline finding of this step). Was the highest-severity candidate of this step,
  since it silently dropped an entire, otherwise-implemented feature from being reachable. Fixed by a
  concrete `RubyGemspecProtocolMethodHandler` that registers the route: `gem install` now succeeds end-to-end
  (`publish-consume.spec.ts`) and `registry-rules.spec.ts`'s R10 test asserts `200`. `gem fetch`
  shared this route dependency plus its own separate RPS-1234 zlib/gzip bug below; both are now
  fixed and `gem fetch` succeeds end-to-end too.
- **RB-2** (observation) — `/info/<gem>` never emits `ruby:`/`rubygems:` requirement keys
  (`CompactIndexFormatter.appendVersionLine`), even though `required_ruby_version` is correctly parsed
  by `GemspecParser` and stored on `ruby_gem_version.required_ruby_version`. This is architecturally
  why H1 refutes the plan's prediction: Bundler's lazy remote-spec fetch (which WOULD need RPS-1233's
  missing route) is only triggered by a version's `required_ruby_version` being genuinely absent from
  `/info` in a way that forces a fallback check — and it happens to just... not need one for
  resolution to succeed. Confirmed live, `registry-rules.spec.ts`'s happy-path-shape test.
- **RPS-1234 — FIXED.** `specs.4.8.gz`/`latest_specs.4.8.gz`/`prerelease_specs.4.8.gz` were compressed
  with `java.util.zip.DeflaterOutputStream` (raw zlib/RFC1950), not gzip (RFC1952) as their own `.gz`
  filenames and a real `gem fetch`/the legacy Index fetcher both expect. Confirmed live before the
  fix: `gunzipSync` threw, `inflateSync` succeeded and yielded a valid Marshal 4.8 stream; a real
  `gem fetch` failed. Fixed by swapping in `java.util.zip.GZIPOutputStream`
  (`AbstractRubySpecsIndexProtocolMethodHandler`); `Content-Type` stays `application/octet-stream` and no
  `Content-Encoding: gzip` header is added (the gzip framing is the file's own content, not a
  transfer encoding — adding that header would make an HTTP client transparently decompress it and
  hand RubyGems a bare Marshal stream to gunzip a second time). `registry-rules.spec.ts` (R9) now
  asserts `gunzipSync` succeeds and `inflateSync` throws. The dedicated `publish-consume.spec.ts`
  real-client `gem fetch` test asserts the same gzip framing directly and, now that `gem fetch`'s
  other shared dependency (the `gemspec.rz` route, RPS-1233) is also fixed, asserts a real exit 0
  end to end. Note: `AbstractRubyGemspecProtocolMethodHandler.deflate` (the `.rz` gemspec route, RPS-1233) is a
  different, near-identical-looking method that correctly uses raw zlib per the RubyGems spec — it
  was deliberately left untouched.
- **RPS-1235 (fixed)** — a yanked version used to be listed in `/info/<gem>` with a `-` prefix instead
  of being OMITTED entirely, which is what the compact-index spec requires (the `-` prefix is the
  `/versions` endpoint's own convention, not `/info`'s). Fixed by filtering yanked entries inside
  `CompactIndexFormatter.buildInfoBody`, computed from the unfiltered list so `created_at` stays
  correct even for an all-yanked gem. `registry-rules.spec.ts`'s happy-path test and
  `publish-consume.spec.ts`'s dedicated yank test assert the omission directly now (no longer
  `test.fail()`-pinned).
- **RPS-1236 (fixed)** — a gem NAME containing a hyphen immediately followed by a digit (e.g. `foo-2fa`)
  published successfully (the DB row keys off the name/id, not the filename) but its `.gem` file could
  never be downloaded: `AbstractRubyStorageService`'s `extractGemName`/`VERSION_START` pattern
  (`-(?=\d)`) cut the filename at the FIRST such boundary, looking the file up under storage key `foo`
  instead of `foo-2fa`, which 404d. Fixed by resolving the filename against the DB instead
  (`GemFilenameCandidates.split` tries every candidate `(name, version, platform)` reading,
  longest-name-first, validated against real rows via the new `findByGemFilename`); `getGem` now takes
  the resolved `(gemName, version, platform)` directly rather than parsing them from the filename.
  `registry-rules.spec.ts`'s dedicated test asserts the download succeeds now (no longer
  `test.fail()`-pinned). `ruby.ts`'s/`ruby-raw.ts`'s `packageName()` stays underscore-only regardless
  (unlike every other protocol's hyphenated one), since `REPSY_E2E_RUN_ID` can start with a digit and
  a hyphenated scenario name would otherwise risk tripping this exact case by accident on every run.
- **RPS-1237 (fixed)** — `HEAD` on ANY path used to answer `200` empty, existence never checked at all
  (the pypi/nuget analogue). Fixed: `AbstractRubyHeadProtocolMethodHandler` now dispatches per path kind with
  existence-only checks (`gemExists`/`gemFileExists`/`gemspecExists` on the facade, the `.gem` case
  reusing RPS-1236's `findByGemFilename` resolver) and mirrors the matching `GET` route's `200`/`404`.
  `registry-rules.spec.ts`'s dedicated test now asserts the mirrored status directly. **RPS-1465
  (fixed)**: the `HEAD` answers the `Content-Type` of its `GET` too (`text/plain` for `/names`,
  `/versions`, `/info/<gem>`, `application/octet-stream` for the rest), which the same test asserts.
- **RB-7** (observation from source, not independently forced live) — `RubyGemDownloadProtocolMethodHandler`'s
  `downloadGem` swallows every exception (`catch (Exception)`) into a bodyless `404`, so a genuine
  server error (a storage backend outage, say) would be indistinguishable from "this gem does not
  exist" to any client. Not independently forceable without breaking the storage backend itself, so
  this is noted for the coordinator's report rather than asserted by a test.
- **RB-8** (checked, NOT reproduced) — the plan speculated that `ruby_gem.latest` might track "last
  pushed" rather than "highest version" (`upsertGem` unconditionally calls `g.setLatest(version)` on
  every push, with no version comparison). This IS what the source shows, and pushing `1.0.0` then
  `0.9.0` does leave `latest` reading `0.9.0` on the panel API — but confirmed live this is genuinely
  what `latest` means throughout this codebase (the "most recently pushed version", not "highest
  semver"), consistent with `Gem::Specification#version=` semantics upstream (RubyGems itself has no
  built-in "highest version wins" latest-tracking behavior either — a real `gem push` never coerces
  ordering). Not filed as a bug: this is a naming/documentation nit at most, not a functional defect,
  and no test in this harness asserts a particular `latest` value.
- **RPS-1238 (fixed)** — a yanked version's `.gem` file used to answer `404` on download. Real
  rubygems.org keeps serving a yanked gem's file bytes (only the index stops advertising it), so
  existing `Gemfile.lock`s that pin a yanked version can still `bundle install` from cache/mirrors
  elsewhere; Repsy's `checkNotYanked` refused the file outright, breaking that same flow. Fixed by
  dropping the `checkNotYanked` check from `downloadGem` — yank now only unpublishes from the index,
  matching rubygems.org; a genuine takedown still goes through panel delete, which removes the row
  and the file. `registry-rules.spec.ts`'s yank test now asserts the download succeeds with unchanged
  bytes.

### RB-0 — RPS-1060 re-verified, no regression

`RubyGemService.publishGem` still creates/updates and FLUSHES the DB row (a concurrent duplicate-
version race becomes a real `409` via the unique index) strictly BEFORE `AbstractRubyProtocolFacade
.storeGem` writes the file, and a storage write failure rolls the transaction back, deleting a
half-written NEW version's file (existing versions being replaced keep their row, so their file is
left alone on a failure — same as before). Confirmed live: `registry-rules.spec.ts`'s override test
re-verifies that a refused re-publish under `allowOverride:false` changes NOTHING on disk (byte-for-
byte). No regression from the RPS-1060 fix this codebase's other protocols' own equivalent stories
reference.

### Transitive resolution (RPS-1479)

`tests/ruby/transitive-resolution.spec.ts` proves the dependency metadata Repsy generates. `buildGem`
takes `dependencies: [{ name, requirement, type? }]` (the gemspec's `Gem::Dependency` entries; a
requirement is one clause like `~> 1.0` or several, all of which must hold). A gem A that depends on B
(which depends on C for one version only) is published to one repo and a Gemfile that names only A is
consumed by the real `bundle install`, whose only source is the Repsy repo. The tests assert the
resolved graph (`Gemfile.lock` specs, PLATFORMS, CHECKSUMS equal to the published sha256, the installed
specifications, the cached `.gem` bytes), never just an exit code: the highest B that fits `~> 1.0` is
picked and only that version's own dependency comes with it; `--frozen` on the same project and on a
fresh machine with just the lockfile; a newer B moves nothing until `bundle update`; a private repo with
a read-only token (the dependency requests carry the credential); multi-clause, exact, `<` and
patch-level requirements (`/info` spells `>= 1.0&< 2.0`, a prerelease is never picked); an unsatisfiable
or missing dependency fails and installs nothing; a platform gem (the runner's own platform, read with
`ruby -e`) is chosen only with `BUNDLE_FORCE_RUBY_PLATFORM=false`; and `gem install` of A installs the
same graph. Probed live: `/info` lists runtime dependencies only (`<b>:~> 1.0`, a platform line is
`<version>-<platform> <deps>|checksum:...`), a yanked B version is skipped by a fresh resolution
(RPS-1235), and a lockfile that already names a yanked version cannot be replayed on a machine that
does not have it installed (Bundler looks locked versions up in the compact index, which omits yanked
versions, as against rubygems.org), although the `.gem` file itself stays downloadable (RPS-1238). The
gemspec of a platform gem is resolved against the stored rows and carries its platform (RPS-1553,
fixed): a `gem install` of a platform gem for the runner's own platform succeeds directly and as a
dependency, and `GET`/`HEAD` of the `.gemspec.rz` of a multi-segment platform (`x86_64-linux`,
`arm64-darwin`) answer 200.

`tests/ruby/transitive-resolution.spec.ts`'s last `describe` block (RPS-1724, "happy flow 1") covers
the LEGACY `GET /api/v1/dependencies` route (`RubyMarshalWriter.dumpDependencies`,
`AbstractRubyDependenciesProtocolMethodHandler`) that `gem dependency --remote` and some third-party tools still
call -- never Bundler 2.x, which resolves through the compact index proven above and never this
route. Repsy Cloud implements the SAME route with its own, separate handler
(`RubyGemDependenciesStubProtocolMethodHandler`); this OS-side test is the ground truth a later
Cloud-repo batch diffs Cloud's implementation against. Probed live (D-1..D-7, confirmed live):

- **D-1**: `gem dependency <gem> --remote` prints the runtime dependency only. It has NO
  `--development` flag at all (`gem help dependency`: only `--version`/`-v`, `--platform`,
  `--prerelease`, `--reverse-dependencies`/`-R`, `--pipe`), so a development dependency can never
  be requested through it, by any flag -- not merely omitted by default. `-v <version>` narrows
  the query to that one version's own dependencies.
- **D-2**: the route's body is `200 application/octet-stream` (never `text/plain`), a Marshal 4.8
  Array of `{name:, number:, platform:, dependencies:}` Hashes, one per NON-YANKED published
  version across the requested names -- RUNTIME dependencies only, as `[[depName,
depRequirement]]`.
- **D-3**: a multi-clause requirement is spelled with Ruby's own comma-space join (`">= 1.0, <
2.0"`), NOT `/info`'s `&`-joined form -- `CompactIndexFormatter` replaces `", "` with `"&"` for
  `/info`, but `RubyMarshalWriter` (this route) does not, so the two routes spell the same
  requirement differently.
- **D-4**: an unknown gem name, an empty `?gems=`, and no `gems` param at all each contribute
  nothing: `200`, an empty Marshal array, never an error.
- **D-5**: a yanked version is omitted, same as `/info`.
- **D-6**: a private repo without a credential answers `401` (`RubyAuthPreProcessor`, skipped only
  for a public-repo READ, same as every other read route).
- **D-7**: `quick/Marshal.4.8/<gem>-<version>.gemspec.rz` (RPS-1554) now carries the gem's real
  runtime `Gem::Dependency` entries too (development ones left out), where before it always said
  `dependencies = []`; decoded the same way, inflate (zlib) then `Marshal.load` (`require
"rubygems"` first) INSIDE the Ruby runner container, never a hand-rolled TS Marshal parser.

### Pre-release versions and real-client flows (RPS-1724)

`tests/ruby/transitive-resolution.spec.ts` covers the real-client flows of pre-release versions: a version
containing a letter (e.g. `1.0.0.pre`, `1.0.0.rc1`, `2.0.0.alpha`) is a pre-release. Probed live
(confirmed against a running stack):

- **D-1a**: A pre-release version publishes with `200` like any other version; `/info/<gem>` lists both
  releases and pre-releases (yanked ones still omitted). `gem install <name>` (no version, no `--pre`)
  installs the latest RELEASE, never a pre-release; `gem install <name> --pre` (no version) installs the
  latest version INCLUDING pre-releases. The installed gem bytes match the published bytes.
- **D-2a**: The `/info` endpoint returns versions in publish order (the order they were pushed to Repsy),
  not version-sorted order. This matches how RubyGems itself serves `/info`: newer publishes are appended,
  not sorted. The test deliberately publishes out of order (1.0.0, 2.0.0, 1.5.0) and asserts the response
  matches that order.

## Stack overlays

The default stack is tuned so that every suite can run against it (the auth throttle at 100000 failures,
no scanner, the default limits). A few behaviours can only be proven on a stack that is configured
differently, so each of them is an **opt-in overlay**: a compose file layered on either stack file (the
PostgreSQL one or the H2 one) with one more `-f`, that changes what Repsy runs with for one nightly leg
and is never part of the default stack.

| Overlay     | Flag (`local up\|down`) | Switch (env)            | Compose file                         | Opt-in name | What it changes                                               | Specs                                                                        |
| ----------- | ----------------------- | ----------------------- | ------------------------------------ | ----------- | ------------------------------------------------------------- | ---------------------------------------------------------------------------- |
| `scanner`   | `--scanner`             | `REPSY_E2E_SCANNER=1`   | `docker-compose.stack-scanner.yml`   | `scanner`   | stub scanner, `SECURITY_SCANNER=enabled`                      | `@scanner` (ui, npm-clients, docker, maven, pypi), "Scanner stack"           |
| `throttle`  | `--throttle`            | `REPSY_E2E_THROTTLE=1`  | `docker-compose.stack-throttle.yml`  | `throttle`  | 3 failed password checks per 10 s per client                  | `@throttle` (stack, ui), "Auth-throttle leg"                                 |
| `probe-ban` | `--probe-ban`           | `REPSY_E2E_PROBE_BAN=1` | `docker-compose.stack-probe-ban.yml` | `probe-ban` | the probe ban in enforce, one strike bans a client            | `@probe-ban` (stack), "Probe-ban leg"; nightly `@smoke` of all clients       |
| `sso`       | `--sso`                 | `REPSY_E2E_SSO=1`       | `docker-compose.stack-sso.yml`       | `sso`       | Keycloak beside Repsy, with the SSO keys and allowed IdP host | `@sso` (ui), "SSO leg"                                                       |
| `encrypted` | `--encrypted`           | `REPSY_E2E_ENCRYPTED=1` | `docker-compose.stack-encrypted.yml` | `encrypted` | Repsy Cloud storage plugin, MinIO, credentials stub           | `@encrypted` (stack), "Encrypted storage leg"; nightly `@smoke` of 9 clients |
| `tls`       | `--tls`                 | `REPSY_E2E_TLS=1`       | `docker-compose.stack-tls.yml`       | `tls`       | Repsy's own https listeners 8443/9443                         | `@tls` (skeleton, go, ui), "TLS stack"; nightly `@smoke` of all clients      |
| `limits`    | `--limits`              | `REPSY_E2E_LIMITS=1`    | `docker-compose.stack-limits.yml`    | `limits`    | every configurable upload limit at 64 KiB                     | `@limits` (7 runners), "Size-limit leg"                                      |
| `proxy`     | `--proxy`               | `REPSY_E2E_PROXY=1`     | `docker-compose.stack-proxy.yml`     | `proxy`     | an nginx in front of Repsy, TLS terminated there              | `@proxy` (ui, api), "Reverse proxy stack"                                    |
| `upgrade`   | `--upgrade`             | `REPSY_E2E_UPGRADE=1`   | `docker-compose.stack-upgrade.yml`   | `upgrade`   | the PREVIOUS release's image and its old-style environment    | `@upgrade` (stack), "Upgrade path"                                           |
| `trivy`     | `--trivy`               | `REPSY_E2E_TRIVY=1`     | `docker-compose.stack-trivy.yml`     | `trivy`     | the REAL repsy-scanner-trivy, `SECURITY_SCANNER=enabled`      | `@trivy` (api), "Real scanner stack"                                         |

How it fits together, so a later overlay is one row:

- **`run.sh`** keeps the table (`OVERLAYS`, one `name|flag|env switch|compose file` row each). `local
up|down` builds the `-f` list from the flags and switches (both work, and they combine with `--h2`), so
  give `down` the same ones as `up`. `test` cannot see the stack, so it reads the **switches** only: every
  overlay whose switch is set adds its name to `REPSY_E2E_OPT_IN`.
- **`REPSY_E2E_OPT_IN`** is a comma list of opt-in suites, forwarded by `docker-compose.runners.yml` to every
  runner. `optedIn('throttle')` (`src/stack-overlays.ts`) is true for a name on it (case-insensitive) and also
  for one on `REPSY_UI_OPT_IN`, the name the UI suite used before the overlays were shared. A name that
  is no overlay works too (`REPSY_E2E_OPT_IN=a11y-report ./run.sh test --protocol ui`).
- **A spec that needs an overlay skips itself without it**: `test.skip(!optedIn('throttle'), 'needs the
throttle overlay ...')`, never through a `grepInvert` in the config. The nightly leg for the overlay
  selects the specs by their tag (`--grep @throttle`) and fails the leg when one of them skipped
  (`require_no_skips`), because a skip there means the switch never reached the runner and nothing was proven.
- The overlays do not combine with the suites that expect the default stack: run only the tagged specs on
  them (their compose files say so).

## Stack runner

Some behaviour is decided by the Docker **image** and is invisible to an HTTP client: which user the
process runs as, who owns a directory the Dockerfile creates, the exact log line an operator copies a
password from. The `stack` runner (`runners/stack.Dockerfile`, Playwright project `stack`, specs under
`tests/stack/`) covers that by running `docker exec` and `docker logs` against the Repsy container of
the local stack (`src/clients/stack.ts`). It finds the container by its compose labels (project
`REPSY_E2E_STACK_PROJECT`, which `run.sh` sets to `REPSY_E2E_PROJECT`, default `repsy-e2e`, the `name:`
of both stack files; service `repsy`), so it works against either stack profile and any "Parallel
stacks" project.

```bash
./run.sh local up
./run.sh test --protocol stack -b     # -b the first time: builds the runner image with the docker CLI
```

It is the only runner with the host's Docker socket (`/var/run/docker.sock`, added to the non-root
runner uid through `group_add: DOCKER_GID`, which `run.sh` reads off the socket). A socket is root on
the host, which is why every other runner stays daemon-free (see "Docker runner"), and why these
specs are tagged `@local-only` and skip themselves on a `remote` target (`target.ownsStack`). A
daemon reached any other way than that socket (`DOCKER_HOST`, rootless Docker) is not supported.

### Password reset marker file (RPS-1313)

`tests/stack/password-reset-marker.spec.ts` proves RPS-1107 part B in the real image:

- the runtime user is `appuser`, `/app/data/password-reset` is owned by `appuser:appgroup` and
  `PASSWORD_RESET_MARKER_DIR` points at it (the Dockerfile's `mkdir`/`chown`/`ENV`);
- `docker exec <repsy> touch /app/data/password-reset/<user>` (the README's recipe): within the 5 s
  poll the marker is gone, the log carries `Password of user <user> has been reset by the marker file
... New password: <password>`, the old password is rejected, the new one logs in, and a second user
  is untouched;
- a marker for a user that does not exist, and one whose name is not a valid username, are removed
  with a warning and create nothing.

The reset user is always one the test created through the panel API (the seeder deletes it), never
`admin`, and a marker a failed test leaves behind is removed in `afterEach`. Only the log lines about
the test's own users are read, so no other password is ever printed. Flip check: `docker exec -u root
<repsy> chown root:root /app/data/password-reset` (the Dockerfile bug the case guards against) makes
all four tests fail on the owner assertion or on `touch: Permission denied`.

### Restart, crash and recreate: persistence (RPS-1476)

`tests/stack/persistence.spec.ts` (`@local-only`, serial) proves what outlives the Repsy container, on
the PostgreSQL stack and on the H2 stack alike (`./run.sh local up [--h2]`, then
`./run.sh test --protocol stack --grep persistence`; both legs are the same spec, only the H2-file
assertion is profile specific). RPS-1401 put the default storage on the `/app/data` volume without a test
that a package outlives its container, and the H2 file database (same volume) is the riskier half.

It publishes a Maven artifact (`mvn deploy`), an npm package (`npm publish`), a Docker image (`crane push`),
a Helm chart (`helm push`) and a Go module (RPS-1719/RPS-1720) into one repo each, with the scenario
adapters' `seedPublish` (the real client, no raw probe), takes a deploy token per repo and a panel user,
and after each event checks that every package is consumed again by the real client with the admin
password AND with the deploy token, byte for byte, that the panel lists it (Maven versions, the npm latest
version, the Docker image digest, the Helm chart's latest version, the Go module's version) and that the
user and the admin still log in:

1. control: `/app/data` is a volume (not the container layer), `STORAGE_BASE_PATH` is under it, the
   storage holds files, and on H2 `/app/data/repsy.mv.db` exists;
2. `docker restart` (SIGTERM): same container, everything there;
3. recreate (`docker compose up --force-recreate`): a new container, the SAME `/app/data` volume, everything
   there;
4. crash (`docker kill --signal KILL`, `docker start`): a fresh npm package and Docker image published
   immediately beforehand, with no settle wait, are not lost (RPS-1556: H2's MVStore write-behind used
   to lose exactly that, sometimes every time, until `H2CheckpointPostProcessor` started running
   `CHECKPOINT SYNC` after every protocol write, before the response is sent). It starts from a CLEAN
   restart (`restartRepsy`, 120 s grace period, and on H2 the log must show `database: closing`):
   H2 2.5.250 and later (2.5.252 is what Repsy ships) lose what is committed after an UNCLEAN open once
   about 45 s have passed, checkpointed or not, and a clean close and open resets that (RPS-1976, reproduced
   with plain H2; 2.4.240 and older do not have it). A stop that ends in SIGKILL, for example Docker's default 10 s
   grace on a loaded runner, would otherwise make this test lose a package for a reason that is not
   the one it tests, which is why the stack files set `stop_grace_period: 120s`. Deliberately narrower
   than the other legs' checks: only the fresh publish is checked;
5. sessions: with `OS_APP_JWT_SECRET` unset (every stack file) a restart and a recreate each end a session:
   the access token and the refresh token from before are answered 401 `accessNotAllowed`; recreated with
   `docker-compose.stack-jwt.yml` and a secret (`REPSY_E2E_JWT_SECRET`, random per run), both stay valid
   across a restart and a recreate, and go back to 401 when the stack is restored to no secret.

The helpers are reusable (RPS-1487, the upgrade path, recreates on another image with them),
`src/clients/stack.ts`:

- `restartRepsy(stopTimeoutSeconds?)`, `crashRepsy()`: same container; wait for the healthcheck;
- `recreateRepsy({ env, extraFiles, files })`: `docker compose -p <project> -f <files> up -d --no-deps
--no-build --force-recreate --wait repsy`, from the compose files the container was created from (its
  `com.docker.compose.project.config_files` label) plus overlays, with `env` added to what the stack files
  interpolate (`REPSY_IMAGE` for another image, `REPSY_E2E_JWT_SECRET`), and returns the new container id.
  Take `currentComposeFiles()` BEFORE an overlay recreate and pass it to `restoreStack()` (or as `files`)
  to go back; after an overlay the labels name the overlay too. Anonymous volumes are carried over, which
  is what makes it a recreate "on the same volume"; `dataMount()` names the volume to prove it;
- how compose runs inside the runner: it mounts the e2e directory read-only at its HOST path
  (`REPSY_E2E_HOST_DIR`, exported by `run.sh`), so the labels' absolute paths resolve, and forwards the
  ports, `REPSY_E2E_IMAGE_TAG` and `REPSY_IMAGE` the stack files interpolate. `run()` with
  `extendEnv: true` accepts `REPSY_*` variables (a harness tool, not a client).

Every panel session the harness holds dies with a restart of a stack without a fixed secret, so
`relogin()` (a fresh `PanelBackend.login`) comes before any further panel call and before the seeder's cleanup;
a Basic-auth client authenticates per request and never notices. The runner runs with
`REPSY_E2E_WORKERS=1` (`playwright.config.ts`), never against a shared stack. The stack runner image is
about 1.75 GB (JDK, Maven, crane, compose plugin, the helm binary and the Go toolchain; versions pinned in
`docker-compose.runners.yml` next to the maven, docker, helm and go runners' and to be kept equal to
them). Helm and Go grow it by roughly 250 MB (mostly the Go toolchain, RPS-1719/RPS-1720): the packages
and persistence specs publish a chart and a module with the same real `helm`/`go` clients as the helm and
go runners, including go's build-time TLS shim certificate (`go.Dockerfile`'s header) that a
credentialed `go` invocation needs.

Flip checks (each made the named test fail, then reverted): `--renew-anon-volumes` on the recreate (the
volume is another one), the secret set in the "unset" case (the token after the restart is accepted),
`STORAGE_BASE_PATH=/home/appuser/.repsy` in the stack file (control test: the path is not under `/app/data`;
without it the recreate test: Maven 404).

### Upgrade path: the previous release on a populated volume (RPS-1487)

`tests/stack/upgrade.spec.ts` (`@local-only`, `@upgrade`, serial, opt-in) is what `README.md` (the repository
one) "Upgrading" promises, run for real: the PREVIOUS release's published image runs on fresh volumes, is
filled with the real clients, and its container is then recreated on the image under test, on the same
volumes. PostgreSQL and embedded H2 are the same spec (`--h2`): both databases migrate differently (H2 has a
Java migration, V0014) and keep their data in different volumes.

```bash
./run.sh local up --upgrade [--h2]       # (or REPSY_E2E_UPGRADE=1) the previous release, on fresh volumes
REPSY_E2E_UPGRADE=1 ./run.sh test --protocol stack --grep @upgrade
./run.sh local down --upgrade [--h2]     # the stack ends on the image under test: throw it away
```

**One constant names the previous release**: `PREVIOUS_RELEASE` in `src/upgrade/previous-release.ts`
(`26.08.4`, the image `repo.repsy.io/repsy/os/repsy:26.08.4`, pullable without a login). The spec imports it
and `run.sh` reads that line with `sed`. **Bump it after each release**, to the newest published tag (the Git
tags carry a `v`, the image tags do not), and read the spec's per-release expectations again: the password
reset (V0017) and the Docker manifest migration (V0024) only happen from a release before them, so the day the
previous release already has both, the accounts and the layout parts of the spec need another shape.
`REPSY_E2E_UPGRADE_FROM=<tag>` (the nightly's `upgrade_from` input) overrides it for one run. `local up
--upgrade` pulls it first and stops with a clear message when it cannot (no network, tag not published).

**After a release** (releases are cut by hand, by pushing a `v*` tag that `release.yml` builds, and no checklist in the
repository lists steps, so this is the list): once `repo.repsy.io/repsy/os/repsy:<new tag>` is pullable,

1. set `PREVIOUS_RELEASE` in `src/upgrade/previous-release.ts` to the new tag (no `v`);
2. read the spec's per-release expectations again (`tests/stack/upgrade.spec.ts`): `PREVIOUS_SCHEMA_VERSION`, the V0017 password
   reset and V0024 Docker manifest expectations only hold for a previous release that predates those migrations, and the count
   of applied migrations changes;
3. run `gh workflow run e2e-nightly.yml -f suite=upgrade` and read both legs.

Skipping it does not turn a leg red: they keep upgrading from the old tag, which proves the path from a release that fewer and
fewer installations still run. Doing step 1 without step 2 does: a tag that already contains V0017 and V0024 leaves the
accounts and layout tests with nothing to migrate.

What `--upgrade` does (`docker-compose.stack-upgrade.yml`, an overlay row like the others, "Stack overlays"):
`run.sh` prepares the image under test (`REPSY_IMAGE` as it is, else built as `repsy-os-e2e:<project tag>`,
not started) and starts the previous release from the stack files, whose ports, healthcheck and volumes
work unchanged on it. The overlay gives it the environment of an installation as that release documented it:
`STORAGE_BASE_PATH=/app/data/storage` (no image default yet), `DB_HOST`, `DB_PORT` and `DB_DATABASE` next to
`DB_URL` (the stack files' `DB_URL` selects the database for both releases), `DOCKER_MANIFEST_LAYOUT_REPAIR_INITIAL_DELAY=PT5S`
(the job waits ten minutes by default), the manifest repair switch `REPSY_E2E_UPGRADE_REPAIR` (default on) and
INFO logging for Flyway and the repair job (the application logs at WARN, which hides both, README "Upgrading").
Without the overlay's stack the spec **skips** with the reason (not opted in, or the container is not the
previous release's image); the nightly leg fails on a skip.

**Populating a release the generated client does not know.** The previous release's panel API is not
today's (`POST /api/repos/{type}` and not `POST /api/repos`, `?search=` and not `?q=`, no `/actions/rotate`,
...), so `src/upgrade/legacy-panel.ts` is a plain `fetch` client of the four calls the spec needs (login,
create repo, create user, create deploy token; the envelope and `POST /api/auth/login` are the same). Packages
go through the real clients with the same adapters as the other stack specs (`src/clients/stack-packages.ts`,
shared with the persistence spec): `mvn deploy`, `npm publish`, `crane push` (two tags of an image and a
multi-platform index made with `crane index append`, whose children the previous release stores per tag),
`helm push` and `go` (RPS-1719/RPS-1720: a chart and a module, both protocols long predating the previous
release, so no legacy-client quirk applies to them the way it does to npm below).
Accounts: the admin, a second `ADMIN` and a plain `USER`.

The five tests, in order (the stack keeps its state between them):

1. **control**: on the previous release every package is consumed with the admin's password and with the
   deploy token, Docker by tag and by digest (the index and its children too), and the manifests are stored
   as one file per tag, `manifests/manifest_<12 hex>_<image>_<tag>` (7 files here). Two previous-release
   quirks are proven here and not asserted as behaviour of the new one: `npm install` does not work on it (its
   packument's tarball URL repeats the repo name and answers 404), so npm is checked by fetching the tarball
   itself; and its panel lists every image with size 0 and no digest (see "What it found").
2. **recreate on the image under test**, same volumes (`dataMount` is the same), with the manifest repair OFF:
   Flyway went from schema 11 to the newest version of the image (the count comes from the jar's
   `db/migration`, so it does not go stale: 18 applied on PostgreSQL, 18 on H2 today), the WARN that `DB_HOST,
DB_PORT, DB_DATABASE` are no longer read is logged once, without credentials (and with the H2 sentence only on
   H2), the image's legacy-storage fallback (`holds artifacts and ...`) stays quiet, and the log holds no ERROR.
3. **accounts** (RPS-1615): nothing is reset. No `Admin password has been reset` line is logged; the first
   login of the admin is a Maven client on the wire (HTTP Basic) with the password of the previous release and
   it works (the SHA-256 hash is verified and replaced by BCrypt); the panel logins of both admins and the plain
   user work with their old passwords, a second one works too, and a wrong password is 401; a deploy token
   still consumes every package. That the stored hash is BCrypt afterwards is not visible from outside the
   container and is proven by `PasswordHashUpgradeIT` and `LegacyPasswordMigrationIT` in the backend.
4. **consume and list**: every package again with the admin and with the token (npm now with the real client:
   the new release serves a working tarball URL for a package the old one published), the panel lists the
   three repositories with their types, the deploy tokens by name, the two accounts with their roles, both
   Docker images with their tag counts and the tags. Files served from the legacy names, because the repair is off.
5. **layout repair**: the repair job has not run (no log line, the files untouched), then the container is
   recreated with the job on: `Docker manifest layout repair: 5 repaired, 0 left as they are ..., 0 failed`
   (exactly the five distinct manifests: the digest-named copies the previous release kept of an index's
   children are folded into them), no `manifest_...` file is left outside the storage trash and every
   digest is a file `manifests/sha256:<hex>`, no password was reset, and everything is
   pulled once more by tag and by digest and consumed with the admin and the token.

The spec deletes what it made (`Seeder.cleanup`), so `sweep --all --dry-run`
is clean. It fails loudly if the image under test is the previous release itself (no migration to find).

**What it found (proposed, not pinned):** the previous release never fills a Docker image row's `size` and
`digest`, so the panel lists images with size 0 and no digest (probed on `26.08.4`, single tag too), and the
migrations do not backfill them: an image pushed before the upgrade stays like that until it is pushed again,
while the same push on the new release lists its size and digest. The upgrade spec therefore asserts that
both images and their tags are listed, not their size or digest. The README's "Upgrading" says the repair and
Flyway report at `INFO`, but the default log level is `WARN`, so an operator sees neither line unless
`LOGGING_LEVEL_...` is raised (the overlay does it).

Flip checks (each made the named test fail, then reverted): a digest that was never pushed added to the ones
the repair test expects (`manifests/sha256:000...` is missing, and the repaired count differs), the image under
test set to the previous release itself (`REPSY_IMAGE=repo.repsy.io/repsy/os/repsy:26.08.4`: test 2 finds no
migration to apply).

### Auth-throttle leg (RPS-1477)

The auth throttle (`AuthFailureThrottle`, RPS-1092) is a CPU defence: after `AUTH_THROTTLE_MAX_FAILURES`
failed password checks in a window, a client is refused with a 429 until the window ends. The default stack
sets the limit to 100000 (`docker-compose.stack.yml`), so no other suite trips it, and the backend's
`AuthThrottleIT` uses MockMvc and one address, so this leg is what proves it through Tomcat and both
multiport listeners with a real `X-Forwarded-For`. The overlay `docker-compose.stack-throttle.yml` sets
`AUTH_THROTTLE_MAX_FAILURES=3` and `AUTH_THROTTLE_WINDOW_SECONDS=10`.

```bash
./run.sh local up --throttle                                        # (or REPSY_E2E_THROTTLE=1) add --h2 for H2
REPSY_E2E_THROTTLE=1 ./run.sh test --protocol stack --grep @throttle
sleep 12                                                            # AUTH-11 locks the gateway's bucket, see below
REPSY_E2E_THROTTLE=1 ./run.sh test --protocol ui --grep @throttle   # AUTH-11 of the UI suite, last
./run.sh local down --throttle
```

`tests/stack/auth-throttle.spec.ts` (`@throttle`, the `stack` runner because the log case needs
`logLinesContaining`; every other case is plain HTTP). Every test is its OWN client: it sends its own
`X-Forwarded-For` (`10.<run>.<worker>.<n>`), so its count is never shared with another test or with the
seeder's admin. The docker gateway of the compose network, where every runner's request comes from,
counts as a **trusted proxy** (probed: the header is honoured from it, the default of Tomcat's
`RemoteIpValve` with `server.forward-headers-strategy: native`); nothing in the spec fails
authentication without the header. What it pins:

| Case                   | Asserted                                                                                                                                                                |
| ---------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Basic, repo port       | 3 wrong passwords answer 401 `unAuthorized`; the 4th is 429 `tooManyRequests` (text, `Retry-After` 1-10); the right password of a user not seen before is 429 too       |
| Bearer, repo port      | 3 requests with a Bearer value nobody issued (`npm whoami`) are 401, the 4th is 429 (RPS-1209)                                                                          |
| Panel login, API port  | 3 wrong passwords are 401 `invalidCredentials`, then 429, also for the right password                                                                                   |
| One bucket, two ports  | 2 failures on the API port plus 1 on the repo port lock both ports                                                                                                      |
| Per client             | another address is not locked (a first failure is a plain 401); a request with no `X-Forwarded-For` and a right credential passes (only right ones are ever sent there) |
| Remembered credentials | a credential that already passed once (`VerifiedPasswordCache`) still passes in a blocked bucket; a new one and a wrong one do not                                      |
| Window                 | 11 s after the lock (window + 1 s) the same client authenticates again and a new count starts                                                                           |
| INFO log               | exactly one `Client <ip> (network <ip>) made 3 failed password checks ...` line per client and window (refused attempts do not add one); the next window adds a second  |

**AUTH-11** (`tests/ui/auth/login.spec.ts`, `@throttle`) skips itself unless `throttle` is opted in and
runs in the same leg (it needs a limit below its 30 attempts). It has no `X-Forwarded-For`, so it locks the
docker gateway's bucket, the seeder's admin included, for the window: run the `ui` runner **last** and wait
`WINDOW + 2` seconds before anything logs in as admin, including the leak-check `sweep`
(the nightly does).

Flip checks: `AUTH_THROTTLE_ENABLED: 'false'` in the overlay fails all eight cases (no 429 anywhere); a wait
shorter than the window in the reset case fails it with a 429 where the right password should pass.
The throttle is per client and never per username, so a leg like this cannot be run by other suites in
parallel: any client that fails authentication three times is locked out for ten seconds.

### Probe-ban leg (RPS-2328)

The probe ban (`SuspiciousRequestThrottle`, RPS-2319/RPS-2321) bans a client that sends probes: path
traversal, secret-hunting paths, scripts the server does not have, injection payloads, a scanner's
User-Agent. A false positive bans a real user, and the classifier's unit tables are built from request
shapes someone already knew about. This leg is the proof against the real clients that the `@smoke` tests of the
protocol runners drive (Maven, npm and its alternatives, Cargo, NuGet, Docker, Helm, PyPI, Go, Ruby) and the
panel in a browser. The
overlay `docker-compose.stack-probe-ban.yml` sets `PROBE_THROTTLE_MODE=enforce` and
`PROBE_THROTTLE_MAX_STRIKES=1`, so ONE request that any signal counts bans the client for an hour.

Every runner reaches Repsy from the docker gateway, so the first false positive bans the gateway and every
request after it is a 429: the runners after it fail loudly, and the first failure names the culprit.
Nothing here reads a metric: the evidence is the exit status of the runners and the Repsy log. The overlay
raises the log level of `io.repsy.protocols.shared.auth` to INFO, because the root level is WARN and the line
that a window's first probe writes is an INFO line.

```bash
./run.sh local up --probe-ban                                      # (or REPSY_E2E_PROBE_BAN=1) add --h2 for H2
REPSY_E2E_PROBE_BAN=1 ./run.sh test --protocol skeleton,maven,npm,npm-clients,cargo,nuget,docker,helm,pypi,go,ruby,ui --grep @smoke
REPSY_E2E_PROBE_BAN=1 ./run.sh test --protocol stack --grep @probe-ban   # last: it reads the log of the whole leg
./run.sh local down --probe-ban
```

`tests/stack/probe-ban.spec.ts` (`@probe-ban`, the `stack` runner because it reads the container log with
`logLinesContaining`; `@cloud-skip`) has two serial cases, each from a client address of its own
(`X-Forwarded-For`, as in the auth-throttle spec), so the gateway is never banned by this file:

| Case                    | Asserted                                                                                                                                                                                                 |
| ----------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| The overlay really bans | one request for `/.env` on the API port is not itself refused; the next request of that client is 429 on the API port and on the repo port, with `Retry-After` (1-3600) and the body `Too many requests` |
| Nobody else was counted | the Repsy log holds lines of the probing client (the log is read and the needle matches) and no `suspicious request(s)` line of any other client; such a line names the client and the signal families   |

The first case keeps the leg honest: an overlay that silently did nothing would pass every runner. The second
catches what the runners cannot: a signal that adds strikes without banning alone (`SCANNER_UA`), and a client
whose requests were counted but whose spec did not fail. The api runner sends probe shapes on
purpose (`../` paths) and never runs on this stack. The leg runs `@smoke` because the full
catalogs of the other runners have not been checked against the strict stack; to try one, give `run.sh test`
a wider `--grep` by hand and read the failures as findings.

Adding a client to the matrix means adding its `@smoke` test to its runner; there is no list here to extend.
When a spec fails on this stack with 429, read `./run.sh local logs --probe-ban | grep 'suspicious request'`
for the signal families and the request, then fix the classifier (`SuspiciousRequestClassifier`), never the
client.

### SSO leg (RPS-2936)

Single sign-on of the instance (RPS-2930 to RPS-2935) against a real identity provider. The other SSO specs of the
UI suite (`tests/ui/sso/sso-settings.spec.ts`, `sso-sign-in.spec.ts`, `sso-users.spec.ts`) stub the API; this leg
signs in through Keycloak's own form, over OIDC and SAML. `./run.sh local up --sso` (or `REPSY_E2E_SSO=1`) adds
`docker-compose.stack-sso.yml`:

- **Keycloak** (`quay.io/keycloak/keycloak`, pinned to the release Repsy Cloud's SSO leg uses; admin `admin`/`admin`)
  with the realm `sso/realm-repsy-e2e.json` imported at start: the confidential OIDC client `repsy` (secret
  `repsy-e2e-oidc-secret`, a `groups` claim) and the groups `dev` and `ops`. The realm, the Keycloak service and the
  helpers are Repsy Cloud's (RPS-2865, `repsy/repsy-cloud/e2e/harness/sso/` and `src/ui-cloud/sso/` of repsy-mono),
  without its DNS stub: Repsy OS checks a list of allowed e-mail domains, not a TXT record.
- **One address for the browser and Repsy.** Keycloak listens on `8380 + offset` (`REPSY_E2E_KEYCLOAK_PORT`) inside its
  container as well, and is the network alias `keycloak.localhost`. The browser resolves every `*.localhost` name to
  the loopback, where the port is published (the runners have the host network), so `http://keycloak.localhost:<port>`
  is the issuer both see and no token is refused for its issuer. Node does not resolve `*.localhost`, so the admin API
  is called at `localhost:<port>` (`src/ui/sso/keycloak.ts`).
- **Offset stacks need nothing more.** Repsy builds its OIDC callback, SAML entity id and ACS, and the panel address it
  sends the browser back to, from the request the browser made (`localhost:<8080 + offset>`), so the lesson of
  Repsy Cloud's RPS-2926 (a redirect to a fixed port) cannot happen here.
- **Repsy's settings.** A one-shot `sso-init` (the JRE image of the TLS and proxy overlays) generates
  `SSO_ENCRYPT_KEY` and a throwaway SAML service provider pair (`SSO_SAML_SP_KEY`, `SSO_SAML_SP_CERT`) into
  `e2e/.sso/<project>` (git-ignored; nothing is committed), and reuses them on the next `up`. Each file is named after
  its variable and Repsy reads the directory as a Spring config tree (`SPRING_CONFIG_IMPORT=optional:configtree:...`),
  so the PEM keeps its line breaks. `SSO_HTTP_ALLOWED_HOSTS=keycloak.localhost` lets Repsy call a plain-http IdP on a
  private address, which it refuses for any other host.

```bash
./run.sh local up --sso                                     # (or REPSY_E2E_SSO=1) add --h2 for H2
REPSY_E2E_SSO=1 ./run.sh test --protocol ui --grep @sso
./run.sh local down --sso
```

`tests/ui/sso/sso-keycloak.spec.ts` (`@sso`, `@cloud-skip`: Cloud's own Keycloak specs are `ui-cloud/sso/`) skips
without the opt-in. The instance has one connection, so its tests run serially, each writes the connection it needs
through the API (the first through the page) and the last one removes it. Every Keycloak user is named after a username
the seeder reserved, so the user Repsy makes for it is adopted by the seeder and deleted with the test; teams and access
rules are deleted by the test that made them, and Keycloak users and SAML clients after each test.

| Case     | Asserted                                                                                                                                                                                                                                                                                                       |
| -------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| SSO-03-A | an ADMIN sets up OIDC with an allowed domain on `/users/sso`; a Keycloak user of the domain signs in with "Sign in with SSO" and gets a USER account the connection manages; the audit log says `oidc`                                                                                                         |
| SSO-03-B | a user outside the allowed domains ends on `/sso/callback` with `ssoDomainNotAllowed`; no user is made                                                                                                                                                                                                         |
| SSO-03-C | rules map the group `dev` to a team and `ops` to ADMIN: the first sign-in adds both (the session's token is an ADMIN's); out of the groups in Keycloak, the next sign-in removes both                                                                                                                          |
| SSO-03-D | `/cli/auth` signed out: the login page, "Sign in with SSO", Keycloak, and the authorize screen of the same link opens for the SSO user                                                                                                                                                                         |
| SSO-03-E | a password user the IdP names is linked after its password sign-in; once an ADMIN requires SSO on the page, its panel login is 403 `ssoRequired` and its Basic password is refused, its personal access token still reads and answers the panel, and the local password ADMIN still signs in on the login form |
| SSO-03-F | suspending an SSO user ends its session (the access token is 401, the refresh token too) and the next SSO sign-in ends with `ssoAccountSuspended`                                                                                                                                                              |
| SSO-03-G | the same sign-in over SAML (a Keycloak SAML client named after the SP entity id, the connection from the realm's metadata URL): a USER account, a team from the `groups` attribute, `saml` in the audit log                                                                                                    |

Repsy Cloud runs its own SSO specs against its own Keycloak overlay (RPS-2865); this leg has no Cloud counterpart.

### Encrypted storage leg (RPS-2954)

Repsy OS keeps its packages on Repsy Cloud's storage, encrypted (epic RPS-2948): with `STORAGE_BACKEND=repsy-cloud`
the Repsy Cloud storage plugin (repsy-mono's `repsy/repsy-os-storage-s3`, shipped as `repo.repsy.io/repsy/os/repsy-s3`)
writes every object, content encrypted with Tink and every name below a repository encrypted with AES-SIV, to the
account's prefix of a B2 bucket, with a short-lived key it asks Repsy Cloud for (`POST /api/storage/credentials`, an OS
link token `rsl-...`). `./run.sh local up --encrypted` (or `REPSY_E2E_ENCRYPTED=1`, PostgreSQL only) adds
`docker-compose.stack-encrypted.yml`:

- **The image** is the image under test with the plugin in `/app/ext`, built by `repsy-cloud/build-image.sh` with
  repsy-mono's own plugin Dockerfile. The plugin is private and not vendored here: set `REPSY_E2E_MONO_DIR` to a
  repsy-mono checkout whose `repsy/repsy-os` folder holds the Repsy OS sources to compile against (a symlink to this
  checkout works), with the `repsy-ext-maven` credentials in `~/.m2/settings.xml` (repsy-mono's `AGENTS.md`). Or set
  `REPSY_E2E_ENCRYPTED_IMAGE` to an image that already has the plugin.
- **MinIO** stands in for B2: the bucket `repsy-vault` on tmpfs (it dies with the stack) and two users limited to the
  prefix `e2e-account/`, one read-write and one read-only, created by `repsy-cloud/minio-init.sh` in the `minio-mc`
  service, which stays up so the spec can read the raw bucket.
- **`cloud-stub`** (`repsy-cloud/credentials-stub.py`) stands in for Repsy Cloud's credentials endpoint (RPS-2968): it
  answers one of the two users, with a 75 s lifetime so Repsy asks again every 15 s (the plugin's timings are shortened
  in the overlay), and the read-only user with `readOnly: true` while its mode file says `ro`. repsy-mono's cloud-local
  leg runs the same stack against the real endpoint instead.
- **The master key** is `STORAGE_ENCRYPT_KEY`, a random key `local up` writes to `e2e/.encrypted/<project>/master-key`
  (owner-only, git-ignored) for each fresh stack; `run.sh test` with the switch hands it to the stack runner.

```bash
REPSY_E2E_MONO_DIR=../../repsy-mono ./run.sh local up --encrypted
REPSY_E2E_ENCRYPTED=1 ./run.sh test --protocol maven,npm,cargo,nuget,docker,helm,pypi,go,ruby --grep @smoke
REPSY_E2E_ENCRYPTED=1 ./run.sh test --protocol stack --grep @encrypted   # last: it recreates Repsy with other keys
./run.sh local down --encrypted
```

The `@smoke` set of the nine protocol runners proves each real client on encrypted storage. `tests/stack/encrypted-storage.spec.ts`
(`@encrypted`, serial, the stack runner) then proves what only the stack shows; it publishes with `mvn`, `npm` and `crane`
and a raw Maven PUT of a marker file (a run-unique plaintext, repeated):

| Case                      | Asserted                                                                                                                                                                                                                                                                                                                                                                                                               |
| ------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Ciphertext only           | every object of the raw bucket (copied out of MinIO as its root user) is under `e2e-account/`; no object contains the marker; no path segment below `<type>/<repo id>/` is a name a client sent; no path holds a repository name                                                                                                                                                                                       |
| Read-only key             | with the stub on `ro`, an upload is refused with 403 `diskUsageExceeded` within the key's lifetime, every package and the marker still download byte for byte; back on `rw`, uploads work again                                                                                                                                                                                                                        |
| Repsy Cloud unreachable   | stub stopped: the key Repsy holds keeps working, then storage calls answer 503 with `Retry-After` once it is stale; Repsy recovers by itself when the stub is back                                                                                                                                                                                                                                                     |
| Start without Repsy Cloud | restarted while the stub is stopped, Repsy starts and answers 503; it serves as soon as the stub answers                                                                                                                                                                                                                                                                                                               |
| Wrong key                 | recreated with another `STORAGE_ENCRYPT_KEY`, Repsy exits with `The storage master key is wrong`; the right key starts it and everything reads back                                                                                                                                                                                                                                                                    |
| Rotation                  | `STORAGE_ENCRYPT_KEY` new + `STORAGE_ENCRYPT_KEY_PREVIOUS` old: the new key id is active and everything reads back; the old key alone is refused; no rotating back (a retired key never returns), so the stack ends on the spec's key                                                                                                                                                                                  |
| Recovery file             | the recovery file is downloaded (`no-store`); a recreate on a fresh `/app/data` without a key exits with `master key is missing`; the file copied to the key file's place (0600, `appuser`) starts it with the original key id, everything readable                                                                                                                                                                    |
| Rotation in the panel     | (RPS-2984) on the key file: `start-rotation`, `cancel-rotation`, a confirm without a rotation is 409 `storageKeyRotationNotPending`; started again, the recovery file holds the new key, a wrong checksum is 400; the right one makes it active, no repo key stays wrapped by the old key, a restart starts on the key file; with `STORAGE_ENCRYPT_KEY` set, `start-rotation` is 409 `storageMasterKeyFromEnvironment` |
| Rekey                     | (RPS-2984) a version of the raw repo is deleted (its file goes to the trash in the repo), then `rekey`: 202, `DONE`, a new data key, the previous one deleted; no object of the repo is left under an old name and their number is the same (the trash moved); everything reads back, the deleted file stays 404                                                                                                       |
| Delete, purge, shredding  | (RPS-2984) a deleted repo keeps its objects and its key, `shred_after` a trash window (P7D) away; `TRASH_RETENTION` cannot be under a day, so the spec moves `shred_after` into the past in the database, and the key task (every 15 s in the overlay) erases the repo's objects, trash included, and deletes its keys (`storage-key.shred`)                                                                           |
| Database backup, restore  | (RPS-2984) `POST /api/database-backups/actions/run` stores `e2e-account/backups/repsy-db-...-<key id>.postgresql.rbk`, which holds no repository name and no `PGDMP`; the database is dropped and Repsy started on a fresh `/app/data` with `REPSY_BACKUP_RESTORE=latest`: everything reads back (`database-backup.restore`)                                                                                           |
| Migration                 | (RPS-2984) a new plaintext install (`file-system`, encryption off, empty database and disk) gets packages from `mvn` and `npm` and a raw marker; with `STORAGE_MIGRATION_TARGET=repsy-cloud` and the key the migration `COMPLETED` with no failed object; after the switch to `repsy-cloud` everything reads back and the bucket holds no plaintext of it                                                              |

The stub is the default. `REPSY_E2E_CLOUD_URL` and `REPSY_E2E_CLOUD_STORAGE_TOKEN` point Repsy at a real Repsy Cloud
instead: repsy-mono's cloud-local stack with its vault overlay, where the real `POST /api/storage/credentials` mints
the keys (repsy-mono `repsy/repsy-cloud/e2e/README.md`, "Encrypted storage leg"). Run only the clients' `@smoke` then:
`encrypted-storage.spec.ts` drives the stub.

The spec's rotation cases retire the stack's master key for good (a retired key never comes back), and its restore and
migration cases replace the database (`postgres` is reached with `docker exec ... psql`): the stack ends as an install
the spec made, on a key that only the spec knew, so run `./run.sh local down --encrypted` before the next
`local up --encrypted`. The overlay passes `REPSY_E2E_STORAGE_BACKEND`, `REPSY_E2E_STORAGE_ENCRYPTION_ENABLED`,
`REPSY_E2E_STORAGE_MIGRATION_TARGET` and `REPSY_E2E_BACKUP_RESTORE` through for those recreates.

The Cloud side of this storage (the account's disk usage metered from the bucket, RPS-2972) is checked in repsy-mono's
cloud-local leg. The nightly `encrypted` leg
builds the plugin from repsy-mono with the `repsy-release-bot` App token and the `repsy-ext-maven` read credentials
(`REPSY_EXT_MAVEN_USERNAME`/`REPSY_EXT_MAVEN_TOKEN`, else `REPSY_REGISTRY_*`), which
`repsy-cloud/maven-settings.xml` reads from the environment (`REPSY_E2E_MAVEN_SETTINGS`), and pushes nothing.

## TLS stack (RPS-1474)

Repsy has optional HTTPS listeners of its own (the main README's "HTTPS / SSL": `API_SSL_*` for 8443 next to
the panel API, `REPO_SSL_*` for 9443 next to the package protocols; HTTP stays open). Every other suite
talks plain HTTP to a stack behind no proxy, so the `tls` overlay (`docker-compose.stack-tls.yml`, see
"Stack overlays") is what proves those listeners with real clients: each runner reaches Repsy over https and
has to trust its certificate in its own way.

```bash
./run.sh local up --tls                                   # (or REPSY_E2E_TLS=1) add --h2 for H2
REPSY_E2E_TLS=1 ./run.sh test --protocol skeleton,api,go,docker,npm --grep @smoke
./run.sh local down --tls
```

The overlay also sets `APP_HSTS_MAX_AGE=31536000` (RPS-1514), the opt-in HSTS header that is off on the default
stack, so `tls-listeners.spec.ts` can pin that it is sent on the two https listeners and never on the http ones.

Give `test` and `sweep` the switch (`REPSY_E2E_TLS=1`) as well as `up`: `test` cannot see the stack, so the
switch is what makes it use the https URLs. A plain `test` against a TLS stack still reaches the http ports,
but npm and NuGet then follow the https `REPO_BASE_URL` they name (below) without a trusted CA.

**Certificates.** Nothing is committed. A one-shot `tls-init` service (`eclipse-temurin:25-jre`, `keytool`
only, run as the invoking user) writes into `e2e/.tls/<project>` (git-ignored; `run.sh` creates the
directory, since Docker would create it as root) once and reuses it after that, because a running Repsy
holds the keystore; delete the directory for new ones:

| File             | What                                                                                                                                                                     |
| ---------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `ca.pem`         | the throwaway CA (`CN=Repsy e2e CA`, 10 years) every client trusts                                                                                                       |
| `leaf.pem`       | what Repsy serves, signed by it: `CN=localhost`, SANs `localhost`, `repsy` (the compose service), `127.0.0.1`, `::1`                                                     |
| `keystore.p12`   | the leaf key and chain, mounted into Repsy at `/app/certs` (the README's documented path); password `changeit`                                                           |
| `truststore.p12` | the JDK's own trusted roots plus the CA, as a Java truststore for the JVM clients (`REPSY_E2E_TLS_TRUSTSTORE`, password `changeit`); rebuilt from `ca.pem` on every `up` |

**Ports and URLs.** The https ports are 8443/9443 plus the port offset (`REPSY_E2E_API_TLS_PORT`,
`REPSY_E2E_REPO_TLS_PORT`); the offset cap is now computed on 9443. Offsets that differ by a multiple of 1000 collide (8443 + 1000 is 9443), so keep to
100..900. With TLS on, `run.sh` exports
`REPSY_API_BASE_URL`/`REPSY_REPO_BASE_URL` as the **https** URLs (a value the user set still wins), and keeps
the http ones in `REPSY_E2E_PLAIN_API_BASE_URL`/`REPSY_E2E_PLAIN_REPO_BASE_URL` (`env.plainApiBaseUrl`,
`env.plainRepoBaseUrl`, equal to the normal ones without TLS). The repo URL is also the stack's `REPO_BASE_URL`.

**How every runner trusts the CA.** Not in `docker-compose.runners.yml`: `run.sh test|sweep` adds them to
`docker compose run` for every runner it starts (`tls_run_args`), so a runner added later needs nothing, and a
stack without TLS sets none of them (an empty `SSL_CERT_FILE` would replace the system trust store). It mounts
`e2e/.tls/<project>` at `/tls` and sets, each read by the clients that use it: `SSL_CERT_FILE` (Go, OpenSSL,
.NET on Linux), `NODE_EXTRA_CA_CERTS` (Node: the harness's own `fetch`, npm, pnpm, yarn, bun), `REQUESTS_CA_BUNDLE`
(Python: pip, twine), `CARGO_HTTP_CAINFO` (Cargo), `CURL_CA_BUNDLE` (curl), plus `REPSY_E2E_TLS_CA_FILE`,
`REPSY_E2E_TLS_TRUSTSTORE(_PASSWORD)` for the JVM clients ("Every client over TLS" below). A client's environment is an allow-list, so the names are in `TRUST_VARIABLES`
(`src/clients/client-env.ts`) and the npm-family's `sealedEnv` copies them too. The `ui` runners take part since
RPS-1651: a browser keeps its own trust store, which no variable feeds, so their contexts ignore certificate errors
when `REPSY_E2E_TLS_CA_FILE` is set ("The panel over https" under "UI suite: Firefox and WebKit").

**`tests/skeleton/tls-listeners.spec.ts`** (`@tls`, `@smoke`, skipped without the overlay) pins:

| Case                       | Asserted                                                                                                                                                                                            |
| -------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Listeners                  | the panel API and the protocols answer on the https and the http port; a token issued over https works on the http port; plain http to a TLS port is Tomcat's `400`, TLS to a plain port is refused |
| Certificate                | chain to the CA (`authorized`), the SANs above, valid for `127.0.0.1` too; a Node child **without** `NODE_EXTRA_CA_CERTS` gets `SELF_SIGNED_CERT_IN_CHAIN` (the control), with it `401`             |
| Cargo `config.json`        | `dl` and `api` follow the listener: https on 9443, http on 9090 (built from the request)                                                                                                            |
| Docker `WWW-Authenticate`  | the realm follows the listener the same way                                                                                                                                                         |
| npm `dist.tarball`         | the configured `REPO_BASE_URL` (https) on **both** listeners: it wins over the request (README "npm tarball URLs")                                                                                  |
| NuGet service index `@id`s | the same: every `@id` names the https `REPO_BASE_URL`, also when asked on the http port                                                                                                             |
| Panel snippets             | `static-env.js` carries the https repo URL                                                                                                                                                          |

**Go without the shim.** On a TLS stack the target is https, so `goEnv` embeds the credentials in an https `GOPROXY`
and Go trusts the CA through `SSL_CERT_FILE`; the in-process shim is never started. In
`tests/go/publish-consume.spec.ts` the plain-http refusal case (H3) runs against the plain port
(`plainRepoBaseUrl`, still there), and the shim wire-sequence case (H8/H19) has an https twin: a credentialed
`go mod download -json` straight at Repsy's TLS listener, whose `Info`, `GoMod` and `Zip` files exist and
whose zip is the published one, with the shim's trace unchanged.

**Runs of this part** (own stack, offset 200, image of main): skeleton `@tls` 12/12, `api` `@smoke` 18/18,
go full 43 passed and 1 skipped (the shim case), docker full 56/56, npm full (its RPS-1559 cases were expected failures until the fix, below).
Flip checks: with `SSL_CERT_FILE` withheld from the runner the go `@smoke` cases fail with `tls: failed to verify
certificate`; with `NODE_EXTRA_CA_CERTS` and `SSL_CERT_FILE` withheld every npm and docker case fails with `self-signed
certificate in certificate chain`; the untrusted-child case above pins the same thing permanently.

**RPS-1559 (fixed): Repsy's own https connectors used to miss settings the plain ones get.** `SslConnectorCustomizer` built a
bare connector, without `EncodedSolidusHandling.DECODE` and the connection timeout that `TomcatMultiPortConfig`
sets on the others, and response compression did not reach it (Spring Boot applies its connector customizers, and
`server.compression`, to the primary connector only). Observed on 9443 against 9090: a request path with `%2F` (an npm
**scoped** package, `@scope%2Fname`, which is how `npm publish`/`install` spell it) was answered by Tomcat with a bodyless
`400 Bad Request`, and a large packument was not gzipped for `Accept-Encoding: gzip`. Both connector kinds now take the
same `RepsyConnectorSettings` (`libs/multiport`); the 9443 connector also compresses like 9090, and the 8443 one is
uncompressed like 8080 (see `server.compression` in `application.yml`). The `test.fail(optedIn('tls'), 'RPS-1559: ...')`
marks that these `tests/npm` cases carried on a TLS stack are gone:

- `publish-consume.spec.ts`: the scoped package real client round trip (RPS-1205);
- `packument-read.spec.ts`: the publish body (RPS-1390), HEAD (RPS-1358) and tarball download (RPS-1363) cases, which
  publish a scoped name, and the large packument compression case (RPS-1359);
- `unpublish.spec.ts`: unpublishing one version of a scoped package, and the only version of a scoped package.

The backend side is pinned by `NpmOverOwnTlsIT` (a real Tomcat with a self-signed certificate: encoded slash, scoped
publish and gzip over the TLS port, connection timeout) and `SslConnectorCustomizerTest`.

The `@smoke` cases of the other runners meet none of them (no other protocol puts a `%2F` in a path); "Every client over TLS" has the npm-clients cases that do.

### Every client over TLS (part b)

`REPSY_E2E_TLS=1 ./run.sh test --protocol <runner> --grep @smoke` for every runner but `ui` and `stack` is the
nightly `tls` leg ("CI"). Each client reaches `https://localhost:9443` (plus the panel over 8443 where a runner
uses it) and trusts the CA the way it always does, with no `--insecure` and no skip-verify flag anywhere:

| Runner / client                                                                                         | Trusts the CA through                                                                                                                                                                                                                                            |
| ------------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `maven`: mvn, gradle (groovy, kotlin, plugin builds), sbt, ant/ivy                                      | `JAVA_TOOL_OPTIONS` (`javax.net.ssl.trustStore*` of `truststore.p12`), built by `jvmTrustEnv()` in `src/clients/client-env.ts` and added by `clientEnv()`, so every JVM a client starts (mvn and its forks, the gradle client and its daemon, sbt, ant) reads it |
| `cargo`                                                                                                 | `CARGO_HTTP_CAINFO`                                                                                                                                                                                                                                              |
| `nuget`: `dotnet` (push, restore)                                                                       | `SSL_CERT_FILE` (OpenSSL on Linux)                                                                                                                                                                                                                               |
| `pypi`: pip, twine                                                                                      | `REQUESTS_CA_BUNDLE` (both are `requests` based)                                                                                                                                                                                                                 |
| `helm`: classic (`helm repo`, `cm-push`) and OCI (`helm push`/`pull`, `--plain-http` left off on https) | `SSL_CERT_FILE` (Go)                                                                                                                                                                                                                                             |
| `ruby`: gem, bundler                                                                                    | `SSL_CERT_FILE` (OpenSSL)                                                                                                                                                                                                                                        |
| `npm-clients`: npm, pnpm, yarn 1, yarn 4, bun                                                           | `NODE_EXTRA_CA_CERTS`, copied into their sealed environment by `sealedEnv`                                                                                                                                                                                       |
| `docker`: crane; `go`: go; `npm`: npm                                                                   | `SSL_CERT_FILE` (Go), `NODE_EXTRA_CA_CERTS` (part a); `crane` runs without `--insecure` on https                                                                                                                                                                 |

The JVM truststore is **not** the CA alone: a truststore replaces the JDK's for the whole process, and Maven and Gradle
also resolve plugins from Maven Central (a CA-only store fails them with `PKIX path building failed`, observed). So
`tls-init` copies the JDK's `cacerts` and imports the CA into the copy (`keytool`, password `changeit`). Setting
`JAVA_TOOL_OPTIONS` only when `REPSY_E2E_TLS_TRUSTSTORE` is set keeps the "Picked up JAVA_TOOL_OPTIONS" line off the
stderr of every client on a default stack. On a TLS stack no spec pins a client's stderr, and all 20 `@smoke` cases
of the maven runner pass with it.

**The wire recorder** (`src/clients/npm-family/wire-recorder.ts`, the in-process proxy the npm-clients `@wire`,
`@scopes` and `@always-auth` cases put between a client and Repsy) forwarded with plain `http.request` whatever the
upstream was, so on a TLS stack it spoke http to the TLS port and got Tomcat's `400` for every request through it.
It now uses `https.request` for an https upstream (the runner's Node trusts the CA); its own side stays plain
http, as the client under test is configured with. The full npm-clients catalog on a TLS stack is green with
that: 208 passed (with the RPS-1559 expected failures of the time, below), 6 skipped, 0 failed.

**RPS-1559 in npm-clients (fixed).** Every npm-family client spells a scoped name `@scope%2Fname`, so the scoped cases of
`tests/npm-clients` met the same bodyless `400` as `tests/npm`, and 13 of them carried
`test.fail(optedIn('tls'), 'RPS-1559: ...')` on a TLS stack: the scoped read/publish of the token-routing matrix (all five
clients), bun's scoped publish and `.npmrc` scopes cases, yarn berry's scoped read (H-7) and lockfile (H-9) cases, and yarn
classic's scoped `always-auth` and the three scoped-publish `.yarnrc`/`.npmrc` cases. The marks are removed with the fix.
`yarn berry settings > plain http needs unsafeHttpWhitelist (H-6)` has no http registry to refuse on a TLS stack and skips
itself there.

**URLs that follow a client** (`tests/skeleton/tls-client-urls.spec.ts`, `@tls`, `@smoke`, skipped without the overlay)
extends the table above to the remaining protocols, each read on 9443 and on 9090:

| Case     | Asserted                                                                                                                                                                                                   |
| -------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| PyPI     | the PEP 503 project page carries ABSOLUTE file links built from the request: `https://localhost:9443/...` on the TLS port, `http://` on the plain one, so pip and twine stay on the scheme they asked with |
| Helm     | the classic `index.yaml` lists chart `urls` as relative references (`charts/<name>-<version>.tgz`) and holds no `http(s)://` anywhere, so `helm` resolves them against the URL it was given                |
| Maven    | the directory page links its entries relatively                                                                                                                                                            |
| Ruby, Go | the compact index (`/versions`, `/info/<gem>`) and Go's `@v/list`/`@latest` carry no absolute URL                                                                                                          |

**skopeo, regctl, oras, uv and deno** (the adapters merged beside this part) need nothing beyond the CA on the runner:
`docker-tls.ts` is the one place that decides their TLS flags, and on an https repo URL without
`REPSY_E2E_INSECURE_REGISTRY` it leaves verification ON (skopeo's `--tls-verify`, regctl's `tls: enabled`), so they use the
runner's trust variables; uv and deno get them through `clientEnv`/`sealedEnv` like the rest.
**oras is the exception**: it speaks plain http to `localhost` unless told otherwise (`oras login` did
`GET http://localhost:9443/v2/` and got Tomcat's `400` from the TLS port), so `orasTlsFlags()` now returns an explicit
`--plain-http=false` (or `--from-`/`--to-plain-http=false`) when TLS is verified. A default stack keeps `--plain-http`.
Whichever adapter comes next needs its own TLS setting decided in that file (or in its own client env), and a run of its
`@smoke` (and full catalog) on a TLS stack recorded under "Runs of this part".

**Runs of this part** (own stack, offset 200, image of main, `REPSY_E2E_TLS=1`): `@smoke` skeleton 21, maven 23, npm 5
(the RPS-1559 expected failure, since fixed, included), npm-clients 11, cargo 12, nuget 12, docker 8, helm 7, pypi 7, go 10 + 1 skipped (the shim case),
ruby 7, api 277: all green, none retried (run as the nightly leg runs them, then its opt-in check). The full catalogs on the same stack (not part of the nightly leg, run once for this part):
maven 238 passed and 1 skipped, cargo 49, nuget 51, helm 63, ruby 51, go 48 and 1 skipped, npm-clients 208 (the 13 RPS-1559
expected failures, since fixed, among them) and 6 skipped, and, after merging the skopeo, regctl, oras, uv and deno adapters, docker 106 passed
and 1 skipped (the 4 RPS-1490 expected failures among them) and pypi 66 passed and 3 skipped; no failure anywhere.
Flip checks: with the client-side trust withheld and the harness's own kept (`NODE_EXTRA_CA_CERTS` only), maven's `@smoke`
fails 18 of 20 with `PKIX path building failed`, cargo 11/11 with `SSL peer certificate ... was not OK`, nuget 12/12
with `Unable to load the service index`, pypi 5 of 6 (`CERTIFICATE_VERIFY_FAILED` by hand), helm 7/7 and docker 6/6
with `x509: certificate signed by unknown authority`, ruby 3 of 7 (bundler's "your system doesn't have the CA
certificates"), go 8 of 10; with `NODE_EXTRA_CA_CERTS` withheld from the npm-clients' sealed environment only,
all 11 npm-clients cases (deno included) fail with `self-signed certificate in certificate chain`; with every client-side
variable withheld the docker runner's crane, skopeo, regctl and oras cases fail (35 of 54) and pypi's pip, twine and uv cases fail 6 of 7. (The
passing rest of each are cases that talk only to the harness.)

### Size-limit leg (RPS-1482)

Every package format has an upload size limit, and a limit nobody exercises is a limit nobody knows still works.
The default stack leaves them at their defaults (100-500 MB), so the overlay `docker-compose.stack-limits.yml`
sets the configurable ones to **64 KiB** (`MULTIPART_MAX_FILE_SIZE`, `MULTIPART_MAX_REQUEST_SIZE` 256 KiB,
`RUBY_MAX_GEM_SIZE`, `CARGO_MAX_CRATE_SIZE`, `GO_MAX_MODULE_ZIP_SIZE`, `NPM_MAX_PUBLISH_SIZE`; the request limit
stays above the file limit so the file limit is what trips). No other suite may run there: any package over 64
KiB is refused.

```bash
./run.sh local up --limits                                        # (or REPSY_E2E_LIMITS=1) add --h2 for H2
REPSY_E2E_LIMITS=1 ./run.sh test --protocol pypi --grep @limits   # and helm, nuget, ruby, cargo, go, npm, npm-clients, api
./run.sh local down --limits
```

Per real client, `tests/<protocol>/size-limits.spec.ts` (`@limits`, registered by `registerSizeLimitSpecs`,
`src/scenarios/size-limits.ts`; the push is `src/clients/oversize.ts`) runs two tests. The package is padded with
RANDOM bytes (`src/clients/padding.ts`: gems, crates and charts are gzipped, so compressible padding would slip under):

- **over the limit** (about 100 KB): the client exits non-zero and prints the message below, a raw replay of the same
  package to the route the client uses answers what the server really sends, and the adapter's `fingerprint` shows
  the repository exactly as before ("Nothing stored");
- **under the limit** (about 20 KB, same client, a fresh repo): the push succeeds and the package is in the repository,
  so the limit is what refused the first push, not a client or a repo that cannot publish.

| Format           | Limit                     | Client                                                         | What the client prints (asserted)                                                                                                                                                                                                                       | Raw replay                                                                                              |
| ---------------- | ------------------------- | -------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------- |
| PyPI             | `MULTIPART_MAX_FILE_SIZE` | `twine upload`                                                 | `HTTPError: 413 Content Too Large`                                                                                                                                                                                                                      | 413, `payloadTooLarge`                                                                                  |
| NuGet            | `MULTIPART_MAX_FILE_SIZE` | `dotnet nuget push`                                            | `error: Response status code does not indicate success: 413`                                                                                                                                                                                            | 413, `payloadTooLarge`                                                                                  |
| Helm (classic)   | `MULTIPART_MAX_FILE_SIZE` | `helm cm-push`                                                 | `Error: 413: could not properly parse response JSON: {...payloadTooLarge...}` (cm-push expects ChartMuseum's `{"error"}`, so it prints Repsy's envelope raw)                                                                                            | 413, `payloadTooLarge`                                                                                  |
| Ruby             | `RUBY_MAX_GEM_SIZE`       | `gem push`                                                     | the envelope itself (`{"msgId":"payloadTooLarge",...}`, no status)                                                                                                                                                                                      | 413, `payloadTooLarge`                                                                                  |
| Cargo            | `CARGO_MAX_CRATE_SIZE`    | `cargo publish`                                                | `the remote server responded with an error (status 413 Payload Too Large): the crate exceeds the maximum upload size`                                                                                                                                   | 413, cargo's own shape `{"errors":[{"detail":"the crate exceeds the maximum upload size"}]}` (no msgId) |
| Go               | `GO_MAX_MODULE_ZIP_SIZE`  | `curl -T` (there is no Go publisher, the panel documents curl) | `curl: (22) The requested URL returned error: 413` and the envelope                                                                                                                                                                                     | 413, `payloadTooLarge`                                                                                  |
| npm              | `NPM_MAX_PUBLISH_SIZE`    | `npm publish`                                                  | `npm error code E413` / `npm error 413 Payload Too Large - PUT ...`                                                                                                                                                                                     | 413, `payloadTooLarge`                                                                                  |
| npm (npm-family) | `NPM_MAX_PUBLISH_SIZE`    | pnpm / yarn classic / yarn berry / bun (`tests/npm-clients`)   | own wording each: pnpm `Error: ERR_PNPM_FAILED_TO_PUBLISH` (+ `413 Payload Too Large` in its error body); yarn classic `... returned a 413`; yarn berry `YN0035: ... Response Code: 413 (Payload Too Large)`; bun `413: http://<host>/<repo>/<package>` | 413, `payloadTooLarge`                                                                                  |

The envelope is `{"msgId":"payloadTooLarge","type":"ERROR","text":"The uploaded content is too large."}`, always
with `Connection: close`. The Helm OCI push and Docker send blobs, which none of these variables limit, so they
are left out. twine is not counted for retries (there is no wire recorder): a 413 is not a status it retries; npm
and every npm-family client were probed the same way -- one attempt, no retry.

`tests/api/connector-limits.spec.ts` covers the two limits of the connector itself, on the `api` runner:

- an oversized request header (`@smoke`, no overlay needed): Tomcat's default 8 KiB for the whole header block
  (a 4000-byte header is served, a 9000-byte one and 120 headers of 80 bytes are not) is a **400 with Tomcat's own
  HTML page** on both ports, never Repsy's JSON envelope, because the request never reaches Repsy;
- a **chunked** upload (`Transfer-Encoding: chunked`, no `Content-Length`; `@limits`): a gem and a Go module zip
  over the limit are 413 `payloadTooLarge` and store nothing, the same upload under the limit is accepted, so the
  limit counts the bytes that arrive and chunked is not refused wholesale (50 repetitions were stable).

**Maven is not part of the overlay**: its limits are fixed in the handlers (10 MiB `maven-metadata.xml` and POM,
64 KiB `.asc`) and a breach is a plain **400 with a msgId** (`mavenMetadataTooLarge`, `pomFileTooLarge`,
`mavenSignatureTooLarge`), not a 413 (`MavenUploadSizeLimitIT`). `tests/maven/size-limits.spec.ts` runs on the
default stack: a real `mvn deploy` of a POM over 10 MiB (exit 1, `Could not transfer artifact ...:pom:... status
code: 400`; the jar and its checksums, uploaded before the POM, stay, the POM and the metadata never do, a deploy
is not one transaction), a POM of exactly 10 MiB stored and one byte more refused, and the metadata and a POM
signature (exactly 64 KiB meets the signature check, a 422 `artifactSignatureNotVerified`, one byte more is the 400) as raw PUTs, since no signer produces a 65 KiB signature.

The metadata case is refused from its `Content-Length` **before the body is read**, so Tomcat (which swallows at most 2 MiB
of an unread body, `maxSwallowSize`) closes the connection while the client is still writing its 10 MiB and the kernel
answers the rest of the write with a reset (`write EPIPE`). `fetch` (undici) then throws `TypeError: fetch failed` /
`terminated` although the 400 has arrived: on a loaded runner 7 of 1000 sends (RPS-1608, the nightly flake). That test
therefore sends with `rawPutRefused` (`src/clients/maven-raw.ts`, on `sendReadingResponse` in `src/clients/raw-http.ts`,
`node:http`), which resolves on the response and ignores the reset that follows it; 3000 sends lost no response and
failed none. **Convention:** a spec that sends more than 2 MiB to an endpoint that refuses on the declared size uses that
helper, never `fetch`/`rawPut`; every other over-limit spec of the leg sends about 100 KB, which Tomcat swallows whole
(the POM and the `.asc` cases read the body to the limit first), so it cannot meet this. Whether the server should drain
more of the body (`server.tomcat.max-swallow-size`, a denial-of-service trade-off) is not decided here.

**npm now has a limit too** (`NPM_MAX_PUBLISH_SIZE`, `repsy.npm.max-publish-size`, default 500MB, RPS-1561), part of
this overlay and this leg like every other format (`tests/npm/size-limits.spec.ts` for the real `npm` client,
`tests/npm-clients/size-limits.spec.ts` for pnpm/yarn classic/yarn berry/bun -- see the table above). It used to
have neither: below Jackson's own 100,000,000-character string-length ceiling on the packument's base64
`_attachments` value, a publish of any size was accepted regardless of the (nonexistent) limit; above it, the
parse failed with an unrelated **500 `errorOccurred`** instead of a 413. The fix bounds that same string-length
ceiling by `maxPublishBytes`, so a body the configured limit allows never reaches Jackson's ceiling either; a body
over the limit is now a 413 `payloadTooLarge`, checked from `Content-Length` and again while the body is read (the
packument JSON plus its base64 tarball, so roughly 4/3 of the tarball's own size).

Flip checks: raising all six values to 1 MB in the overlay fails every over-limit test (six clients, two chunked
cases, plus npm and every npm-family publisher -- pnpm, yarn classic, yarn berry, bun) and keeps every under-limit
one green; running the specs on the default stack with `REPSY_E2E_OPT_IN=limits` does the same (every push
succeeds); without the opt-in every `@limits` test skips, and the nightly leg fails on a skip.

## API suite (RPS-1480)

Raw `fetch` against the two ports of a Repsy, no package client and no browser: what the HTTP edge
answers (`tests/api/`, Playwright project and runner `api`, on the `skeleton` base image;
`src/clients/edge-raw.ts` is its tiny client). Every URL comes from `REPSY_API_BASE_URL` and
`REPSY_REPO_BASE_URL`, never a literal port, so it runs on a "Parallel stacks" project unchanged.

```bash
./run.sh local up
./run.sh test --protocol api -b       # -b the first time: builds the runner image
```

What it pins, as observed on the built image:

- **Port separation** (`port-separation.spec.ts`). `/api/**` is not served on the protocol port: an
  anonymous or admin-Bearer `GET /api/users` and `POST /api/auth/login` there are `404` with the
  `unknownPath` error, and no user list or token comes back. The reverse is NOT a 404: the api port
  answers a wire-protocol path (`/v2/`, a Maven `.pom` path) with the single-page app's `index.html`
  (`200 text/html`, the deep-link fallback of `SpaController`), so "not served" there means "answered
  by the SPA": no `Docker-Distribution-Api-Version`, no `WWW-Authenticate`, no package bytes.
- **Public URLs** (`forwarded-headers.spec.ts`). `X-Forwarded-Proto`, `-Host` and `-Port` on the
  protocol port (`server.forward-headers-strategy: native`) rewrite the Docker token realm, the Cargo
  `config.json` `dl`/`api` and the PyPI simple page's links; without them the client's own URL is
  used. Tomcat trusts them from the private addresses a docker bridge connects from, so the spec skips
  itself against a `remote` target. The standard `Forwarded` header is ignored, and an
  `X-Forwarded-Host` that carries its own port loses that port unless `X-Forwarded-Port` is sent
  (neither is asserted).
  npm's `dist.tarball` and the NuGet service index are NOT covered: the e2e stacks set `REPO_BASE_URL`,
  which those two prefer to the request, so they ignore `X-Forwarded-*` here. Pinning them needs a stack
  without `REPO_BASE_URL`.
- **CSP, CORS and the security headers** (`cors-csp.spec.ts`). The single-page app (`/`, a deep route, `/index.html`) carries
  a Content-Security-Policy with `default-src 'self'`, `object-src 'none'` and `frame-ancestors 'none'`;
  `/api/**` and everything on the protocol port carry none. RPS-1514: `X-Content-Type-Options: nosniff`
  is on every response of both ports, `Referrer-Policy: strict-origin-when-cross-origin` and
  `X-Frame-Options: DENY` on every response of the panel port (`/api/**`, errors and preflights included)
  and not on the protocol port. `Strict-Transport-Security` is opt-in (`APP_HSTS_MAX_AGE`, off by
  default): the default stack never sends it, and the TLS overlay sets it so `tls-listeners.spec.ts`
  can prove it goes out on the two https listeners and on neither http one. With `APP_ALLOWED_ORIGINS`
  unset (the default; `APP_ALLOWED_ORIGINS` in the configuration reference of the docs) the panel API is same-origin
  only (RPS-1590): a preflight or a request from a foreign origin gets no CORS header (and is still served,
  no `403`), as does a request without an `Origin`; the protocol port sends no CORS header at all, for a
  preflight or a plain request. The configured half (a foreign origin refused, the allowed one reflected,
  `connect-src` naming it) is pinned by `CorsAllowedOriginsListIT` (RPS-2739; the `@cors` e2e specs and their overlay were
  removed, RPS-2738).

## Role sweep and Maven browser (RPS-1483)

Two more specs of the `api` runner (`./run.sh test --protocol api`, see "API suite"), both raw HTTP:

- **Role sweep** (`tests/api/role-sweep.spec.ts`). The operation list is not written down: `src/api/spec-ops.ts`
  reads `repsy-backend/src/main/resources/openapi/openapi-spec.yaml` (mounted read-only into the runners) with the
  existing `yaml` dependency. A USER gets 403 on exactly the operations whose 403 names `role` in
  `x-forbidden-by`: the `@RepoOperation(MANAGE)` routes and the `requireAdmin` ones (48 of 122 today). A 403
  whose `x-forbidden-by` is only `[token-scope]` (every other repo route, the repo-wide reads, the token routes,
  RPS-2444) is a refusal of a calling token that a login never gets, so those operations are in the "a USER is
  not 403" half; `OpenApiSpecConsistencyIT` derives both reasons from the handlers. Since RPS-2738 the sweep
  on placeholder names (a USER gets `403 accessDenied` before any 404 on every operation that declares 403,
  an anonymous caller gets 401 on every operation that is not `security: []`, the public ones are not 401, a USER
  is not 403 anywhere else, the floors and the known-route guards) is the Java IT `OpenApiOperationRoleSweepIT`
  (RPS-2739): it derives the same operations from the same spec and runs in every `mvn verify`. What stays here is
  what needs a real stack with data, in the `on real data` group:
  1. the same 48 on real data: one private repo per protocol, each with a seeded package, a deploy token, a key
     store, a PGP key and a second user. The USER gets 403 everywhere and every repo-scoped read operation of the
     spec, called as admin before and after (plus the run's users and repos), answers the same (`errorCode`, a
     fresh correlation id per error, is dropped from the comparison);
  2. an anonymous caller gets 401 on every operation of a seeded private repo.

  Two low observations, NOT pinned: `PUT /api/users/{id}`, `POST /api/users` and `POST /api/repos` validate the
  body before authorization (a USER with an empty body gets 400 `validationError`, not 403, which is why the sweep
  sends valid inert bodies), and an anonymous 401 has two `msgId`s (`loginRequired` on repo routes,
  `missingRequestHeader` elsewhere, so the sweep asserts the status only).

## Panel API contract specs (RPS-1483)

`tests/<protocol>/panel-api.spec.ts` runs in the protocol's own runner (`--protocol maven|npm|pypi`, so it has the
real client). Maven, npm and PyPI exist; the other protocols follow in their own PRs. Each spec publishes with the
REAL client (`maven.seedPublish`, `npm.seedPublish`, `pypi.seedPublish`, the adapters' pre-publish), calls the panel
operations of the protocol BY `operationId` (`src/api/contract-checks.ts`: the path template is read from
`openapi-spec.yaml`, so a renamed route fails instead of being skipped) and checks:

- **The schema.** `src/api/spec-contract.ts` validates a live body against the operation's response schema with `ajv`
  (`ajv/dist/2020`, strict: the spec is OpenAPI 3.1, whose schemas are JSON Schema 2020-12 as they are; `int32` and
  `int64` are registered, `ajv-formats` supplies `uuid` and `date-time`, `$ref`s of `components/schemas` and
  `components/responses` are resolved from the file). The spec declares no `required` and no `additionalProperties`,
  so `undeclaredProperties` walks the body along its schema and lists every property the schema does not declare;
  `expectContract` asserts both. Errors are validated too (`expectFailure`: status, `ErrorResponse`, `msgId`).
  `tests/api/spec-contract.spec.ts` tries the validator on bodies written out in the file (no server).
- **The facts.** Names, versions, kinds (RELEASE/SNAPSHOT, PEP 440 pre/post/dev), the POM the wire serves, the
  `<versions>` of `maven-metadata.xml`, the packument's versions and dist-tags, `npm deprecate` and `npm dist-tag add`
  results, the wheel's `Summary` and `Requires-Python`, the project page's files.
- **Paging** (`expectPagingSweep`, one list operation per protocol plus one more for npm/PyPI): `size` pages cover every
  row once with the right `page` block, a page past the end is empty, the default size is 10, `sort` orders and `desc`
  is the reverse of `asc`, `q` narrows, and `size=0`, `size=101`, `page=-1` and a `sort` the operation does not list are
  400 `validationError` naming the parameter. The rows are seeded over raw HTTP; the sort values differ only in a
  trailing number, so the order does not depend on the database collation.
- **The wire effect of a delete.** After the panel DELETE the file answers 404, the metadata (maven-metadata.xml,
  packument, project page) drops it, and a real `mvn dependency:get` / `npm install` / `pip download` fails, while the
  sibling still resolves to the bytes the client built.
- **Coverage.** Each spec names the operations it calls and a test compares them to the spec's own list under the
  protocol's path prefix (`expectCovers`), so a new route is a red test until a case exists for it.

```bash
./run.sh test --protocol maven,npm,pypi --grep "panel API"
```

**On Repsy Cloud (RPS-1481).** The spec is `REPSY_E2E_OPENAPI_SPEC` when it is set, else the checkout's (`src/api/spec-ops.ts`).
The Maven and npm specs are tagged `@cloud-skip`: they call the OS routes (no owner segment) and validate the answers against
the OS spec, so they are a contract test of the Repsy OS panel and a Cloud panel has its own. The other protocols' specs are not
tagged yet; a Cloud target that has no spec (the runner image does not carry the OS one) skips them, and a spec file that reads
the spec while it loads (`tests/api/role-sweep.spec.ts`), with the reason "openapi-spec.yaml not found ... set
REPSY_E2E_OPENAPI_SPEC". Only a Cloud target skips: on an OS target a missing spec fails the run, never a silent skip.
`skeleton/spec-path.spec.ts` proves both in inner runs.

## Panel API contract specs: Docker and Helm (RPS-1483 part B6)

`tests/docker/panel-api.spec.ts` (`--protocol docker`, real `crane`) and `tests/helm/panel-api.spec.ts` (`--protocol helm`,
real `helm push`, `helm cm-push`, `helm package`, `helm show chart`, `helm pull`) follow the section above (same helpers,
same `expectCovers`). What is specific to them:

- **Docker** calls all 12 operations of `/api/docker/images`. The facts are the client's: `crane digest` of every tag, the
  config and layer digests and sizes of the manifest, `crane config`, and the platforms of a two-arch OCI index
  (`listDockerTagManifests` returns the index row plus one row per child, named by digest). `size` of an image is the
  config plus layer bytes of every DISTINCT manifest its tags reach, and `untaggedSize` the same for the untagged ones,
  both computed from the built layout. The deletes follow AGENTS.md "Database": a manifest is one row per image and digest,
  a tag is a pointer, the manifest FILE is shared by the images of a repo and goes only when no row needs it. So deleting
  a tag leaves the shared digest pullable through the sibling tag and image; `deleteDockerUntaggedManifests` reports
  `freedManifestBytes` (the index and the arm64 child, not the manifest image B still has) and `orphanLayersScheduled`
  (the arm64 config and layer, not the blobs a tagged manifest uses); the blobs go in the background (the spec polls a
  blob HEAD); `deleteDockerImage` leaves the blobs until `deleteDockerOrphanLayers`. After every step the wire is read
  (manifest GET by tag and digest, `tags/list` (RPS-1489) after each step, blob HEAD, `crane pull`).
- **Helm** calls all 6 operations. One repo serves OCI and classic, so `web` is pushed with `helm push` and `lib` with
  `helm cm-push`, and `index.yaml` lists both with the digest, `appVersion`, `type` and `created` the panel reports. An OCI
  chart's `digest` and `size` are those of the `.tgz` `helm package` built (`helm push` sends it verbatim); a classic chart
  is REPACKAGED by `cm-push`, so its digest is that of the file the classic download serves. `getHelmChartOciTags` returns
  the tag AND the manifest digest `helm push` printed for each version, and `[]` for a classic chart. A delete drops the
  version from `index.yaml`, the classic download and the OCI manifest (tag and digest) answer 404, `helm pull` and
  `helm show chart` fail, and the sibling version pulls the bytes helm built.
- **Deleting something that is not there** is a 404 that deletes nothing (a single-tag image, a single-version chart
  stay complete). Maven had a cascade here (RPS-1573: a missing artifact of a group with one artifact deleted the group)
  and answers 404 now, for a missing artifact and for a group without artifacts.
- **Paging**: `listDockerImages`, `listDockerImageTags` and `searchHelmCharts` run `expectPagingSweep`; the version list of a
  chart is not paged.

```bash
./run.sh test --protocol docker,helm --grep "panel API"
```

## Panel API contract specs: NuGet, Cargo, Ruby and Go (RPS-1483 part B5)

`tests/{nuget,cargo,ruby,go}/panel-api.spec.ts`, each in its own runner (`--protocol nuget|cargo|ruby|go`), built
like the Maven, npm and PyPI ones (same helpers, same five kinds of check: coverage, facts, failures, paging, deletes):

```bash
./run.sh test --protocol nuget,cargo,ruby,go --grep "panel API"
```

| Protocol | Published with                                                                                                                     | Facts matched to the client                                                                                                                                                                                                                           | After the panel DELETE                                                                                                                                                     |
| -------- | ---------------------------------------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| NuGet    | `dotnet nuget push` of a nupkg with a nuspec of our own (`buildNupkg({ metadata, dependencies })`)                                 | flat-container versions, registration `listed` (flipped by a real `dotnet nuget delete`), title, tags, URLs, README, dependencies per target framework, downloads after a `dotnet restore`, `3.0.0.0` read as `3.0.0`                                 | `v3/package/<id>/index.json`, the registration and the `.nupkg` drop it (404 for the last version), `dotnet restore` fails, the sibling restores to its bytes              |
| Cargo    | `cargo publish` (the adapter's crate, and a manifest of our own with a normal and a dev dependency)                                | sparse-index versions and `yanked` (flipped by `cargo yank` and `--undo`), `cksum`, description, authors, keywords, categories, URLs, license, edition, `rust-version`, README, `deps` of each kind, downloads after a `cargo fetch`, `-` read as `_` | the sparse index and the `.crate` drop it, `cargo fetch` fails, the sibling fetches its bytes; the last version takes the crate                                            |
| Ruby     | `gem push` (the adapter's gem; gems of our own with platforms `java` and `x86_64-linux`, dependencies and `required_ruby_version`) | `/info` lines and checksums (the panel's `checksum`, the `/info` one and the digest of the `.gem` served are the same), platforms, gemspec metadata, runtime and development dependencies, `gem yank`                                                 | `/info` drops the version, `platform=java` removes that variant only, the `.gem` answers 404, `bundle install` fails, the sibling installs its bytes                       |
| Go       | `curl -T` (the adapter's `seedPublish`; a `/v2` module beside the module)                                                          | `@v/list`, `@latest`, the `go` directive of the zipped `go.mod`, the module path (query parameter `modulePath`), `checkGoSumdbSupported` (a bare 404, no credentials)                                                                                 | `@v/list` and the `.zip` drop it, `go mod download` fails, the sibling downloads its bytes, deleting the module leaves the `/v2` module; the last version takes the module |

Helpers extended for this (signatures stable): `expectPagingSweep` takes an optional `baseQuery` (Go names its module in
the query string), `buildNupkg` an optional `metadata`, and `buildGem`'s `requiredRubyVersion` (declared, never applied
before) now reaches the gemspec.

Notes: no operation of these four protocols answers a property its schema does not declare. `gem install` and `gem fetch`
are not used as the consumer (RPS-1233, RPS-1234, see `tests/ruby/publish-consume.spec.ts`), `bundle install` is. Go has no
`go get` here: `go mod download` is the adapter's consumer and the same request. The panel's package id of NuGet is the
lower-cased one in the list (the registration spells it that way too, H8) and follows the request's spelling in the details,
so the spec compares it case-insensitively.

## Remote hardening

On a `remote` target (`target.isRemote`, see `src/target.ts`), `AUTH_THROTTLE_MAX_FAILURES` cannot
be raised the way `docker-compose.stack.yml` does for `local`/`ci`, so a `@negative` scenario's
failed-auth attempts have to stay under the server's own budget (20 failures / 60s per client) or
trip it for every client behind the same address, admin login included. `@negative`-tagged scenarios
run serially on a remote target instead of in parallel (`tests/maven/publish-consume.spec.ts`'s
`test.describe.configure({ mode: target.isRemote ? 'serial' : 'parallel' })`), and each reserves a
slot from `RemoteAuthBudget` (`src/scenarios/remote-throttle.ts`) first, waiting out the window
rather than firing the request and finding out from a 429; a protocol adapter's raw-HTTP checks back
off once and retry on an actual 429 via `withBackoff429`. `@local-only`-tagged scenarios (none exist
in the catalog yet — nothing in it needs a server restart or special env) are skipped on remote.
`tests/maven/remote-throttle.spec.ts` is a small, server-free sanity check of this accounting logic,
with an injected fake clock/sleep so it runs in milliseconds instead of really waiting. The throttle
itself, with a real low limit, is proven by the "Auth-throttle leg" (RPS-1477), not by this section.

Untested by this step (no remote instance to test against): a preflight check that verifies admin
login and refuses to run if the run prefix already exists, and never touching anything global on a
real shared remote. Both are called out in the plan as later, "remote hardening" work.

**go-specific**: a remote target whose `REPSY_REPO_BASE_URL` is already `https://` needs no TLS
shim at all (`go-tls-shim.ts`'s `needsTlsShim` — credentials embed directly into that URL). A
remote target that is plain `http://` with an UNTRUSTED certificate is unsupported for go: Go has
no per-request "skip TLS verification" knob for a `GOPROXY` URL the way `curl -k`/`--insecure` does,
so there is no equivalent of `REPSY_E2E_INSECURE_REGISTRY` this protocol could honour.

## UI suite

Runs the real Angular panel (`repsy-frontend/`) in **headless Chromium** against the same built Repsy
image and stack the protocol runners use (epic RPS-1248). It is a Playwright project, `ui`, and a
runner service, `ui`, inside this harness rather than in `repsy-frontend/`: it needs the real stack,
the panel-API `Seeder` with its `e2e-<runid>-` naming and sweep, and the admin bootstrap, all of which
live here. Specs are `tests/ui/**/*.spec.ts`; the plumbing is `src/ui/`. `repsy-frontend/` keeps its
Karma unit tests.

### Running

```bash
./run.sh local up && ./run.sh test --protocol ui            # the whole UI suite, PostgreSQL stack
./run.sh test --protocol ui --grep @smoke                   # the ~1 minute subset
./run.sh local up --h2 && ./run.sh test --protocol ui --grep @smoke   # embedded-H2 stack
./run.sh test --protocol ui -b                              # after a Playwright bump or a ui.Dockerfile change
./run.sh test --protocol ui-firefox,ui-webkit               # the @smoke subset in Firefox and in WebKit
./run.sh test --protocol ui-visual                          # the screenshot comparison ("UI suite: visual regression")
REPSY_E2E_OPT_IN=throttle ./run.sh test --protocol ui       # also run an opt-in suite ("Stack overlays")
./run.sh local up --scanner && REPSY_E2E_SCANNER=1 ./run.sh test --protocol ui --grep @scanner   # the real-scanner specs
```

The host needs Docker only: Chromium lives in the `ui` runner image (`runners/ui.Dockerfile`), never
on the host. **The base URL is the API port**: the SPA is served on 8080 (`REPSY_UI_BASE_URL`, falling
back to `REPSY_API_BASE_URL`), not on the protocol port 9090, where a deep link 404s. `src/` and
`tests/` are bind-mounted like for every runner, so editing a spec or a page object needs no rebuild;
only `runners/ui.Dockerfile` or `pnpm-lock.yaml` does (`-b`), because the browser build must equal
the locked `@playwright/test` version (the image installs it from `node_modules/.bin/playwright`, so
it follows the lockfile by itself).

**`REPSY_ADMIN_PASSWORD` must be 1-72 characters**, the only rule of the panel's login form (RPS-1308:
login checks the shape of an existing password, not the complexity rule of a new one, so weak legacy
passwords can log in; the backend still refuses to boot with an `ADMIN_INITIAL_PASSWORD` that fails
the complexity rule, and one over 72 bytes). The `ui` project runs a worker-scoped preflight
(`assertAdminCredentialsUsableInUi`) that fails every test with a message saying exactly that. `e2e/.env.example` documents it next to the `REPSY_UI_*` variables.

| Variable                  | Default                                            | Effect                                                                                                                              |
| ------------------------- | -------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------- |
| `REPSY_UI_BASE_URL`       | `REPSY_API_BASE_URL`, else `http://localhost:8080` | Playwright `baseURL`                                                                                                                |
| `REPSY_FRONTEND_BASE_URL` | unset                                              | Repsy Cloud targets only: the panel's host, between `REPSY_UI_BASE_URL` and `REPSY_API_BASE_URL` in the chain ("The UI seam")       |
| `REPSY_UI_WORKERS`        | `4` (compose)                                      | Playwright `workers`; config-wide, so only the `ui` service sets it                                                                 |
| `REPSY_UI_NO_SANDBOX`     | unset                                              | `1` = `chromiumSandbox: false`, see "Chromium sandbox" below                                                                        |
| `REPSY_UI_BROWSER_GREP`   | unset                                              | regex that replaces the `@smoke\|@tls\|A11Y-13` filter of `ui-firefox` and `ui-webkit` for one run ("UI suite: Firefox and WebKit") |
| `REPSY_UI_OPT_IN`         | unset                                              | comma list of opt-in suites (also `REPSY_E2E_OPT_IN`); `optedIn('throttle')`, "Stack overlays"                                      |
| `CI`                      | unset                                              | forwarded to every runner: `forbidOnly`; the `ui` project also `retries: 1` and `trace: on-first-retry` ("CI")                      |

Where things land (all under the existing bind mounts): `test-results/` holds, per failed test, the
trace (`trace.zip`; open it with `pnpm exec playwright show-trace <path>` on the host), the failure
screenshot and, for the built-in `page`, the video (`video: retain-on-failure`), plus
`test-results/junit.xml`; `playwright-report/` is the HTML report. Outside CI the trace mode is
`retain-on-failure` (`on-first-retry` would never fire with `retries: 0`); in CI it is
`on-first-retry`.

### Chromium sandbox

The sandbox stays **on**: `playwright.config.ts` sets `chromiumSandbox: true` explicitly (Playwright's
own default is `false`), never a bare `--no-sandbox` argument. As a non-root uid, Docker's default
seccomp profile blocks the user namespaces the sandbox needs ("Chromium sandboxing failed!"), so the
`ui` service runs with `security_opt: seccomp=./runners/ui-seccomp.json`, Playwright's own profile
(the default one plus exactly those syscalls; vendored from `microsoft/playwright`
`utils/docker/seccomp_profile.json`, reformatted for prettier). `ipc: host` gives Chromium a real
`/dev/shm` (Docker's 64 MB default crashes tabs under parallel workers). On a kernel or container
runtime that forbids unprivileged user namespaces even so, set `REPSY_UI_NO_SANDBOX=1` (in `.env` or
the shell); that is the only way to turn the sandbox off. Verified locally on Linux 7.0 with
`kernel.apparmor_restrict_unprivileged_userns=1` as a non-root uid (with the shipped profile the
sandbox works; with Docker's default profile it fails; `REPSY_UI_NO_SANDBOX=1` then passes); **not**
verified on a CI-hosted runner. `.github/workflows/e2e-nightly.yml` therefore probes the sandbox on
its runner and falls back to `REPSY_UI_NO_SANDBOX=1` by itself (see "CI" below).

### UI suite: Firefox and WebKit (RPS-1651)

The `ui` project is Chromium. Two more projects run the same specs, page objects and fixtures in the other
engines, **`ui-firefox`** and **`ui-webkit`**, on the same runner image (`runners/ui.Dockerfile` installs
`chromium firefox webkit` with the locked Playwright's own CLI, so the three follow the lockfile together; the image
grew from about 1.55 GB to 2.54 GB) and the same stack. Each is a compose service of its own (`docker-compose.runners.yml`, an alias of `ui`), which is
what `run.sh test --protocol` names and what the entrypoint hands to `--project`:

```bash
./run.sh test --protocol ui-firefox,ui-webkit                   # @smoke, @tls and A11Y-13: about 26 tests each, half a minute
REPSY_UI_BROWSER_GREP=. ./run.sh test --protocol ui-firefox      # the WHOLE suite in Firefox, to see how much of it holds there
./run.sh test --protocol ui,ui-firefox,ui-webkit,ui-visual -b   # after a change to runners/ui.Dockerfile: compose builds each service under its own name
```

What they run: `grep: /@smoke|@tls|A11Y-13/` (`OTHER_BROWSERS_GREP`; A11Y-13 is the keyboard walkthrough, where the
engines' Tab handling may differ) and `grepInvert: /@chromium-only/`. A spec that needs something only Chromium has
carries `@chromium-only` as a literal tag **with a one-line reason next to it**, never a silent skip: today only the
ctrl-click spec of `a11y/rows.spec.ts` (A11Y-08), which reads the tabs from a CDP session (`new-tabs.ts`). The
`ui-*` projects have the `ui` project's `use` (`uiProject()` in `playwright.config.ts`) minus `chromiumSandbox`, so the
flake defaults, the network hygiene (`applyUiDefaults`) and the page-error guard apply unchanged; none of them uses CDP.

**What differed, and what was done about it** (live, on this stack: Firefox 26/26, WebKit 26/26 of the selected
tests, PostgreSQL stack, plain HTTP and https):

- **Clipboard.** Playwright has no `clipboard-read`/`clipboard-write` permission in Firefox and WebKit, and their
  `readText()` needs a paste prompt. `src/ui/clipboard.ts` (`allowClipboard(context)`, `copiedText(page)`) grants
  them in Chromium and reads the clipboard back; elsewhere it records what the page passed to
  `navigator.clipboard.writeText()` and returns the last value. That proves the copy button copied the right text; only
  the Chromium run proves it reached the clipboard. PKG-*-01 and TOK-01 use it.
- **Two tabs and the Web Locks refresh: a product defect, fixed (RPS-1672).** In Firefox `localStorage` is replicated
  between tabs (content processes) asynchronously: probed, 17 of 20 first reads right after another tab's Web Lock was
  released returned the OLD value (Chromium and WebKit: 0). `AuthService` re-read the session inside the refresh lock to
  adopt the pair another tab rotated, so in Firefox the second tab refreshed with a spent token (2 refresh calls, not 1),
  and the backend answered a spent token by revoking the family: both tabs logged out (RPS-1621's failure, back in one
  engine). The plain-HTTP `localStorage` lock was not affected (its settle delay covers it). This failed the Web Locks
  case of `tests/ui/auth/multi-tab.spec.ts` and TLS-04 in Firefox and was pinned with `test.fail` through
  `pinFirefoxWebLockRefresh` (`src/ui/browser-gaps.ts`); `AuthService` now backs the storage re-read up with an explicit
  `BroadcastChannel` announcement of the rotated pair (bounded, so a genuinely spent token still refreshes normally), the
  pin is gone, and both tests pass in Firefox.
- **Requests cancelled by a navigation.** PKG-*-01 goes to another page while the detail page's scan requests are still in
  flight. WebKit fires the `error` event of every XHR a navigation cancels, in the document that is going away, and the panel
  answers a status 0 with its "Connection error" toast and a `console.error`; Chromium says nothing. Firefox logs a font
  whose download was aborted (`downloadable font: download failed ... status=2152398850`). Both failed the page-error guard
  (RPS-1617) in those engines, only when a run is fast enough to lose the race (`CI=true` turns the trace off on the first
  attempt: 3 flaky tests per WebKit run). `watchPageErrors` therefore drops what the page's own `console.error` says from
  `beforeunload` on, and `GLOBALLY_IGNORED` has the aborted font: after that, two `CI=true` runs of each browser had no flaky test.
- Everything else selected passed as it was: the keyboard walkthrough (Tab order, Enter, Escape), the mocked routes,
  the row menus, the toasts and the modals behave the same in all three engines.

Not covered: the rest of the suite in Firefox and WebKit (only `@smoke`, `@tls` and A11Y-13 are held there; run the
whole suite with `REPSY_UI_BROWSER_GREP=.` to see what is left), and mobile emulation devices.

#### The panel over https (RPS-1651)

`tests/ui/tls/panel-over-https.spec.ts` (`@tls`; skipped without the TLS overlay) runs on the stack of `./run.sh local up
--tls` (README "TLS stack") in all three projects, and the nightly `tls` leg runs `@smoke|@tls` of `ui`, `ui-firefox` and
`ui-webkit` next to every client: the whole ui `@smoke` set (25 tests) also passes over https, in every engine.

- **Trust.** The runner has the leg's CA (`REPSY_E2E_TLS_CA_FILE`, `SSL_CERT_FILE`, `NODE_EXTRA_CA_CERTS`, "TLS stack"),
  which the harness's Node clients (the seeder, `loginSession`) use. A browser has its own trust store: Chromium's NSS
  database, Firefox's own, and for WebKit (GnuTLS) `SSL_CERT_FILE`. No variable feeds the first two, so the contexts of the
  `ui*` projects set `ignoreHTTPSErrors` exactly when `REPSY_E2E_TLS_CA_FILE` is set (`playwright.config.ts` for what Playwright
  creates, `src/ui/browser-trust.ts` for a context a fixture opens itself) and never on a plain-HTTP or remote run. The
  certificate itself is pinned once, with Node, in `tls-listeners.spec.ts` (chain to the CA, SANs), and TLS-02 is the control: a
  browser launched without any trust variable and without `ignoreHTTPSErrors` is refused (a WebKit that keeps `SSL_CERT_FILE`
  would trust the CA on its own, which is why the control starts its own browser).
- **TLS-01** the panel is an https origin (the API's 8443 + offset, not the plain port next to it), the document carries `Strict-Transport-Security`
  (the overlay's `APP_HSTS_MAX_AGE`), `isSecureContext`, `navigator.locks` and `navigator.clipboard` exist, the login works, and
  every request the panel makes afterwards goes to that https origin.
- **TLS-03** the install snippet copies through `navigator.clipboard` (a secure context has it) and the npmrc snippet names the
  https repo URL. **TLS-04** the two-tab refresh under a Web Lock on a real https origin (`localhost` is a secure context only by
  exception; this is the case a production https install is in): one refresh between two tabs, in all three engines (RPS-1672,
  the fixed defect above).
- RPS-1559 (the https connectors and `%2F` in a path, npm scoped packages) is fixed on main, so the leg has nothing to pin
  there: no `test.fail` for it remains on the TLS stack.

#### Reverse proxy stack (RPS-1651)

`./run.sh local up --proxy` (or `REPSY_E2E_PROXY=1`, the switch `test` also needs) is the `proxy` overlay
(`docker-compose.stack-proxy.yml`, "Stack overlays"; not combinable with `--tls`): a pinned `nginx:1.29.8-alpine` in front
of Repsy that terminates TLS and forwards to Repsy's plain 8080 and 9090 with the headers of the docs' "Running Behind a Reverse
Proxy" example (`Host $host`, `X-Forwarded-Proto/-Host/-Port/-For`). Its configuration is `proxy/default.conf.template`;
three listeners, each on the port it is published on (so `$server_port` is the public port): the panel on 8480, the repo
protocols on 9490, and a variant of the repo listener on 9491 (all plus the port offset). `proxy-init` generates a throwaway CA and
a `localhost` certificate with `openssl` (from the `eclipse-temurin:25-jre` image the TLS overlay also uses) into
`e2e/.proxy/<project>` (git-ignored), and the runners trust `ca.pem` the way a TLS stack's do (`tls_run_args`, mounted at `/tls`).
`run.sh test` points them at the proxy (`REPSY_API_BASE_URL=https://localhost:<8480+offset>`,
`REPSY_REPO_BASE_URL=https://localhost:<9490+offset>`, which is also Repsy's `REPO_BASE_URL`, the address the panel's install
snippets print), keeps Repsy's own plain URLs in `REPSY_E2E_PLAIN_*`, and gives the runners `REPSY_E2E_PROXY_HOSTPORT_URL`.
Repsy's `APP_HSTS_MAX_AGE` is set, so HSTS proves `X-Forwarded-Proto: https` was honoured.

```bash
./run.sh local up --proxy
REPSY_E2E_PROXY=1 ./run.sh test --protocol ui --grep '@smoke|@proxy'    # the ui smoke set through the proxy, plus PX-01/PX-02
REPSY_E2E_PROXY=1 ./run.sh test --protocol api --grep @proxy            # what Repsy builds from X-Forwarded-*, through a real proxy
./run.sh local down --proxy
```

- **`tests/ui/proxy/panel-behind-proxy.spec.ts`** (`@proxy`): PX-01 the panel is loaded through nginx on its https origin and every
  request it makes goes there, none to Repsy's own port; PX-02 (nine formats) the install snippet of a package's detail page and the
  text its copy button copies name the public repository URL (`REPO_BASE_URL`) and never Repsy's internal host and port.
- **`tests/api/reverse-proxy.spec.ts`** (`@proxy`): the Docker token realm, the Cargo `config.json` (`dl`, `api`) and the PyPI simple page
  links are the proxy's https URLs (each with the direct answer as the control), HSTS goes out through the proxy and not on the
  direct http port, and the third listener (RPS-1515, fixed) forwards `X-Forwarded-Host: localhost:<port>` and no
  `X-Forwarded-Port` (what `proxy_set_header X-Forwarded-Host $http_host` does) and Repsy's public URL keeps the port.
- **No subpath.** Repsy does not support serving the panel under a path such as `/repsy/`: `index.html` has `<base href="/">` and
  absolute `/assets/...` and `/api/...` URLs, and there is no context path setting (the README only offers a different host or
  port; `REPO_BASE_URL` is a full URL and may carry a path for the wire protocols, which is a different thing). So nothing is tested
  under a prefix and the proxy configuration has none; a subpath test belongs in `panel-behind-proxy.spec.ts` the day Repsy gets one.

### UI suite: the complete suite on H2 (RPS-1652)

The `h2` leg runs `@smoke` of the wire runners; the panel UI suite has its own H2 leg, **`h2-ui`**, which runs the
whole `ui` project on the embedded-H2 stack every night (`e2e-nightly.yml`, plan job `LEGS`), beside the `ui` leg on
PostgreSQL. It is a leg of its own, not a runner of `h2`, so it runs in parallel with the wire legs instead of adding
to their 90 minutes; the 45-minute budget is about seven times the 6 minutes the suite takes on a workstation.
By hand:

```bash
./run.sh local up --h2 && ./run.sh test --protocol ui        # the whole panel UI suite on H2
./run.sh local up --h2 && ./run.sh test --protocol ui --grep @smoke   # the subset
```

First full run (RPS-1652, `main` at `fc209f5f`): 1052 tests, 999 passed, 53 skipped (the opt-in `@scanner` real-scanner
specs of `security-real/`, `@tls`, `@proxy` and the `@throttle` AUTH-11: each skips without its overlay, exactly as
on PostgreSQL), 0 failed. The expected failures (`test.fail`, listed in "Known gaps") are the same on both. What to
look at when a spec fails on H2 only: an order that PostgreSQL happens to give (the list and index queries have an
explicit order since RPS-1614), a search that is case-sensitive in one database, a count taken while another
transaction is open. A failure that is not the database is a flake: give it a ticket.

**The H2 stack retires its database connections every 30 seconds** (`docker-compose.stack-h2.yml`,
`SPRING_DATASOURCE_HIKARI_MAX_LIFETIME=30000`; HikariCP's default is 30 minutes). The reason is the one thing a run
of the whole suite found on H2 (RPS-1652): H2 2.4.240 broke every insert and update of a table with a `CHECK (col IN
(...))` constraint (`repo.type`, `users.role`) once the connection that had prepared the constraint was closed, and
HikariCP closes every connection after `max-lifetime`, so the Docker image (embedded H2 by default) could not create
a repository or record a login after about 30 minutes of uptime: the second full run, 30 minutes after `up`, failed
hundreds of tests with a 500 and `Check constraint invalid ... The database has been closed`. The fix is H2 2.5.250 or
newer (`repsy-backend/pom.xml`, pinned by `H2CheckConstraintAcrossConnectionsTest`); the short lifetime keeps every H2
run, of any length, exposed to that whole class of bug.
The `upgrade-h2` leg's overlay puts the default 30 minutes back (`docker-compose.stack-upgrade.yml`): the previous
release still has the bug, and its "control" step must test the release, not trip over it. That leg also proved that H2
2.5.252 opens the database file that 2.4.240 wrote (5 passed, `--upgrade --h2`).

### UI suite: visual regression (RPS-1652)

`tests/ui/visual/visual.spec.ts` compares a screenshot of each of a small set of pages with a baseline PNG committed in
`tests/ui/__screenshots__/`. It catches what no locator sees: a moved control, a lost colour, a table that overflows.
It is deliberately small, because every baseline is a file to review when the design changes on purpose:

| Test   | Baseline                  | Page                                                                                                 |
| ------ | ------------------------- | ---------------------------------------------------------------------------------------------------- |
| VIS-01 | `login.png`               | the login form                                                                                       |
| VIS-02 | `repository-list.png`     | the repository list, three repositories of three types                                               |
| VIS-03 | `package-list.png`        | the package list of an npm repository                                                                |
| VIS-03 | `package-detail.png`      | the version detail page of that package                                                              |
| VIS-04 | `repository-settings.png` | the repository settings (top of the page)                                                            |
| VIS-05 | `security-badges.png`     | the repository list with the four kinds of security badge (stubbed, typed from the generated models) |

```bash
./run.sh test --protocol ui-visual                          # compare against the committed baselines
./run.sh test --protocol ui-visual -b --update-snapshots    # rewrite them (-b after a Playwright or ui.Dockerfile change)
```

How it stays stable:

- **Its own project and runner** (`ui-visual`, `docker-compose.runners.yml`): the `ui`, `ui-firefox` and `ui-webkit` projects
  ignore `tests/ui/visual/` (`testIgnore`), so the default `ui` run is neither slower nor able to fail on a baseline.
  Tag `@visual`. Chromium only, never retried.
- **One rendering environment.** The baselines are made and compared in the `ui` runner image (Debian, the locked
  Playwright's Chromium, the panel's own web font `Comfortaa`), at 1280x800, scale 1, light colour scheme, `en-US`, UTC,
  animations frozen. There is no per-platform suffix (`snapshotPathTemplate`): a baseline made on the host, outside the
  image, will not match. Always update through `run.sh`.
- **Masks for what changes from run to run** (`src/ui/visual.ts`, `expectVisual`): the run id in a name, dates, sizes,
  digests, the install snippet with the stack's port, the breadcrumb, the search box. A mask is painted
  magenta over the element's box, and every text under it is first replaced by one constant text, so the box is
  the same width in every run whatever the run id's letters are. The layout around a mask is still compared.
- **Tolerance.** `maxDiffPixels: 20` and colour `threshold: 0.2` in `playwright.config.ts`. The same font at the same
  size renders byte-identically in the pinned image: ten consecutive runs on the H2 stack and ten on a PostgreSQL stack
  with a freshly built runner image (other ports, other run ids), against baselines made on the H2 one, all passed at
  this tolerance, so 20 pixels only absorb a stray edge pixel of a mask. A ratio (a first try at 0.2 %, 2000 pixels) is too
  loose: it let a change of every button's corner radius (86 pixels) through. A lost icon, a moved control or a wrapped label
  is that size or more. Do not raise it to make a comparison pass: open the diff (`playwright-report/`,
  `test-results/*/*-diff.png`).
- **Data is seeded by the spec** and every page is reached through its page object, so nothing depends on what
  other specs left in the stack. The dashboard is not in the set: its totals are the whole stack's.

Updating the baselines (on purpose, after a visible change of the panel): `./run.sh test --protocol ui-visual -b
--update-snapshots` writes the PNGs into `tests/ui/__screenshots__/` (the `ui-visual` service mounts that one folder
writable, the rest of `tests/` stays read-only), then run the command again without the flag (it must pass), open every
changed PNG and commit them with the change that caused it. The PNGs are about 0.6 MB together; a new baseline needs a
reason to exist ("small, stable set" above). It runs nightly (RPS-1756) as the `ui-visual` leg of `e2e-nightly.yml`
(`LEGS` row `("ui", "", ["ui-visual"], "", 20, "", False)`, part of `suite=ui`, or alone with `protocol=ui-visual`; the
`grep` input does not apply to it). A nightly failure from a font-hinting change of a new Chromium is a reason to open
the diff and decide, not to update the baselines blindly. There is still no pull_request trigger (a PR gate is the
product owner's decision, see the header of the workflow).

### UI suite: route stubs typed from the OpenAPI models (RPS-1652)

A UI test that answers a request itself (`page.route` + `route.fulfill`) builds a body the panel parses. Untyped, a
spec change (a renamed field, a new required one) leaves the stub as it was: the test fails at run time with a screen
that shows nothing, or passes on an answer the backend no longer gives. So every stub body is a value of a model
generated from `openapi-spec.yaml` (`src/api/generated`, through the per-target seam `src/ui/stub-models.ts`), and `tsc`
breaks on the drift:

- **`fulfillJson<Model>(route, status, body, headers?)`** (`src/ui/stub-responses.ts`): the model is a type argument the
  caller must write (`fulfillJson<ErrorResponse>(route, 503, errorBody({ msgId: 'resourceBusy', text }))`): the default is
  `never`, so a call without one does not compile. `errorBody()` builds the `ErrorResponse` envelope the backend sends for
  every failure (`type: ERROR`). `fulfillText()` is for a body that is not JSON on purpose.
- **`security-stubs.ts`** builds its `RestResponse*` bodies the same way (`success<Model>`) and answers through `fulfillJson`.
- **Session stubs** (`answerSessionExpired`, `answerRefreshTokenExpired` in `src/ui/session.ts`) are the two 401 bodies
  the backend sends, in one place instead of four copies.
- **A lint rule** (`eslint.config.js`, `no-restricted-syntax`) fails `route.fulfill({ body })`, `({ json })` and `({ path })`
  in `src/ui/` and `tests/ui/`: `fulfill({ response })` (a real answer, passed on) and a status-only `fulfill({ status })`
  stay allowed. `pnpm lint` and `pnpm exec tsc --noEmit` are the checks, and the nightly's `typecheck` job runs both on every trigger
  (Playwright transpiles a spec without checking its types, so without that job a spec drift would go unseen until a test failed).

Proof that a spec change breaks the build, not the test: with `ErrorResponse.text` renamed in the generated model,
`tsc` reports the stubs that set it (RPS-1652's PR body has the command and its output). Repsy Cloud's harness replaces
`stub-models.ts` with the models of its own generated client and must export `ErrorResponse` and `ResponseType` there too.

### Fixtures (`src/ui/fixtures.ts`)

`import { test, expect } from '../../src/ui/fixtures.js'`. It extends `scenarios/fixtures.ts`'s `test`,
so `panelApi` and `seeder` (per-test run id, cleanup) work unchanged, and adds:

| Fixture                               | What it is                                                                                                                                 |
| ------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------ |
| `page` / `context`                    | Playwright's built-ins, with the flake defaults applied (below). Anonymous.                                                                |
| `adminPage`                           | the built-in `page`, already logged in as the harness admin before its first navigation. **Refuses** a test tagged `@credentials`.         |
| `adminSession`                        | the `{ username, token, refreshToken }` behind `adminPage`, one fresh API login per test                                                   |
| `seededUser`                          | a USER created by `seeder` for this test                                                                                                   |
| `userPage`                            | a second `BrowserContext`, logged in as `seededUser`. No video (Playwright only records its own default context); trace and screenshot yes |
| `openUiPage({ session?, viewport? })` | opens more contexts (a second admin, a mobile viewport); all are closed after the test, before `seeder` cleans up                          |
| `uiPreflight`                         | automatic, per worker: the admin-password check above                                                                                      |
| `pageErrors`                          | the runtime errors recorded in this test's contexts; `pageErrors.allow(/regex/, 'reason')` for ones the test provokes (RPS-1617, below)    |
| `pageErrorGuard`                      | automatic: fails the test at teardown with every recorded error nobody allowed (RPS-1617, below)                                           |

- **Session seeding.** A logged-in page gets the three `localStorage` keys the SPA reads (`username`,
  `token`, `refresh-token`) from a context init script (`seedSession` in `src/ui/session.ts`): no
  `storageState` file, because tokens are per run and the SPA's refresh flow rewrites them. The write
  is **one-shot per tab** (a `sessionStorage` flag, plus an origin check), so a reload after logout
  stays logged out and a token the SPA has refreshed is not overwritten with the stale one. Login is
  **per test, never per worker**: refresh tokens are single-use with family revocation on reuse, so a
  token pair shared by a worker's tests is revoked the moment the first of them refreshes it.
- **Admin guard.** The harness admin is what the stack and every later test logs in with. Tests that
  change a password or username, or delete an account, are tagged `@credentials` and use `userPage`;
  `adminPage` throws for them. Page-object methods that change credentials must also call
  `assertNotAdmin(username)` / `assertPageNotAdmin(page)` (`session.ts`) before acting.
- **Flake defaults** (`src/ui/defaults.ts`, applied to every context): `reducedMotion: 'reduce'`
  (the app itself ignores it) plus an injected stylesheet that sets animation-duration to `1ms` and
  transitions to `0s` (`1ms`, not `animation: none`: Angular's `animate.enter`/`animate.leave` wait for
  `animationend`); and an **allow-list** for network access: any http(s) request whose origin is not
  the UI, API or repo base URL is aborted, so runs are offline-safe. The panel itself asks for no such host (RPS-1402:
  `tests/ui/no-third-party-requests.spec.ts` records the `request` event, which fires for an aborted request too, and expects none). A test's own `page.route()` mock still wins over it. **Host network changes (RPS-1303):** the `ui` runner shares the host's network namespace, and Chromium
  fails every in-flight request with `net::ERR_NETWORK_CHANGED` when that namespace changes (any other
  container starting or stopping on the host adds a veth link, a wifi interface refreshes its IPv6
  lifetimes). The SPA bundle (`main-*.js`, `polyfills-*.js`, chunks) is lost with it, the panel never
  boots, and the test times out on `pkg-toolbar`, `settings-page` or `user-title` of a blank page.
  `serveReadsFromNode` (`defaults.ts`) therefore has Playwright's own HTTP client (Node, unaffected by
  the host's interfaces) fetch the panel's scripts, styles and API GETs and hand them to the page;
  navigations, writes, images and fonts stay with Chromium, and a failing Node fetch falls back to it.
  `harness.spec.ts` proves the wiring (Chromium cannot be made to report the real error).
- **Guards redirect to `/`, not `/login`.** `AuthGuard` sends an anonymous visitor of a protected route
  to `/?returnUrl=<the route>`, and `/` renders the login form _in place_ (`AuthRedirectComponent`
  follows the session: the login form, then the dashboard as soon as a login stores one), so the path
  stays `/`. A login there returns the visitor to the remembered route (only an in-app path is followed,
  never `https://...` or `//host`), or to the dashboard. Only logout and a direct visit navigate to
  `/login`. Assert the login form is visible, not a `/login` URL, for a guard redirect, and read
  `returnUrl` with a `toHaveURL((url) => ...)` predicate.
- **Timing facts a test must respect.** A routed view renders after its own requests answer: never
  assert "navigation finished", wait for the element or response that drives the view
  (`Shell.waitForView`, `expect(...).toBeVisible()`); there are no fixed sleeps
  (`eslint-plugin-playwright` errors on `waitForTimeout`). A success toast lives 3 s, an error toast 7 s
  (held while hovered or focused, RPS-1266) and at most 3 are kept: assert a toast right after the action. (`PanelLayoutComponent` used to hide the outlet for a fixed
  500 ms and the header "Profile" link used to be a full reload, RPS-1264; both are fixed, PRO-04
  proves the link with `src/ui/document-marker.ts`.)
- **Opt-in suites** (`@throttle`, `@scanner`, ...) skip themselves with
  `test.skip(!optedIn('throttle'), 'set REPSY_UI_OPT_IN=throttle')`, never through a `grepInvert` in
  the config.
- **Isolation.** Tests are `fullyParallel`, use their own `e2e-<runid>...` names, and never touch
  `admin` or the 9 default repos. Entities the **UI** creates are named with `seeder.reserveRepoName(type)`
  / `seeder.reserveUsername()` (the next unique name from the same counters `createRepo`/`createUser`
  use, nothing created) and then tracked with `seeder.adoptRepo(name)` / `adoptUser(id)` /
  `await adoptUserByUsername(name)` so `cleanup()` deletes them; a user renamed later is tracked by id,
  and the new name must also come from `reserveUsername()` so it keeps the `e2e-` prefix `sweep.ts`
  finds. Global counts (dashboard cards) are asserted against a same-moment API read. A page that lists
  the WHOLE instance (`/users`, `/repositories`, `/security`, the dashboard) is shared with every
  parallel test: a list that reloads without the search (after a delete or a refresh) is newest first
  and may not hold this test's rows on page 1 any more, so search for `seeder.runId` again before
  asserting a row, and stub the scan list of `/security` (RPS-1303).

#### Runtime errors fail the test (RPS-1617)

Every browser context of the UI suite (the built-in `page`, `adminPage`, `userPage`, every `openUiPage`) is
watched by `watchPageErrors` (`src/ui/page-errors.ts`), and the automatic `pageErrorGuard` fails the test
at teardown with the list of what was recorded and not allowed. Recorded: an uncaught exception or unhandled
rejection (`weberror`), every `console.error`, and every `securitypolicyviolation` (re-logged by an init
script as `[csp-violation] ...`, next to Chromium's own "Refused to ..." line). This is what makes a
component that throws but still renders red; the panel's `AppGlobalErrorHandler` logs again for that reason
(one string: message, stack and route, no user data). The guard is torn down BEFORE `seeder` cleans up, so
the 404s of a page that is still loading when its repository is deleted are not counted.

- **Ignored everywhere:** Chromium's `Failed to load resource ...` line for a failed request (the specs assert
  those outcomes themselves). Nothing else is muted globally, and `pageerror` is never ignored.
- **The panel logs every error toast** with `console.error(message)` (`ToastService`), so a spec that
  provokes one (a stubbed 500, a wrong password, a duplicate name) allows exactly that message:
  `test.use({ allowedPageErrors: errorToasts('why', 'Toast text', ...) })` for a `describe`
  (`allowLists()` joins several lists; it is an object, not an array, because Playwright reads a two-element
  array in `test.use` as a `[value, options]` tuple), or `pageErrors.allowToast('Toast text', 'why')` /
  `pageErrors.allow(/regex/, 'why')` inside one test. **A reason is mandatory**: a ticket key while the
  bug is open, or the sentence that says why it is by design. An error toast in a test that does not allow
  it fails that test, which is how an unexpected failing request shows up.
- **A test that pins a bug with `test.fail()`** is checked too: a page error there would count as its
  expected failure, so such a spec must not raise errors it has not allowed.
- **The proof** is `harness.spec.ts`: three `test.fail()` cases (an uncaught exception, a `console.error` on an
  `openUiPage`, a CSP violation) that wait for the event with their own listener, so a broken recorder cannot
  satisfy them by timing out. Flip check: removing the `watchPageErrors` calls in `fixtures.ts` turns all
  three red ("Expected to fail, but passed").
- **NET-01** keeps recording the requests and the misserved fonts, styles and scripts; its CSP part is the
  global guard now.
- The module names no URL or route, so a UI project for another target (Repsy Cloud) reuses it as it is.

### Page objects (`src/ui/pages/`)

Selectors are `data-testid` first (see "UI test ids" at the end of this file), `getByRole`/label
second, never CSS classes or visible text alone: every list renders a desktop grid and a mobile card
list at once, and strict mode counts hidden matches too.

| File            | Exports                                                                                                                                                                                                                        |
| --------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `base.ts`       | `UiPage` (`page`, `tid()`, abstract `goto()`)                                                                                                                                                                                  |
| `components.ts` | `Toasts` (`success()/error()/expectSuccess()/expectError()`), `DangerModal`, `Pagination`, `EmptyList`, `Spinner`, `DesktopList(page, 'repo')` (desktop container, `row(key)`, `rows()`, `inRow(key, id)`, `openRowMenu(key)`) |
| `shell.ts`      | `Shell` (`sidebar`, `mobileSidebar`, `header`, `toasts`, `dangerModal`, `openAvatarMenu()`, `logoutViaSidebar()`, `logoutViaHeader()`, `waitForView()`)                                                                        |
| `login.ts`      | `LoginPage` (`goto()`, `login(u, p)`, `error(field, validator)`)                                                                                                                                                               |
| `dashboard.ts`  | `DashboardPage` (welcome card only; RPS-1252 extends it)                                                                                                                                                                       |

**Shared files.** `playwright.config.ts`, `docker-compose.runners.yml`, `runners/ui.*`, `run.sh`,
`.env.example`, `src/ui/{fixtures,session,defaults}.ts` and `src/ui/pages/{base,components,shell,login}.ts`
belong to RPS-1250; a later story does not edit them. Need another fixture? Create
`src/ui/<area>-fixtures.ts` with `export const test = uiTest.extend<...>({...})` on top of
`src/ui/fixtures.ts` and import that in your specs. Need a shell or component helper that is missing?
Compose it inside your own page object (or a subclass) and list it in the PR description so the owner
can promote it. Need another viewport? `test.use({ viewport: { width: 390, height: 844 } })` in the
spec, or `openUiPage({ viewport })`; never a new Playwright project. Every later story replaces only its
own stub below, so the unchanged heading lines keep git's hunks apart; the Layout tree is not edited.

### Auth, guards and session (RPS-1251)

`tests/ui/auth/{login,guards,session,multi-tab,session-write,access-token-fragment,revocation}.spec.ts` (AUTH-01..17). Run them with
`./run.sh test --protocol ui --grep AUTH-`. UI login is typed ONLY in these specs; every other UI suite
logs in through the API fixtures. No test changes the admin or its password: the admin only types its
own credentials (AUTH-01), and negative logins use a seeded user or a name that does not exist.
`src/ui/pages/login-validation.ts` (composed on `LoginPage`) holds the validation helpers and the
visible message texts; `tests/ui/auth/stored-session.ts` reads the three `localStorage` keys.

| Spec      | Scenarios | What is pinned                                                                                                                                                                                                                                                                                                                         |
| --------- | --------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `login`   | 01-04, 11 | valid login and its 3 storage keys; 401 toast `Username or password is incorrect.` (wrong password and unknown user alike); every client-side rule with its message; the eye toggle; throttle (opt-in)                                                                                                                                 |
| `guards`  | 05-07     | anonymous visit of `/repositories`, `/users`, `/security`, `/profile`, `/<repo>` shows the login form at `/` (with `returnUrl`) and a login returns to that page without a reload; unsafe `returnUrl`s are ignored; `/login` bounces a logged-in user; a USER is sent to `/` from `/users` and `/security`                             |
| `session` | 08-10, 12 | expired access token is refreshed transparently; a tampered one logs out with a toast, no refresh; a refused refresh token logs out; sidebar and header logout clear the session; a USER on a MANAGE route gets 403 `accessDenied` and stays signed in (AUTH-12, RPS-1284), a tampered token still 401 `accessNotAllowed` and a logout |

Things a later author must know:

- **The 401 of the expired-token AUTH-08 test and of AUTH-09 is stubbed, everything after it is real.**
  An access token lives 30 minutes (not configurable) and only an _expired_ one is answered
  `sessionExpired`, the one answer that makes `RefreshTokenInterceptor` refresh once and retry once.
  Every other 401 logs out at once with a toast, no refresh (RPS-1279): a token with a bad signature is
  answered `accessNotAllowed`, so the tampered-token AUTH-08 test needs no stub. The rule per `msgId` is
  documented on `RefreshTokenInterceptor`. `expireAccessToken()` (`src/ui/session.ts`) answers calls
  carrying one given token with that 401 (never the `/api/auth/` calls; optionally only some methods, only
  the first n calls); the refresh, the rotation and the logout run on the real backend.
  A permission failure is NOT a 401 (RPS-1284): a signed-in USER on any route that needs MANAGE (usage,
  settings, description, rename, deploy tokens, key stores, deletes) is answered `403 accessDenied`, which
  `RefreshTokenInterceptor` never touches; AUTH-12 pins that the session stays and DASH-04 that the
  dashboard makes no per-repository usage call any more (RPS-1268: the list item carries the disk usage), so a USER's dashboard has nothing to refuse and raises no toast.
  The AUTH-09 cases: a refresh token that is garbage, one that was already used (single use), and a
  stubbed `refreshTokenExpired` answer.
- **The SPA reads `localStorage` at boot and adopts what another tab of the same browser stores**
  (`AuthService`, the `storage` event, RPS-1621), and `seedSession()` writes once per tab: to change a
  token under a page, change the storage and `reload()` (the change survives it), and expect every OTHER
  page of the same context to adopt it too. Two tokens minted in the same second
  are byte-identical, so compare a refreshed access token with a value the test wrote, not with the old one.
- **The password eye button is a bundled remixicon glyph** (RPS-1402), so it has a box and a real click
  works: `LoginValidation.togglePasswordVisibility()` clicks it (RPS-1617: it used to dispatch the event).
- **Inline validation messages appear on blur** (`touched`), one at a time, in the order required,
  pattern, minlength, maxlength; `LoginValidation.enter()` types and blurs. The texts are the shared credential
  sentences of `src/ui/credential-messages.ts` (RPS-1265: one wording for a username, a password and a
  description on every form); the login password has only `required` and `maxlength` (72) messages (RPS-1308: the complexity rule
  is for a password that is set, so a weak password is submitted and a wrong one is the server's 401 toast,
  see AUTH-03). An account whose password breaks the creation rule cannot be seeded (creation enforces the
  rule), so that it can log in is proved by `AuthControllerIT`, not here.
- **AUTH-11 (`@throttle`) is skipped by default.** It needs a stack whose `AUTH_THROTTLE_MAX_FAILURES` is
  below 30 (the harness stack raises it to 100000, see `docker-compose.stack.yml`) and, once it trips,
  the client stays refused for the window (`AUTH_THROTTLE_WINDOW_SECONDS`). It runs in the nightly's
  `throttle` leg on the throttle overlay (RPS-1477): `./run.sh local up --throttle`, then
  `REPSY_E2E_THROTTLE=1 ./run.sh test --protocol ui --grep AUTH-11` ("Auth-throttle leg"; `REPSY_E2E_OPT_IN=throttle`
  or the older `REPSY_UI_OPT_IN=throttle` opts in as well). It locks the docker gateway's bucket, admin
  included, for the window, so wait it out before anything else logs in.
- **Known product bugs are `test.fail(true, ...)`**, written for the intended behaviour so the test
  turns red (and tells you to remove the line) when the bug is fixed. None is pinned in the auth specs
  any more: RPS-1278 (a login from the in-place form at `/` left the user on the form until a reload)
  and RPS-1279 (a tampered access token was never refreshed or logged out) are fixed.

#### Two tabs, a write with an expired token, and the `#access_token` fragment (RPS-1621)

`tests/ui/auth/multi-tab.spec.ts` (AUTH-13), `session-write.spec.ts` (AUTH-14) and
`access-token-fragment.spec.ts` (AUTH-15). `./run.sh test --protocol ui --grep "AUTH-1[345]"`.

| Test                                  | What is pinned                                                                                                                                                                                                                                                          |
| ------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| AUTH-13 adopts the pair               | tab A refreshes (real refresh, the token rotates), tab B still had the old pair and the backend now calls its access token expired: B uses the new pair with NO refresh call, nobody is logged out (it used to spend the spent refresh token: family revoked, both out) |
| AUTH-13 expire together (x2)          | both tabs boot with the same expired token and refresh answers held back 500 ms: ONE refresh between them, the other tab adopts it; once with Web Locks and once without (`withoutWebLocks()`)                                                                          |
| AUTH-13 logout / login in one tab     | a logout in tab A puts tab B on `/login?returnUrl=<its page>` with an empty session; a login in tab A signs in tab B's form at `/` live                                                                                                                                 |
| AUTH-14 write retried once            | the create-repository `POST /api/repos` is refused `sessionExpired` once: 1 refresh, 2 POSTs, the repository exists ONCE, no toast                                                                                                                                      |
| AUTH-14 refresh fails / retry refused | no further POST (1, respectively 2 in total), the repository does not exist, toast `Session expired...` / `Session invalid...`, `/login?returnUrl=/repositories`, empty session, no modal left open                                                                     |
| AUTH-15 `#access_token` fragment (x2) | it leaves an existing session untouched and does not sign a visitor in or write anything (the SPA's old `access-token.initializer` stored the fragment's token over the session; removed, this backend never produces such a fragment)                                  |

- **Two tabs = two pages of ONE context.** They share `localStorage`; a second context does not. Open BOTH
  pages before anything rotates (`openTwoTabs()`): `seedSession()` seeds every new tab once with the
  ORIGINAL tokens, which would overwrite a pair the first tab has refreshed. A test that sets a stale
  access token in tab A (the AUTH-08 trick) is heard by tab B through the storage event; that is fine, as B
  makes no call in between.
- **Web Locks are there on `localhost`, not on a plain-HTTP host.** `navigator.locks` needs a secure
  context, and the suite's stack is on `localhost`; a self-hosted install served over HTTP has none, and
  `AuthService` then locks with a `localStorage` entry (`repsy-refresh-lock`). Both paths are run
  (`withoutWebLocks(context)` removes `navigator.locks` before the SPA boots), and the second one is what
  fails without the storage lock (2 refresh calls instead of 1). The rotated pair is polled for in
  storage: the dashboard's welcome card renders before its data (and so before the refresh answer) is in.
- **A write is a write on the wire, whatever the page.** The interceptor treats every method alike; the one
  the suite drives is the create-repository POST, and the Karma spec of `RefreshTokenInterceptor` replays
  POST, PUT, PATCH and DELETE with their body. Since RPS-1621 a session that ends under the user goes to
  `/login?returnUrl=<the page it was on>` (nothing to remember on `/` or `/login`), so a new login returns
  there.
- **Repsy Cloud** had its own `auth.service`/interceptor and, until RPS-1535, stateless refresh tokens, so the
  two-tab race did not exist there; the specs run against it unchanged and must stay green. RPS-1535 has
  since landed a refresh-token registry on Cloud too (family-reuse revocation, a 24h session cap and
  revoke-on-credential-change, repsy-mono#1571/#1572), so this note wants re-checking against Cloud's own
  e2e suite rather than assumed still true. Its `#access_token` initializer is the same leftover (its OAuth
  uses `postMessage`).

#### A second open session, and logout (RPS-1622)

`tests/ui/auth/revocation.spec.ts` (AUTH-16, AUTH-17). `./run.sh test --protocol ui --grep RPS-1622`.

AUTH-16 (G04) is the second-tab side of what `session.spec.ts`'s AUTH-09 already pins from a stubbed
answer: a SECOND, independent login of the same user (or, for the admin-driven triggers, a second seeded
admin) stays open in page A while page B (its own context) makes the credential-ending change; page A is
then reloaded, with no `expireAccessToken` stub, because the 401 is real from the moment the change
commits, not only once the access token's 30-minute lifetime is up.

| Trigger (page B)                      | What page A sees on its next request                                                                                                                                                                                                                                                        |
| ------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| own password change (`ProfilePage`)   | 401 `sessionExpired` -> a real, refused refresh (`refreshTokenExpired`) -> logout, toast "Session expired, please log in again.", `/login`                                                                                                                                                  |
| admin password reset (`UsersPage`)    | same as above                                                                                                                                                                                                                                                                               |
| admin deletes the user (`UsersPage`)  | 401 `unAuthorized` (the row is gone): the interceptor logs out AT ONCE, no refresh attempt, toast "Session invalid, please log in again." (`RefreshTokenInterceptor`'s "every other 401")                                                                                                   |
| admin demotes the user, SAME username | nothing: `UserTxService.updateUserDetails` only bumps `token_version` inside its username-changed branch, so a role-only change leaves the token valid (AUTH-12); page A stays signed in, and only loses access to admin-only pages (`adminGuard` re-reads the profile on every navigation) |

The demotion row is deliberate, not a gap: this file pins it instead of the "session dies" premise a
first reading of the ticket suggests, and says why next to the test.

AUTH-17 (G06) is `POST /api/auth/logout` (`AuthController`, `RefreshTokenService.revoke`), added by this
ticket because nothing server-side answered "log out" before it: a refresh token copied out of
`localStorage` before a click on Logout kept exchanging for new pairs indefinitely. `AuthService.logOut()`
now calls it (fire-and-forget: a client-side logout must not be able to fail or hang on the network) with
the refresh token it is about to discard, and the spec proves both the wire call (`msgId: "loggedOut"`)
and the outcome (the copied token answers `refreshTokenExpired` afterwards, the same as an already-used
one).

### Repositories and dashboard (RPS-1252)

The dashboard (`/`), the repository list (`/repositories`) and the create-repository modal, which both
pages open. Files: `src/ui/pages/{dashboard,repositories,repo-create-modal}.ts`, `src/ui/repo-types.ts`
(the nine-row type table; a new protocol needs one row) and `tests/ui/{dashboard,repositories}/*.spec.ts`.
`./run.sh test --protocol ui --grep "DASH-|REPO-"` runs it; the P0 cases (DASH-01, REPO-01 for maven,
npm and docker, REPO-06, REPO-10) are also `@smoke`.

| Spec                           | Scenarios                                                                                                                                                                                            |
| ------------------------------ | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `dashboard/dashboard.spec.ts`  | DASH-01 cards and counts against the API, DASH-02 Recent Activity, DASH-03 count row -> filtered list, DASH-04 USER                                                                                  |
| `repositories/create.spec.ts`  | REPO-01 (one case per row of `UI_REPO_TYPES`, plus public+description, default type, from the dashboard, Cancel sends no request and Enter creates once), REPO-02 validation, REPO-03 duplicate name |
| `repositories/list.spec.ts`    | REPO-04 search, type selector and refresh, REPO-05 pagination, REPO-08 empty state, REPO-09 USER                                                                                                     |
| `repositories/delete.spec.ts`  | REPO-06 delete, REPO-07 cancel                                                                                                                                                                       |
| `repositories/routing.spec.ts` | REPO-10 `/<unknown>` and a several-segment unknown path are the 404 page (inside the layout, at `/not-found`), `/<repo>` opens the repository                                                        |

Things a test here relies on, which a change to the page can break:

- **The list is ONE server-side request (RPS-1268).** `GET /api/repos?type=&q=&page=&size=10&sort=createdAt,desc`
  answers with the page of rows and its page count; type filter, search and pagination all go to the server
  (the SPA used to fire nine `getInfo` calls and filter client-side). The spinner shows for a first load, a
  type change and a refresh; a search or a page change keeps the rows until the answer is in. Typing waits
  for a 250 ms pause before the request goes out, and a newer request cancels the running one (`switchMap`).
  So `RepositoriesPage.afterListResponse(action, {type?, q?, page?})` (used by `goto`, `search`,
  `selectType`, `refresh`, `goToPage`, `confirmDelete`) waits for the ONE list answer that matches the query
  its action must send (a `search` only resolves for a request asking for `page=0`), then `settle()`s (two
  animation frames, so a negative assertion does not run on the view before the answer). After the rows are in
  the page calls `GET /api/repos/security-summary?repoNames=` once, with the names of the page only.
  The dashboard makes one `GET /api/repos/counts` and one `GET /api/repos?size=6` for every role, and no
  per-repository usage call (`DashboardPage.trackRepoRequests()` records them).
- **Other tests' repositories are in the same list.** The list holds the nine defaults and everything the
  parallel workers created, ten per page, newest first. A test narrows the list with a string only its own
  repositories contain (`e2e-<runid>-`, `seeder.runId`) before it looks at rows, and asserts an unfiltered
  list by size only. Dashboard counts are compared with `panelApi.repoCounts()` reads taken before AND after
  the page loaded, retried until nothing moved (for an admin and, since RPS-1284, for a USER too); Recent Activity (the six newest repositories) is reloaded
  until the seeded repository is in it.
- **UI-created repositories** are named with `seeder.reserveRepoName(type)` and adopted with
  `seeder.adoptRepo(name)` BEFORE the submit, so a failure half way still deletes them.
- **The visibility toggle** is toggled by clicking its label text: the `toggle-input` checkbox is `sr-only`
  under a covering span, so Playwright refuses to click it (read `isChecked()` from it, though).
- **The description textarea has a counter and no `maxlength` attribute** (RPS-1265): text past 500
  characters is kept, the "n/500" counter and the maxlength message show, and Create is disabled. Type it
  with `pressSequentially` to prove a real keyboard is not cut. (The search box and page index after a refresh or a new search were
  pinned to RPS-1283 and are fixed; a superseded load, RPS-1293, is now a newer search cancelling a held
  one (`switchMap`), covered by a route that holds the first search's answer. A USER's Recent Activity was
  pinned to RPS-1276 until that fix; the row now shows, so DASH-04 asserts it plainly. A USER used to see a
  card of nine zeros, because the counts were an admin-only call (RPS-1284): `GET /api/repos/counts` is
  open to every role, and DASH-04 asserts the USER sees the API's real counts and that no per-repository
  usage call is made.)

### Users and profile (RPS-1253)

Specs: `tests/ui/users/{users-create,users-edit-delete,users-reset-password,users-list,users-self}.spec.ts` and
`tests/ui/profile/profile.spec.ts`. Page objects: `src/ui/pages/{users,profile,one-time-secret-modal}.ts`
(`UsersPage` with its `UserCreateModal`/`UserEditModal`, `ProfilePage`, `OneTimeSecretModal` for the
"shown once" reset-password modal, parameterised by ids so a token modal can reuse it). Fixtures on top
of the foundation: `src/ui/users-fixtures.ts` (`usersPage`, and `trackUiUser(name)`, which registers a
user the UI is about to create so a failing test still cleans it up).

| Scenario | Where                                                                                                                                                                                                                                                                                                              |
| -------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| USR-01   | create a USER and an Admin, log in as each from a fresh context (an Admin sees Users, a USER does not), cancel resets the form                                                                                                                                                                                     |
| USR-02   | one test per validator of the create form, the message texts, a valid form, a duplicate username                                                                                                                                                                                                                   |
| USR-03   | rename, promote, demote next to another admin, no last-admin warning while another admin exists, edit validation, taken name, cancel                                                                                                                                                                               |
| USR-04   | reset password: one-time modal, the new password logs in, the old one is refused, cancel resets nothing                                                                                                                                                                                                            |
| USR-05   | delete (cancel, then confirm), delete next to another admin, a lone admin in the view is still deletable                                                                                                                                                                                                           |
| USR-06   | 11 users: search (incl. case-insensitive, no match with its `No user matches` message), pagination both ways, refresh                                                                                                                                                                                              |
| USR-07   | RPS-1622 (G05): a SEEDED admin acting on their OWN row (a second seeded admin present, so "last admin" never fires): no special warning, reset own password ends their own session on the next request, demote self keeps them signed in but 403s the list refresh it triggers, delete self ends their own session |
| PRO-01   | change password: mismatch, cancel, confirm, re-login with the new one, the old one refused; field validation                                                                                                                                                                                                       |
| PRO-02   | change username: reload as the new name, same account, repo protocol URL and repo page still work; validation; taken name                                                                                                                                                                                          |
| PRO-03   | delete account: cancel, confirm, logged out, login refused                                                                                                                                                                                                                                                         |
| PRO-04   | the header Profile link is a router link: no document load from the dashboard, the repository list or a repository page, menu closes                                                                                                                                                                               |

Rules these specs follow (and a later spec on these pages should too):

- **Credentials.** `profile.spec.ts` tests change or delete the account they are logged in as: they use
  `userPage` (a seeded USER) and are tagged `@credentials`, and `ProfilePage.submit*`/`requestAccountDeletion`
  refuse the harness admin. USR-04/05 act as the admin on SEEDED users (`adminPage`, not tagged: the
  admin's own credentials are untouched); `UsersPage.clickDelete`/`clickResetPassword` refuse the admin's row.
  The suite never edits, demotes or deletes the harness admin. Names a test creates or renames to come from
  `seeder.reserveUsername()`, so the `e2e-` prefix survives and sweep finds them; a renamed user is
  cleaned up by id. USR-07 (`users-self.spec.ts`) is neither of those: it is a SEEDED admin acting on
  their OWN row, in its OWN context (`openUiPage`, never `adminPage`/`usersPage`, which are the harness
  admin) - `assertNotAdmin` only refuses `env.adminUsername`, so it does not stand in the way of a seeded
  admin resetting, demoting or deleting themselves, which is exactly the gap the file closes.
- **Last admin.** The panel decides "last admin" from the server's admin count (`GET /api/users/admin-count`,
  RPS-1246), not from the page it shows, and the server guards the real one, which the backend ITs cover.
  A shared stack always has the harness admin, so the real last-admin state is unreachable here (the
  component spec covers the panel's branch). What is reachable: search for a seeded admin's exact username,
  and the view holds a single admin that must still be editable and deletable, which two tests assert.
  `UsersPage.goto` waits for the admin-count response. Two admins in one view (search for `seeder.runId`,
  which is in both names) is the "not the last" case.
- **Search first.** The list is server-paged (10, newest first) and server-searched (case-insensitive
  substring), and other tests add users, so every list view is a search for a username or for
  `seeder.runId`, which is in exactly the names this test seeded (with 10 or more users, `-user-1` also
  matches `-user-10`: search the run id, not a name). After an edit or a delete the panel reloads without
  the search (and empties the box), so a test that checks a row afterwards searches for it again.
- **Toggle.** Click the `toggle` label (`UserCreateModal.roleToggle`), assert on `toggle-input`
  (`roleSwitch`): a click on the sr-only input is intercepted by the slider.
- **Eye buttons** (show/hide password) are bundled remixicon glyphs (RPS-1402), so a real `click()` works
  (`ProfilePage.toggleVisibility`; RPS-1617 dropped the `dispatchEvent('click')`).
- **Timing.** The username change ends in `location.reload()` in the tick that raises its toast, so that
  toast is not observable: assert the reload (`ProfilePage.changeUsername`) and the outcome.
- **Known bugs, pinned with `test.fail`**: none left in the users suite. The mojibake `â€¢` of the create-user
  messages (RPS-1261) and the page-scoped last-admin check (RPS-1246) are fixed and asserted unpinned. The spec text
  of a `test.fail` states the key.

### Access tokens and /cli/auth (RPS-2004)

Specs: `tests/ui/profile/access-tokens.spec.ts` (PAT-01..PAT-08) and `tests/ui/profile/cli-auth.spec.ts`
(PAT-10..PAT-17) and `tests/ui/profile/cli-callback.spec.ts` (PAT-18..PAT-36, RPS-2039). Page objects: `src/ui/pages/access-tokens.ts` (`AccessTokensPage`, `SettingsPage`, `CliAuthPage`, the
create form and modals; `AccessTokenInfoModal` is a `SecretModal`, the part of `OneTimeSecretModal` that every
"shown once" modal shares). Fixtures: `src/ui/access-token-fixtures.ts` (`tokenUser`, `tokenPage`, `tokenApi`).
The API helper is `src/ui/access-token-api.ts` (plain `fetch`, like `RepoSettingsReadback`).

| Scenario | Where                                                                                                                                                        |
| -------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| PAT-01   | create with a name, scopes and an expiry: the secret is shown once (masked, reveal, copy), the row, persisted as asked, gone after a reload                  |
| PAT-02   | form validation: empty and 81-character name, no scope, an expiry past a year; the scopes on offer are the ones the account can use                          |
| PAT-03   | revoke one behind a confirmation: cancel keeps it, confirm removes only it                                                                                   |
| PAT-04   | revoke all with several tokens: the count in the report, the list empty                                                                                      |
| PAT-05   | 50 tokens that have not expired: create is disabled with the reason; revoking one frees it                                                                   |
| PAT-06   | the created token answers `GET /api/profile/access-tokens/current` with its owner and scopes; after the revoke in the UI the same call is 401                |
| PAT-07   | `@cloud-skip`: the password warning appears only while live tokens exist and links to them                                                                   |
| PAT-08   | `@cloud-skip`: Settings in the avatar menu, its title and navigation, no token section on the profile page                                                   |
| PAT-10   | `/cli/auth` signed out: sign-in, then the authorize screen opens with the same scopes (the END state only: OS keeps a return URL, Cloud a hand-over)         |
| PAT-11   | unknown scopes and `scan:read` are dropped; none left means the three repository scopes                                                                      |
| PAT-12   | opening (and reloading) creates nothing; Authorize shows one temporary `rct-` token once, it works, it is not in the token list                              |
| PAT-13   | a name or markup in the link is ignored (the token name is not asked for), never an element                                                                  |
| PAT-14   | the screen says "24 hours" and the server's expiry of the token agrees                                                                                       |
| PAT-15   | at 50 personal tokens Authorize still works and the list is unchanged                                                                                        |
| PAT-16   | `@cloud-skip`: `X-Frame-Options: DENY` and CSP `frame-ancestors 'none'` on the page                                                                          |
| PAT-17   | `@cloud-skip`: the link to create a long-lived token goes to the Settings page                                                                               |
| PAT-18   | `/cli/auth` with a loopback `redirect_uri`: the authorize screen (account, scopes in words, 24 hours, no form); opening and reloading create nothing         |
| PAT-19   | Authorize creates a temporary token and POSTs `token` and `state` (form body) to the listener; no secret in any URL or `Referer`; the tab keeps no secret    |
| PAT-20   | a `state` with characters that need escaping comes back byte for byte                                                                                        |
| PAT-21   | Decline: no token, nothing sent                                                                                                                              |
| PAT-22   | refused `redirect_uri` (public host, `127.0.0.1.evil.test`, user info, `localhost`, https, no port, `127.1`, decimal IPv4, fragment): no token, nothing sent |
| PAT-23   | after a refused link the person can still get a token by hand (the same screen, the secret on screen); nothing is posted                                     |
| PAT-24   | a link with no `redirect_uri` is the paste flow: the same screen, the secret on screen after Authorize                                                       |
| PAT-25   | a new authorization ends the previous CLI token once the new one is delivered; personal tokens are untouched                                                 |
| PAT-26   | declining a second authorization leaves the first CLI token working                                                                                          |
| PAT-27   | nothing listens at the address: the token exists and can be shown and copied from the page (the post cannot be observed from the page)                       |
| PAT-28   | at 50 personal tokens Authorize still works; the list does not change                                                                                        |
| PAT-29   | `[::1]` is accepted; where the browser policy cannot name it (Repsy OS `form-action`) the page shows the token to copy, elsewhere the listener gets it       |
| PAT-30   | signed out: sign-in, then the authorize screen with the same parameters; Authorize posts the same `state` (the END state only)                               |
| PAT-31   | signed out, a refused `redirect_uri` is still refused after sign-in                                                                                          |
| PAT-32   | `@cloud-skip`: an administrator is offered `repo:manage` too, a user is not; neither is offered the deprecated `scan:read` (PAT-02, RPS-2436)                |
| PAT-33   | a temporary token creates, lists and revokes a personal token (`rp token create`)                                                                            |
| PAT-34   | a personal token creates, lists and revokes personal tokens within its own scopes (RPS-2440): wider is 400 / 403                                             |
| PAT-35   | a temporary token cannot mint a temporary token (401) nor a personal token with a scope it does not have (400)                                               |
| PAT-36   | a temporary token is not in the Settings list of personal tokens                                                                                             |
| PAT-37   | a replaced temporary token is refused on every route at once                                                                                                 |

Rules these specs follow:

- **One account per test.** The list, "revoke all" and the limit of 50 are per user, so a shared admin would make
  parallel tests read each other's tokens. `tokenUser` is `seeder.createUser()` (deleted with the test, its tokens
  with it) logged in through the API, `tokenPage` a page of a new context logged in as it. Not `seededUser`/`userPage`:
  those skip a target without the USER role, and these pages exist on both products.
- **Unique names.** The row id holds the raw token name (rule 2 of "UI test ids"): every name is
  `pat-<runId>-<what>`.
- **No expired token.** The API refuses a past expiry on create, so the Expired badge has no spec here; it is a
  Karma test (`access-tokens.component.spec.ts`).
- **Where the section is.** `accessTokensRoute()`: the OS Settings page; Cloud's account page until its Settings
  page takes the section. No `profile`, no hard-coded path.
- **The secret is checked against the server.** PAT-06 uses it; the list never contains it.
- **A stand-in for the CLI (PAT-18..PAT-36).** `cliCallback` (`src/ui/loopback-callback.ts`) is an HTTP server on a free
  `127.0.0.1` port of the machine the browser runs on; it records what the page POSTs and answers like the CLI's
  "you can close this tab". The harness aborts every request to a host that is not the panel (`applyUiDefaults`), so
  `tokenPage` is opened with `allowLoopback` (only `127.0.0.1` and `[::1]` are let through). The post goes to a NEW
  tab (`target=_blank`), so the spec polls the listener instead of waiting for a navigation.

### Repository settings and deploy tokens (RPS-1254)

`/:repo/settings` and the deploy-token modals: SET-01..09 and TOK-01..05 of RPS-1254 (34 tests,
because the section-per-repo-type check and the toggle check run once per type). Run them with
`./run.sh test --protocol ui --grep @settings`; the P0 four (SET-01, SET-02, SET-06, TOK-01) are also
`@smoke`.

| File                                           | What it is                                                                                                                                |
| ---------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------- |
| `src/ui/pages/repo-settings/page.ts`           | `RepoSettingsPage(page, repoName)`: `goto()`, `reload()`, `shell`, and one member per section                                             |
| `src/ui/pages/repo-settings/toggles.ts`        | `VisibilitySection`, `PackageOverrideSection` (`flip()`, `expectChecked()`), `VersionAllowanceSection` (`choose()`, `options()`)          |
| `src/ui/pages/repo-settings/deploy-tokens.ts`  | `DeployTokensSection`: `row(name)`, `cell()`, `rotateButton()/revokeButton()`, `rowNames()`, pagination, `createModal`, `infoModal`       |
| `src/ui/pages/deploy-token-modals.ts`          | `TokenCreateModal` (`create()`, field and per-validator error locators) and `TokenInfoModal` (`values()`, copy buttons)                   |
| `src/ui/pages/repo-settings/pgp.ts`            | `PgpSection`: selector, add, per-host rows and delete, built-in servers                                                                   |
| `src/ui/pages/repo-settings/repo-info.ts`      | `RepoInfoSection`: rename input/submit/errors, description save/reset                                                                     |
| `src/ui/pages/repo-settings/danger-zone.ts`    | `StorageSection`, `UntaggedManifestsSection`, `OrphanLayersSection`, `DeleteRepoSection`                                                  |
| `src/ui/pages/repo-settings/readback.ts`       | `RepoSettingsReadback` (permissions/description, disk usage, key stores, allowed key servers) and `repoRootStatus()`, the repo-PORT probe |
| `tests/ui/settings/access-and-toggles.spec.ts` | SET-01 (access), SET-02 (visibility), SET-03 (override, sections per repo type), SET-04 (version allowance)                               |
| `tests/ui/settings/repo-management.spec.ts`    | SET-05 (rename, description), SET-06 (delete), SET-07 (orphan layers), SET-07b (untagged manifests), SET-09 (storage)                     |
| `tests/ui/settings/pgp.spec.ts`                | SET-08 (Maven PGP key stores)                                                                                                             |
| `tests/ui/settings/deploy-tokens.spec.ts`      | TOK-01..05                                                                                                                                |

How the tests are written, and what they had to work around:

- **Persistence is asserted through the API.** The toggles and the selector PUT immediately and ask
  for no confirmation, so each test reads the setting back (`panelApi.getSettings`, tokens through
  `listDeployTokens`, description/usage/key stores through `RepoSettingsReadback`, which uses the
  test's `adminSession` bearer token because `PanelBackend` does not wrap those reads) and again after a
  reload. Nothing sleeps: `expect.poll` on the API, `expect(...)` on the page.
- **Visibility is proven on the repo port too.** SET-02 checks `GET /<repo>/` on the PROTOCOL port
  (`REPSY_REPO_BASE_URL`, not the SPA port): 401 while private, 200 anonymous once public.
  TOK-03/TOK-04 do the same with a token (`repoRootStatus`, raw `fetch` and Basic auth, no package
  manager): a UI-created token gives 200, a revoked or rotated-away one 401.
- **Scope every locator to a section or modal.** `#name`, `#username` and `#description` exist twice
  on the page (the rename/description form and the create-token modal); only the `token-create-*`
  and `settings-*` ids are used, never a label or `#id`.
- **Toggles are flipped through their label** (`toggle-label`): the `role="switch"` checkbox is
  `sr-only` and covered by the drawn switch, so Playwright refuses to click it as "intercepted".
- **The token "show" eye is clicked for real.** Its icon is a bundled remixicon glyph (RPS-1402, RPS-1617);
  `toggleTokenVisibility()` clicks it and the test asserts `aria-pressed` and the input's `type`.
- **Long names** are in the row in full and clipped by CSS (`truncate`, RPS-1267; the popup on hover
  shows the whole name only while it is clipped): `expectCellText()` reads the cell's
  `tooltip-text`; rows are keyed by the raw name through `token-row-<name>`.
- **Expiry colours.** The UI can only create a token between tomorrow and a year out, so TOK-02 makes
  the "within 7 days" token in the UI (today + 3 days, UTC, the form's zone) and seeds the already
  expired one and a far-off one through the API (`seeder.createToken` and `seeder.createExpiredToken`, a 3 s lifetime that is waited out).
- **Clipboard.** TOK-01 grants `clipboard-read`/`clipboard-write` to the context and compares
  `navigator.clipboard.readText()` with the token and username, and asserts the button's
  `data-copied`.
- **Sections per repo type** (SET-03) is a table (`SECTIONS_BY_TYPE`) checked once for each of the
  nine types with `toHaveCount`, so an absent section and a hidden one are told apart.

Known product bugs are pinned with `test.fail('... RPS-nnnn')`, so the test turns red the day the
bug is fixed and the marker has to go. The Visibility and Package Override help texts
(RPS-1261) are fixed and asserted unpinned, and so is the duplicated `#name`/`#description` of the rename form and the
create-token modal (RPS-1266, TOK-05), and so is RPS-1285: TOK-03 revokes the only token on page 2
with the page-2 answer delayed and asserts a single list request (the first page) and the three
remaining rows. The Vulnerability Scanning toggle is covered by SEC-01/SEC-02c
(it is hidden without a scanner, RPS-1259). Not covered here: the per-protocol "configure" modal behind a token row, the
`reservedName` rename error (it has no test id), the expiration-date range messages (no test id) and
the token-name `minLength` branch, which was unreachable and is gone (`required` already covers an empty name, RPS-1265).

### Settings writes: failed saves, read-back matrix, two admins (RPS-1618, RPS-1619, G25)

The controls of `/:repo/settings` that save the moment they are touched (Visibility, Package Override, Vulnerability
Scanning, Version Allowance, and the two PGP switches) share one client-side rule now
(`repsy-frontend/.../repo-settings/save-repo-setting.ts`): the control is set first, the PUT sends **only the field(s)
the control owns** (the OS settings PUT has been null-aware since RPS-1200: an omitted field keeps its stored value),
a failed PUT puts the control back to the stored value (the HTTP interceptor raises the error toast), and the control
is locked while its request is in flight. The specs walk one table, `src/ui/pages/repo-settings/setting-toggles.ts`
(`SETTING_TOGGLES`: which repo types show the control, how to flip it, what a flip stores, what the control has to
show for a stored state, `seedPattern()` for a non-default value of every stored field), so a new control is one row.

| File                                          | What it proves                                                                                                                                                                                                                                  |
| --------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `tests/ui/settings/readback-matrix.spec.ts`   | SET-12: every control x every repo type that shows it: flip it, compare the WHOLE stored settings with the seeded pattern (only its own fields moved), reload, the control shows the store                                                      |
| `tests/ui/settings/write-failures.spec.ts`    | SET-10: a 500 and an aborted request per control (Maven, NPM, NuGet): error toast, control back at the stored value, store unchanged, reload agrees, a second try works. SET-11: a double click sends one request                               |
| `tests/ui/settings/concurrent-admins.spec.ts` | SET-13 (RPS-1619): admin B flips control X in a second browser, admin A, on a page opened before that, flips control Y: both are stored (all 12 ordered pairs of the four controls on a Maven repo). `@cloud-skip`: needs a second seeded ADMIN |
| `tests/ui/settings/repo-deleted.spec.ts`      | SET-14 (G25): the repo is deleted, or renamed, under the open page: the next save says `Repository not found`, the control does not keep the change, nothing throws                                                                             |

- The Vulnerability Scanning section only renders when the repo's type has a scanner, so the table stubs
  `GET /api/security/supported-repo-types` (`stubSupportedRepoTypes`); the settings PUTs stay real.
- The two PGP switches are covered by the matrix as **fields** (Maven's seed pattern moves both away from their
  defaults and every flip must leave them alone); their own page object and specs are RPS-1628's.
- Failure cases make the panel raise an error toast on purpose, so the describe allow-lists `Server error`,
  `Connection error` and `Repository not found` (`errorToasts`, RPS-1617); an unrelated toast still fails the test.
- Flip-and-fail: against the previous frontend image the specs fail as they should (a failed save leaves the control
  flipped, a double click sends two requests, the second admin's stale page overwrites the first one's change). The
  old image is `git apply -R` of the frontend diff, `./run.sh local up --project <name> --port-offset <n>` beside the
  new one (README "Parallel stacks").
- Not asserted: reloading the page of a deleted repo (an unknown repository route fires about ten parallel lookups,
  each with its own `Repository not found` toast, see SET-05), and what an open page shows for a field ANOTHER admin
  changed after it loaded, until it is reloaded or refetched: only the visibility switch follows the refetch after a
  save, the other controls keep the value they were opened with (they never write it back, RPS-1619).

### Package seeding and protocol page objects (RPS-1255)

The `ui` runner image has only Node and Chromium, so a package for a package page is **published over
raw HTTP with the in-code builders** of `src/clients/*-raw.ts` (fflate jar, npm publish document,
docker blob + manifest, PyPI wheel), never with `mvn`/`npm`/`docker`/`twine`. Publishing goes to the
**protocol port** (`env.repoBaseUrl`, 9090 in the default stack, 15090 in a slot) as the harness admin;
the panel port only serves the SPA. Everything lives inside a repo the test created with
`seeder.createRepo(...)`, so deleting the repo is the whole cleanup (`./run.sh sweep --dry-run` finds
no leftovers).

| File                                           | What it is                                                                                                                                           |
| ---------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------- |
| `src/seed/packages.ts`                         | `SEEDERS: Record<PackageProtocol, PackageSeeder>` (all nine keys), `seedPackage`, `seedPackages`, `seedVersions`, `defaultPackageName`, `protocolOf` |
| `src/seed/packages/{maven,npm,docker,pypi}.ts` | the four seeders; `shared.ts` holds `expectPublished`, `DEFAULT_VERSION`, `defaultPackageName`                                                       |
| `src/ui/package-fixtures.ts`                   | `test` = `uiTest` + `seedPackage`, `seedPackages`, `seedVersions` fixtures bound to `seeder.runId`                                                   |
| `src/ui/pages/protocol.ts`                     | `ProtocolListPage`, `VersionsPage`, `VersionDetailPage`, `protocolPages(page, descriptor, repo)`, `DESCRIPTORS`                                      |
| `src/ui/pages/protocols/<proto>.ts`            | one descriptor per protocol (all nine); `types.ts` is their shape                                                                                    |
| `tests/ui/packages/seed-proof.spec.ts`         | the proof: seeding, the four descriptors' data (search, sort, both deletes, mobile, pagination) and the special routes                               |

```ts
import { expect, test } from '../../../src/ui/package-fixtures.js';
import { DESCRIPTORS, protocolPages } from '../../../src/ui/pages/protocol.js';

test('lists a seeded package', async ({ adminPage, seeder, seedPackage }) => {
  const repo = await seeder.createRepo(RepoType.NPM);
  const pkg = await seedPackage(repo); // SeededPackage: { protocol, repoName, name, version, extra }
  const pages = protocolPages(adminPage, DESCRIPTORS.npm, repo.name);
  const list = pages.list();
  await list.goto();
  await list.expectRow(pkg);
  const detail = await list.openRow(pkg); // where the descriptor says a row click goes
});
```

- **Seeding.** `seedPackage(repo, opts?)` publishes one version (`opts`: `name` = the full identity,
  `version` default `1.0.0`, `index` for the default name, npm `scoped: false`, helm `variant`);
  `seedPackages(repo, n)` publishes `n` distinct packages (pagination needs more than 10);
  `seedVersions(repo, [...])` publishes versions of one package in order. The protocol is the repo's own
  type. A seeder throws if the server refuses. All nine protocols have a seeder
  (`src/seed/packages/<proto>.ts`; the last five arrived with RPS-1257).
- **Identity.** `PackageRef.name` is the raw row key: maven `group:artifact` (default: one group per
  `index`, so deleting a group never takes a sibling), npm `@scope/name` or `name`, docker the image
  (`version` = the tag), go the module path.
- **Descriptors are data.** `ProtocolDescriptor.levels` has `list`, `versions`, `detail` and, where the
  protocol has them, `sublist` (maven group, npm scope) and `manifests` (docker). A list level says its
  route (`path`, with any query string), `rowKey`, `search` (`placeholder` and the `term` that finds a
  row), `sort` option names, `pagination`, `mobileCards`, `rowDelete` (dialog title and toast),
  `rowOpens` (where a row click goes), `rowLinks` (in-row links to other levels) and `installBar`. The
  detail level says `installContains`, `repoUrlIn` (`install`, `none` or `snippet:<slug>`), the snippet
  slugs, extra ids, `readme` and `delete` (`landsOn`). Gaps are values (`search: null`,
  `pagination: false`, `mobileCards: false`), so one scenario template needs no protocol `if`.
  `lastVersionRemovesPackage` is `false` for docker. A value read from the Angular code but not yet run
  in a browser says `unverified` in the descriptor's comment (or is the literal `'unverified'`): the
  story that first runs that protocol confirms it, editing only its own `protocols/<proto>.ts`.
- **Page objects.** Rows are `role=button` divs, not links; use `openRow`/`openLink`. `row`, `card`,
  `inRow`, `search`/`searchFor`, `sortBy`, `openDeleteDialog`/`deleteRow` (which asserts the dialog title
  and the toast), `pagination`, `installBar*`; the detail page has `install`, `installText`, `copyButton`,
  `snippet(slug)`, `delete()`. `protocolPages(...).extraPath('browser')` is maven's file browser.
- **Facts the proof pinned.** A maven group-list Delete removes the whole GROUP. Group and npm list
  searches match the group / scope only (not `group:artifact` or `@scope/name`). The npm scope route
  segment has no `@`. Docker's manifest row is keyed by the tag,
  and its last-tag delete leaves the image listed.
- **Not covered here.** The scenario templates live in RPS-1256 (maven, npm, docker, pypi) and RPS-1257
  (cargo, nuget, helm, go, ruby).

### Package tests: Maven, npm, Docker, PyPI (RPS-1256)

`tests/ui/packages/{maven,npm,docker,pypi}.spec.ts`, each one line of the shared template plus the
protocol-only scenarios. The template is `src/ui/package-scenarios.ts`, the UI counterpart of
`scenarios/loop.ts`:

```ts
registerPackageScenarios(DESCRIPTORS.nuget);
```

It registers `PKG-<proto>-01..06` for whatever the descriptor (`pages/protocols/<proto>.ts`) says and
never asks which protocol it is: a missing feature (`search: null`, `sort: null`, `pagination: false`,
no `rowDelete`, no `sublist`) registers the scenario that asserts its absence, and where a protocol
differs the descriptor carries the value (`repoUrlIn`, `detail.delete.landsOn`,
`lastVersionRemovesPackage`, `configure`, `levels.sublist.siblingName`).

| ID  | What it does (`@packages`; `01` is also `@smoke`)                                                                                                                |
| --- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 01  | seeded package on the list; row -> versions -> detail; install snippet (+ repo URL where `repoUrlIn` says); the copy button and the clipboard                    |
| 02  | search a package (the descriptor's term), search a version, every sort option, 12 packages over two pages                                                        |
| 03  | a fresh repo shows the empty list                                                                                                                                |
| 04  | delete from the detail page (toast, landing page), the last version, a list row (cancel first), a versions row, a sublist row (Maven group page, npm scope page) |
| 05  | a USER sees no Settings, no row dropdown, no detail Delete; and no Delete on the mobile cards of each level (the admin is the control on the same page)          |
| 06  | Configure modal (repo name, `YOUR_PASSWORD` where the protocol has one) and the deploy-token variant opened from a token row in the settings                     |

`knownFailures` keys (`PackageScenarioKey`) run their step under `test.fail`, so a fix turns it red and
the title carries the reason. Nothing is pinned this way today: NuGet `02-versions-search` was the last
one, and RPS-1304 fixed it (the version list has a search box and `GET /api/nuget/packages/{repo}/{id}/versions`
takes a `query`). The RPS-1261 (Maven Gradle Groovy block, Docker desktop Digest/Config Digest cells,
npm Bugs URL/Keywords, PyPI "Post release:" and the mobile "Latest" link), RPS-1262 (mobile Delete
gate, Cargo/NuGet mobile cards, Helm pager, Go empty pager, the Maven browser's Settings button) and
RPS-1297 (first click after a cold load) specs are fixed and assert unpinned.

Facts the tests rely on (probed, RPS-1256):

- A row's dropdown opens over the NEXT row, whose `fade-in-down` class (`animation ... forwards`) is a
  stacking context of its own and paints above the menu: a mouse click on the middle of Delete lands
  on the next row. `ProtocolListPage.openDeleteDialog` therefore dispatches the button's `click`.
- The Maven browser's first directory click after a cold load does not descend (the permissions load
  twice and the second load empties the directory stack under an in-flight listing): `enterDirectory`
  in `maven.spec.ts` clicks until the breadcrumb shows.
- Maven's version detail of a non-latest version shows and deletes the LATEST version, so the shared
  delete scenario is pinned for Maven and PKG-maven-07 asserts the content separately.
- The Configure modal differs per protocol (`ProtocolDescriptor.configure`): Maven and PyPI print
  `YOUR_PASSWORD`, npm and Docker have no password placeholder; the token variant says
  `YOUR_DEPLOY_TOKEN` (Maven, npm), `<repsy_deploy_token>` (Docker), `your deploy token` (PyPI).
- The seeders publish no README or description, so `npm.spec.ts` (README, keywords, bugs URL) and
  `pypi.spec.ts` (long description, home page) publish their own rich package with the raw builders.
- "Version 'x' not found" exists on the Go detail page only; nothing asserts it here.

#### Docker multi-platform images (RPS-1627)

`tests/ui/packages/docker-multiplatform.spec.ts` (`@packages`). The `ui` runner has no `crane`/`buildx`, so
`seedDocker` takes `docker: { platforms, untagged }` (`DockerSeedOptions`): each platform (`linux/amd64`,
`linux/arm64`) is its own OCI image manifest with its own config and layer blobs, pushed BY DIGEST, then an
OCI image index (`application/vnd.oci.image.index.v1+json`) over them is pushed under the tag (`buildIndexContent`
in `clients/docker-image.ts`, the in-memory half of `buildIndexImage`); `untagged: n` pushes `n` more manifests
by digest that nothing lists. `extra` carries `digest` (the INDEX's), `digest.<os/arch>`, `configDigest.<os/arch>`,
`layerDigest.<os/arch>`, `size.<os/arch>` (config plus layer bytes, what the panel adds up), `untaggedDigests`,
`untaggedLayerDigests` and `untaggedSize`; `dockerPlatformRef(index, platform)` is the page-object target of a
platform's manifest-list row (its `version` is the digest, which names the row).

- **What the panel has.** The image row (the INDEX digest, the size of the platforms' blobs, no "No tags"), the tag
  row (platform `Multiplatform`), the tag's manifest list (the index row named by the tag with an empty config digest,
  then one row per platform NAMED BY ITS FULL DIGEST with platform, digest and config digest; searchable by that
  name), the tag detail (the index JSON, no config block) and the deletes of a tag, of the untagged manifests and of
  the image. It has no page, pull command or delete of a single platform: the manifest rows are read-only and the
  pull command is the tag's.
- **PKG-docker-10** (views): the three lists with the summary API next to them (`tagCount 1`, `untaggedManifestCount 1`:
  the platforms are reached through the tag, so only the manifest no index lists is untagged), Newest/Oldest and the
  search on the manifest list, the mobile cards, and the tag detail (index media type, both platforms and their
  digests, no Config block, no runtime error).
- **PKG-docker-11** (deletes, each also read back over the wire): deleting the TAG (cancel first) leaves the index, both
  platforms and the extra manifest as four untagged manifests, all pullable by digest, the list row says "No tags" /
  "4 untagged manifests"; "Delete Untagged Manifests" on a TAGGED image deletes only the manifest no index lists and
  its layers (polled) and spares the index, the platforms and their layers; after the tag is gone it deletes the index
  and the platforms and the image with them; "Delete Image" on the list removes tag, index, platforms and the
  extra manifest; a platform manifest deleted over the wire (`DELETE manifests/<digest>`, the panel has no such
  button) leaves the manifest list and the image size while the index and the other platform stay pullable. The
  index JSON still NAMES the deleted platform (the registry does not rewrite it).
- **PKG-docker-12** (a digest in the place of a tag): `/<image>/sha256:<unknown>` and `/<image>/<a platform's
digest>` (a digest is not a tag) show the not-found state on the manifest list and on the detail. The 404 toast is
  allowed through the page-error fixture with a reason.
- Fixed with this story: the manifest list of a tag that does not exist said "Your list is empty" (it now shows
  `Version '<tag>' not found`), and the tag detail of an index asked the API for the config of `undefined` (a runtime
  error) and drew an empty Config block, because the API leaves `configDigest` OUT for an index instead of sending
  `null`.

### Permissions requested once (RPS-1305)

`tests/ui/packages/permissions-once.spec.ts` (PKG-perm-01, one test per protocol over `DESCRIPTORS`): a cold
load of the list page of a repository with one seeded package sends exactly one request to
`/api/repos/{repoName}/permissions`. The protocol shell components used to subscribe to the replaying
`currentRepo$` and also load by hand, which sent it twice.

### Package tests: Cargo, NuGet, Helm, Go, Ruby (RPS-1257)

`tests/ui/packages/{cargo,nuget,helm,go,ruby}.spec.ts`: each is one `registerPackageScenarios(...)`
call (PKG-<proto>-01..06, `01` is `@smoke`) plus the protocol's own PKG-<proto>-07 tests. All nine
protocols now have seeders, so `SEEDERS` has no `notImplemented` entry left. Every package is published
over raw HTTP to the protocol port as the admin, with a real artifact built in code (the `ui` image has
no toolchain):

| Seeder              | Wire request and artifact                                                                                                                                          |
| ------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `packages/cargo.ts` | `PUT api/v1/crates/new` (length-prefixed JSON + `.crate`); `.crate` = gzip+ustar with `Cargo.toml` and `src/lib.rs`/`src/main.rs`; `publishCrate` adds README/deps |
| `packages/nuget.ts` | `PUT v3/package/` multipart `package`; `.nupkg` = fflate zip with the nuspec                                                                                       |
| `packages/helm.ts`  | `variant: 'oci'` (default): config blob, chart blob, manifest under the tag; `variant: 'classic'`: multipart `chart` to `/<repo>/api/charts` (ChartMuseum)         |
| `packages/go.ts`    | `PUT <repo>/<module>/@v/<v>.zip` + `Content-Sha256`; a version without `v` gets one (`1.0.0` seeds `v1.0.0`)                                                       |
| `packages/ruby.ts`  | `POST api/v1/gems`; `.gem` = tar of `metadata.gz`, `data.tar.gz`, `checksums.yaml.gz`                                                                              |

Default names (`defaultPackageName`): Cargo and Ruby `e2e_<runid>_pkg_<n>` (underscores only: the panel
keys a crate by its normalised name, `-` becoming `_`), NuGet and Helm `e2e-<runid>-pkg-<n>`, Go
`e2e.repsy.test/e2e-<runid>-pkg-<n>`. The builders are the ones the protocol suites already use
(`clients/{cargo,nuget,helm,helm-chart,go,ruby}-raw.ts`); the only edits there are
`buildPublishBody`'s optional `readme`/`deps` and `export` on Helm's two OCI body builders.

| ID       | What it does                                                                                                                                                                                                                                                                                                                                                                                          |
| -------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| cargo-07 | README renders (and is absent when none was published); deps in the Cargo.toml block; Add Dependency vs Install Binary; the four sorts (crates published out of version and name order); Newest puts the crate published last on top; latest version and every version; delete a crate with two versions; a yanked version stays listed and is marked yanked on the list and on its detail (RPS-1301) |
| nuget-07 | stable and pre-release side by side; a stable-only repo (`releases`/`snapshots`) refuses a pre-release and keeps the list; unlist/relist flips `Listed` on the detail (the version stays listed); the four install snippets, no dependencies, nuspec metadata                                                                                                                                         |
| helm-07  | a chart published to each module (OCI and classic) in one list, both open with digest and Chart.yaml; one chart with versions from both modules; deleting a classic chart; the Latest link; deleting the last version toasts once and lands on the chart list (RPS-1302)                                                                                                                              |
| go-07    | list -> `/modules?modulePath=` -> `/modules/version?modulePath=&version=` with the breadcrumb; deep link; GOPROXY endpoints; "Version 'x' not found"; the detail without its query goes to the list; a module path with slashes is searchable; deleting the only version left on page 2 stays on the versions page (RPS-1340)                                                                         |
| ruby-07  | yanked badge on the versions list and on the detail after a yank through the API; install commands, platform and checksum; the Latest link                                                                                                                                                                                                                                                            |

What the descriptors record (found by running each protocol): a version row's link appends `#security`
(the template accepts a fragment); a detail Delete follows the RPS-1288 (7) convention for every protocol (the versions page, or the list after the package's LAST version); only Docker records
a landing of its own (`landsOn: 'versions'` also for its last tag, since its image stays listed), and deleting the last version removes the package for all but Docker
(Go's module goes with its last version: `lastVersionRemovesPackage: true`), which keeps an emptied image, by design, as "No tags" while it stores a manifest (RPS-1288 (5)); Cargo/NuGet/Helm/Ruby Configure texts have
`<YOUR_...>` placeholders and the same body in the deploy-token variant (`deployTokenMarker` is optional
now: absent = same body, only the title differs), Ruby's title is the same in both.

Nothing is pinned with `test.fail` / `knownFailures` today: the last pins (NuGet `02-versions-search`, RPS-1304;
Cargo `cargo-07` RPS-1301; Helm `helm-07` RPS-1302) are fixed and assert unpinned.

`seed-proof.spec.ts` (RPS-1255) now covers all nine protocols; its generic search/sort/delete walk stays on
the first four (the other five have the protocol-aware version of it in PKG-<proto>-02 and -04).
RPS-1298 (a pager without a tie-breaker) is fixed: every paged list ends its sort on the row id, so the
`02-pagination` scenario seeds its twelve packages with `seedPackages` (four at a time). The
mobile-Delete `canWrite` bug of RPS-1262 (1) never existed in these five protocols (only PyPI and npm; fixed).

#### Untrusted package content and copy buttons on a plain-HTTP install (RPS-1623)

What a package publisher writes reaches the panel as a README, a description and homepage/project/repository
URLs, so the panel must treat it as hostile. `src/ui/hostile-packages.ts` holds the payloads as plain data
(`HOSTILE_PAYLOADS`, `HOSTILE_README`, `HOSTILE_URLS`, `HOSTILE_TEXT`: `<script>`, `onerror`/`onload`/`onclick`
handlers, `javascript:`, `data:text/html` and `vbscript:` links (also spelled with an entity, a tab and mixed case),
an external tracking image, a `data:` "image", relative links and images, an `<iframe>`, a `style` attribute that
loads a background, an HTML comment) and one seeder per protocol (`seedHostileNpm|Pypi|Cargo|NuGet|Maven|Ruby`,
raw HTTP, built on `src/seed/packages`). Every script payload sets `window.__pwned` to its own id. The
assertions are in `src/ui/hostile-checks.ts`. Repsy Cloud's suite (RPS-1624) reuses both files.

- `tests/ui/packages/untrusted-content.spec.ts`: UNT-01 the README of npm, PyPI, Cargo and NuGet renders inert
  (no dangerous element or attribute, no picture, no publisher comment; a script-scheme link keeps an inert
  `unsafe:` href, a relative link is text, the harmless controls survive); UNT-02 the metadata of npm, NuGet, Maven,
  Cargo and Ruby is shown as text (no link, no markup); UNT-03 the two protocols that turn a URL into a link (PyPI
  home page, Ruby homepage): an http(s) one opens with `target="_blank"` and `rel="noopener noreferrer nofollow"`,
  a `javascript:`/`data:`/`vbscript:` one has no `href` at all. Nothing ran (the canary is unset), and the
  publisher's host was never requested (`watchRequestsTo`).
- **Links are judged by what an `href` may be**, an allow-list (`ALLOWED_HREF`: http(s), `mailto:`, `tel:`, an app
  path, `unsafe:`), and the `unsafe:` rewrite is asserted as a positive match. Never write a check that greps for a
  bad scheme (`startsWith('javascript:')`): CodeQL flags it and a deny-list misses the next scheme.
- **Copy buttons without `navigator.clipboard`** (`clipboard-insecure.spec.ts`, `users-reset-password-copy.spec.ts`):
  the panel opened on `http://<lan-ip>:8080` has no `navigator.clipboard`, but the harness runs on `localhost` (a
  secure context, the permission granted), so the missing fallback never showed. `simulatePlainHttp(context)`
  (`src/ui/plain-http.ts`) removes the API before any document loads and records what
  `document.execCommand('copy')` copied and answered in `window.__copies` (`recordedCopies(page)`), so a spec reads
  back what a button put on the clipboard without the clipboard permission. CLP-01 the install snippet of all nine
  protocols, CLP-02 a README code block, CLP-03 the deploy-token secret and username, CLP-04 the reset-password modal
  (`@cloud-skip`: Users page), CLP-05 (`execResult: 'fail'`) no button shows its check mark and the reset modal asks
  the admin to copy by hand. Only `simulatePlainHttp` may delete the API: the older specs that grant
  `clipboard-read` keep testing the real clipboard.

#### Real-world names and versions, links to a missing version, npm dist-tags (RPS-1625)

- **PKG-<proto>-09** (the template, all nine protocols, `registerPackageScenarios`): a version detail URL that
  never existed, a package that never existed, and a version another session deleted (tab B deletes it from its
  detail page, tab A still lists it: its row leads to the not-found state, and so does a reload) each end in the
  not-found state: no spinner left, no `pkg-detail`, `pkg-error-message` says "not found" (`expectVersionNotFound`).
  A fourth step opens the VERSIONS URL of an unknown package: the error, the empty state, or (Docker, whose tag
  list navigates back to the image list on a 404) the list, never a spinner. The server's own "<thing> not found"
  answer is toasted by the error interceptor, and the toast service logs an error toast as a console error, so the
  scenarios allow `/not found/i` through the page-error fixture with a reason (`allowNotFoundToast`); any other
  runtime error still fails them. Before RPS-1625 every version-detail component but Go's swallowed the failed
  load (`error: () => {}`) and rendered `pkg-detail` from `undefined` (TypeError, blank page); they now keep
  `versionLoadError(err, version)` ("Version 'x' not found" for a 404, "The version could not be loaded" otherwise)
  in `error`, and the shared error block renders it.
- **PKG-ID-<case>** (`tests/ui/packages/real-world-identities.spec.ts`): data-driven identities published through
  the wire protocols and walked list -> versions (with a second version, so the version search has something to
  filter out) -> detail: npm `@scope.one/pkg_x.js` with `1.2.3-beta.4+build.567` and a 150-character name; Cargo
  `1.2.3+build.9`; NuGet PascalCase ids, a four-part version and `1.0.0+meta.1`; PyPI `My_Package.Name` (post and dev
  releases too); Maven capital letters, `-RC1`, `.Final` and `sources`/`javadoc`/`tests` classifier jars next to the
  main one (they are files, not versions); Go capital letters, `+incompatible`, a pseudo-version and non-ASCII path
  elements; Helm `1.2.3+build.5` and a pre-release; Ruby capitals and `.pre.1`/`.beta1`; Docker tags with
  capitals, dots, underscores and 127 characters. Each asserts the row, the versions row and its search by the
  version (a `+` must not turn into a space), that the URL the app builds decodes to the identity, the header and
  install snippet, a reload, and a direct visit to the route. `SHOWN` differences are data: the panel shows a NuGet
  id lower-cased (`E2e.PascalCase.Pkg` is `e2e.pascalcase.pkg`, as the registry keys it) and drops NuGet build metadata
  (`1.0.0+meta.1` is `1.0.0`); PyPI keeps the name as published and also serves the normalised spelling
  (`alias: 'my-package-name'`). PyPI local versions (`1.0.0+local.1`) are not a panel case: Repsy OS accepts
  and keeps them since RPS-1662, and `tests/pypi/local-version.spec.ts` covers them (next to the panel calls: list
  order, detail and delete of a `+` version, whose path carries the `+` as `%2B`).
- **PKG-npm-10** (`npm.spec.ts`): the versions page shows every dist-tag (`latest`, one published with `--tag next`,
  one added with `npm dist-tag add`, `lts-1.x`) and follows a tag removed elsewhere after a refresh and a reload; the
  list row of a package whose newest version is tagged `next` shows the `latest` one in its Latest column (and links to
  it); the versions page's name and last-updated columns.

#### Maven SNAPSHOT versions, the Signed column and the file browser's states (RPS-1626)

`tests/ui/packages/maven-snapshots.spec.ts` (`@packages`; the ui runner has no `mvn`, so everything is seeded over
the protocol port). `seedMaven` takes `maven: { builds, firstBuild, sign }` (`MavenSeedOptions`): a version ending in
`-SNAPSHOT` is deployed like `mvn deploy` does (timestamped builds `lib-1.0-20260101.100000-1.jar` one second apart,
the version-level metadata of the newest build, the artifact-level metadata, which now MERGES into what is stored so
it lists every version), and `sign: { key, files: 'pom' | 'all' }` sends a real detached `.asc` per POM (and jar) made
by a key registered on the repo (`seeder.registerPgpPublicKey`, OpenPGP.js, no `gpg`). `firstBuild` adds NEWER builds
to an existing SNAPSHOT.

- **PKG-maven-11** (SNAPSHOT): three builds are ONE row beside the release (Newest puts the SNAPSHOT above it,
  Oldest reverses, the search finds it by `SNAPSHOT`); the detail names it and every snippet asks for it (the
  repository block is the plain one: a Maven `<repository>` resolves snapshots unless it says otherwise); delete from
  the versions list and from the detail removes EVERY build, the version-level metadata and the artifact-level entry
  and leaves the release (the panel has no delete of a single build); the browser lists all timestamped files and
  `maven-metadata.xml`. The "Newest orders by version" test is pinned with `test.fail` (`RPS-1665`): the order is the
  version NAME as a string, so `1.9.0` is above `1.10.0` and `1.0.0-SNAPSHOT` above `1.0.0`.
- **PKG-maven-12** (Signed; `@cloud-skip`: the key store and verify-all are OS panel API): `row-signed` is `Signed` or
  `Unsigned` with a closed or open lock, on the desktop rows, the mobile cards and (`Signed: Yes|No`) the detail; a
  signed release and SNAPSHOT, an unsigned one; on a verify-all repo a POM-only signature is Unsigned, every file
  signed is Signed, and a newer unsigned build makes the SNAPSHOT Unsigned; turning verify-all on and off recomputes
  the column in the background (RPS-1323/1316: the `.asc` files stored while it was off are verified, so a fully
  signed version stays signed). The column is a boolean: an `.asc` that does not verify is refused at the wire (422),
  so there is no "invalid" state to show.
- **PKG-maven-13** (browser states, G26): an empty repository shows `empty-list` (not `maven-browser-not-found`);
  a directory deleted while the browser is open shows `maven-browser-not-found` under the path that was asked for
  (never the previous directory's files) and Back lists the parent again; a root listing stubbed to answer 404 or
  500 ends in the not-found state, no spinner; the File name filter never raises an error without a listing and is
  emptied with the directory it was typed in; a path that repeats a directory (`com/foo/foo/foo/`) walks down and up
  by level; a slow cold load still opens on the first click (RPS-1297). The 404/500 toasts are allowed through the page-error fixture with a reason.
- Before RPS-1626 the browser kept the LISTING of the previous directory when the next one failed (its entries could
  be opened from under the new path), the File name filter threw on a missing listing, and the filter box kept its
  text while the new directory's listing was unfiltered; the detail page's Signed line was an `aria-hidden` icon only.

### Errors, navigation, mobile and accessibility (RPS-1258)

`tests/ui/{errors,nav,a11y}/*.spec.ts` (ERR-01..04, NAV-01..03, A11Y-01..10) plus `src/ui/a11y.ts` (the axe
helper) and `tests/ui/nav/breadcrumb.ts` (the breadcrumb page object). Run them with
`./run.sh test --protocol ui --grep "ERR-|NAV-|A11Y-"`. `@axe-core/playwright` is the only dependency
this story added (`package.json`, `pnpm-lock.yaml`), so the `ui` runner image must be rebuilt once
(`./run.sh test --protocol ui -b`).

| Spec                      | Scenarios   | What is pinned                                                                                                                                                                                                                                                                                                                                                                              |
| ------------------------- | ----------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `errors/errors`           | ERR-01      | the list request (`GET /api/repos`) answered 500: exactly `Server error` (never the body's text), ONE request, no rows, page alive; `repo-error`, not `empty-list`, and the refresh button retries; a failing search shows `repo-error` too and refresh brings the list back; a failing NuGet package list: `pkg-error` with `Error Occurred` next to the toast                             |
| `errors/errors`           | ERR-02      | an aborted request (status 0): `Connection error`, on the repository list and on the users page                                                                                                                                                                                                                                                                                             |
| `errors/errors`           | ERR-03      | 403 on `GET /api/users`: `Access denied` (no body) or the server's own `text`; 403 on `/security`: `Access denied` plus `You do not have permission to view this page`, and the redirect to the dashboard                                                                                                                                                                                   |
| `nav/breadcrumbs`         | NAV-01      | Maven: version -> artifact -> group -> repository -> Repositories, URL, remaining crumbs and the rendered page after each click; npm scoped package: the `@scope` crumb over a URL without `@`                                                                                                                                                                                              |
| `nav/mobile`              | NAV-02      | 390x844: desktop sidebar hidden and burger present (and the reverse at 1440); the burger opens the mobile sidebar, its links, the X, the backdrop and Escape close it (admin, and a USER without Users/Security); repository, users, Maven list/group/versions show `<page>-cards` and hide `<page>-table`                                                                                  |
| `nav/mobile`              | NAV-03      | the mobile menu closes when the viewport widens past `md` and stays closed when it narrows again; `document.body.style.overflow` is `hidden` (and the wheel does not scroll the page) while it is open, `''` after every way of closing it                                                                                                                                                  |
| `errors/not-found`        | ERR-04      | `/not-found` in the panel layout: an anonymous visitor (phone and desktop, and on a deep unknown path `/a/b/c`) gets no sidebar, no burger, no avatar menu, a `header-login` link and no `/api/profile` request; an admin and a USER at phone width open the mobile sidebar from it; at desktop the sidebar shows and the burger does not                                                   |
| `errors/errors`           | ERR-05      | the branches ERR-01..03 do not reach (RPS-1629): a 503 with a `text` and a `Retry-After` toasts that text once (RPS-1355) and leaves the list in its error state with the refresh as the retry; a 503 without a body or text, a 502 and a 504 with a `text` toast `Server error` and never the text; a 409 with a `msgId` and `text` toasts the text, a 400 without one `An error occurred` |
| `no-third-party-requests` | NET-01      | the login page (with its password eye clicked) and the signed-in admin's dashboard, repository list, repository settings, users and profile pages (RPS-1402): no request goes to a host outside the UI, API and repo origins (recorded from the `request` event, so a blocked Google Tag Manager, Font Awesome CDN or Gravatar request still fails the test)                                |
| `a11y/a11y`               | A11Y-01     | axe on login, dashboard, repository list, repository settings, users (admin), the open modals and, for every protocol, its list, sublist, versions, manifests and detail pages (40 scans); enforced: a serious/critical violation fails the test                                                                                                                                            |
| `a11y/rows`               | A11Y-08..10 | list rows are links (RPS-1266 part 4): one stretched `a.row-link` per row, named after the row, nothing interactive inside another, Tab + Enter, a modified click left to the browser, the row menu on top of the next row; the dashboard count rows and the Maven browser use real buttons, no `javascript:` anchors                                                                       |
| `a11y/mobile-rows`        | A11Y-12     | 390x844 with a touch screen (RPS-1315): a tap on a repository card, a PyPI package card and a version card opens it, the card menu opens without opening the card, its items are on top of the next card (which is pulled under it to make the overlap real), Delete asks first, a second card's menu closes the first; the open menus are scanned with axe                                 |
| `a11y/keyboard`           | A11Y-13     | login, create a repository, open its settings, create a deploy token and delete the repository as ONE flow with Tab, Shift+Tab, Enter, Escape and typing only                                                                                                                                                                                                                               |
| `a11y/security-rows`      | A11Y-14     | the `/security` scan rows and the recent-scan rows of the repository and package security modals are `.row-link-host` containers with one named `a.row-link` to the version's detail page on its `#security` tab (mocked scanner data; Enter opens it; axe scans of the page and both modals)                                                                                               |

Things a later author must know:

- **Routes are stubs, everything else is real.** ERR tests answer one URL with `page.route`, remove it
  again in a `finally` (`withRoute`), and start asserting the toast BEFORE the navigation that raises it
  (`expectToastLater`): a toast is short-lived (3 s success, 7 s error). The interceptor's mapping is status 0 -> `Connection error`,
  403 -> the server's `text` or `Access denied`, >= 500 -> `Server error`, other 4xx -> the server's `text`.
- **The repository list is one request**, so it has no partial state (RPS-1268 removed the per-type
  `repo-warning`): a failing request shows `repo-error` (never the empty state), and the refresh button
  retries.
- **One layout owns the mobile menu.** `PanelLayoutComponent` (routed pages and, through content projection,
  the dashboard) keeps `isMobileMenuOpen`; the header burger only asks for a state and exists only when the
  layout has a sidebar, i.e. with a session. The sidebar closes it (X, backdrop, Escape, a link, any
  navigation), the layout closes it when the viewport reaches `md` and while it is open sets
  `document.body.style.overflow = 'hidden'` (the same style the splash screen uses, so NAV-03 checks that
  style rather than a class).
- **Shared components (A11Y-02..04, `a11y/shared-components.spec.ts`, RPS-1266 part 1).** The ARIA
  contract of the row `...` menu, the toast stack and pagination on the real pages, each with an axe scan
  scoped to the component (the page-level scans cannot see an open menu or a toast): the menu toggle is
  labelled and carries `aria-haspopup`/`aria-expanded`/`aria-controls`, the menu is `role=menu` with
  `menuitem`s and closes on Escape (focus back on the toggle), on an outside click and after an item is
  chosen, and closes when the header's profile menu opens and the other way round (the avatar click is dispatched
  without moving the focus, as Safari does, because a focus move alone would close the row menu; RPS-1347); the stack is `role=status` + `aria-live=polite`, an error toast is `role=alert`, its close button
  is named, it lasts 7 s and is held while hovered or focused (driven with `page.clock`, so no test sleeps);
  pagination is a `nav` named `Pagination` with `aria-current=page` and named previous/next buttons.
- **Only one menu at a time (A11Y-02, `a11y/row-menu.spec.ts`, RPS-1565).** Opening the repository type
  selector, the sort selector (package list and version list) or a security badge (repository, package and
  version) closes an open row `...` menu, and opening the row menu closes an open selector. The controls used to
  stop their own click, so the document-level outside-click handlers never saw it. Every click is dispatched,
  not performed: a real click moves the focus and the row menu closes on the focus loss, which hides the bug (the
  dialog a badge opens also takes the focus). So each badge test also opens a selector menu (no focus handler) and
  clicks the badge again, and the badge must not open the row (`expectStaysOnPage`). The badge tests are `@mocked`
  (scanner stubs). Flip-and-fail: against the image without the fix all five tests fail; the row menu now closes in a
  capture-phase document listener, so a control that stops its click cannot keep it open. Repsy Cloud has the same
  `stopPropagation` pattern (selector, sort-selector, repo/version badge, tax-id and country selectors): its port is
  tracked with RPS-1541.
- **Dialogs and forms (A11Y-05..07, `a11y/dialogs.spec.ts`, RPS-1266 parts 2 and 3).** `expectDialogContract()`
  asserts, for each modal (create repository, create token, create/edit/reset user, the delete confirmation,
  the config modal and a security modal), `role=dialog` (`alertdialog` for the confirmation), `aria-modal`, the
  accessible name (its title), focus inside after it opens, 14 Tab and 14 Shift+Tab presses that never leave it,
  and Escape, which closes it and returns focus to the button that opened it (a row-menu item or a list that
  re-renders has nothing to return to). The backdrop is an `aria-hidden` `div`. The forms are checked by
  label (`getByLabel(..., { exact: true })` reaches the field it names, also on `/:repo/settings` with the
  create-token modal open), by element ids (none twice in the document, every `label[for]` resolves to a form
  control), by the accessible names of the icon-only buttons (refresh, PGP add, token rotate/configure/revoke,
  modal X) and by the password eyes, whose name and `aria-pressed` follow the state (they are clicked for real
  since RPS-1617: the icons are bundled remixicon glyphs).
- **List rows are links (A11Y-08..10, `a11y/rows.spec.ts`, RPS-1266 part 4).** A row used to be
  `<div role="button" [routerLink]>` holding links and the row menu (axe `nested-interactive`). Now it is a plain
  container (`.row-link-host`, `position: relative`) whose first child is ONE real `<a class="row-link"
[routerLink] [attr.aria-label]="identifier">`, stretched over the row (`position: absolute; inset: 0`,
  `styles.css`), so the whole row still takes a mouse click, a ctrl/middle click opens a new tab and Tab + Enter
  work like on any link. Everything else interactive in the row (secondary links, the security badge, the row menu,
  the hover tooltips) is a sibling, lifted above the link by `position: relative` (a positioned element later in the
  tree paints over the earlier positioned link, so there is no z-index and the open menu, `z-1`, still paints over
  the next rows); `TooltipComponent` forwards a click on its text to the row link. `expectRowIsLink()` asserts, for
  the repository list, the dashboard's recent activity and every clickable level of all nine protocols: the row
  is no `role=button` and no tab stop, exactly one `a.row-link` named after the row key that covers the row to the
  pixel, and no interactive element inside another. The ctrl-click and middle-click test asserts the click is NOT
  default-prevented and that a new tab opened on the repository: the `page` event of a background tab is missing every
  now and then in headless Chromium, so the tab is read from the browser's own target list (`OpenedTabs`,
  `src/ui/new-tabs.ts`, `Target.getTargets` over CDP), which is complete. The `javascript:void(0)` anchors (dashboard count rows, the Maven browser's
  breadcrumbs and "files" link) are `<button type="button">`, the Maven browser's file icon too.
- **axe, enforced by default.** `scanPage()` (`src/ui/a11y.ts`) runs the WCAG 2.0/2.1 A and AA rules,
  attaches `axe-<page>.json` (summary + every violation with its nodes) and `axe-<page>.txt` to the report,
  writes the JSON to `test-results/<test>/axe-<page>.json`, prints one `AXE <page> [enforce]: ...` line and
  fails the test on a serious or critical violation (RPS-1266 part 4 flipped `DEFAULT_A11Y_MODE`, the one flag,
  from `report` to `enforce`). For a single run that only reports, use `REPSY_UI_OPT_IN=a11y-report` (or
  `a11y-enforce` to force the failing mode if the default is changed back), because `docker-compose.runners.yml`
  forwards that variable already. Each
  summary also counts the nodes that are still Font Awesome icons as `faNodes` per rule (0 since RPS-1402 bundled the icons). The five page scans are of the pages at rest;
  A11Y-01 also scans the open create-repository, create-token, create-user, confirmation and one-time-password
  modals (`scanPage(page, testInfo, label, selector)` scopes a scan to one element) and, for every protocol, the
  pages of the seeded package.

Baseline (RPS-1266; serious/critical only, WCAG A/AA). `main` before parts 2 and 3, after them, and after part 4
(the default is now `enforce`; every scan below is clean):

| Page                | Before                                                                                                                                       | After parts 2 and 3                                                 | After part 4 |
| ------------------- | -------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------- | ------------ |
| login               | `button-name` (critical, 1): the password eye toggle                                                                                         | none                                                                | none         |
| dashboard           | none                                                                                                                                         | none                                                                | none         |
| repository list     | `button-name` (critical, 1): the refresh button; `nested-interactive` (serious, 1): a `role="button"` row containing a link and the row menu | `nested-interactive` (serious, 1): the row (part 4, rows as links)  | none         |
| repository settings | `button-name` (critical, 1): the PGP add button; `color-contrast` (serious, 3): the disabled keyserver rows and the description counter      | `color-contrast` (serious, 2): the disabled built-in keyserver rows | none         |
| users (admin)       | `color-contrast` (serious, 1): the `USER` role badge                                                                                         | none                                                                | none         |
| open modals (5)     | not scanned                                                                                                                                  | none                                                                | none         |

The package pages were first scanned in part 4, on `main` after part 3: `nested-interactive` (serious, 1) on all 20
list, sublist and versions pages of the nine protocols; `color-contrast` (serious) on the detail pages of Maven (28
nodes), Docker (13), Cargo (6), Helm (5), NuGet (3) and Ruby (2), and `scrollable-region-focusable` (serious) on the
Docker (1) and NuGet (2) detail pages: the highlight.js theme's pink keys/keywords (#f92672, 4.1:1) and grey comments
(#75715e, 2.9:1), and the `overflow: auto` code block that could not be reached with the keyboard. Part 4 lightens
those two theme colours (`styles.css`), gives every highlighted `<code>` `tabindex="0"`, turns the row into a link,
and lightens the "Never logged in" text, the `@` in the security modal titles and the built-in keyserver rows (plain
text, not disabled controls: they carried `opacity-40`), so all 40 scans are clean.

#### Cross-cutting flows: history, phone width, keyboard, stale pages (RPS-1650)

Four specs and one helper (`src/ui/layout.ts`). Run them with
`./run.sh test --protocol ui --grep "NAV-(0[4-9]|1[0-8])|A11Y-(15|16|17|18|19|20|21)"`. Tags: `@nav`, `@mobile`,
`@a11y`; the ones that need the Users page or a seeded USER are `@cloud-skip`.

| Spec                  | Scenarios   | What is pinned                                                                                                                                                                                                                                                                                                                                                                                   |
| --------------------- | ----------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `nav/history`         | NAV-04..09  | Back and Forward across list -> versions -> detail on all nine protocols (each step reloads from the server, the box and rows agree, no page error); a deleted repository or version is never resurrected by Back; login through `returnUrl` and logout with Back; modal, confirmation, row menu and mobile menu with Back; reload in the middle of the history; an unknown URL never traps Back |
| `nav/mobile-detail`   | NAV-10..13  | 390x844: list, versions and detail of every protocol (also with a 150-character name), settings of every repository type, the token, one-time-token, delete and create-repository modals, dashboard, profile, users; axe on each; Tab through a detail and the settings page never lands under the fixed header                                                                                  |
| `a11y/keyboard-flows` | A11Y-15..21 | login tab order and the eye, landmarks and titles, the settings page tab order (down the page, every control a stop, the header never covers the focus), pagination, sort and type selectors, a package row deleted with the keyboard, a user created with the keyboard, the mobile menu                                                                                                         |
| `nav/stale-pages`     | NAV-14..18  | what SET-14 (`settings/repo-deleted`) does for the settings, for the rest: a version deleted under its open detail page (all protocols), a package under its versions page, a repository under its package list, a token revoked under the token list, a user deleted under the Users page and under their own open session                                                                      |

- **"Fits" is measured on the content column, not only on the page.** The layout's `panel-content` is
  `overflow: hidden`, so a wide table or an unbreakable name is clipped there and `documentElement.scrollWidth` stays
  equal to `clientWidth`. `expectNoHorizontalOverflow()` checks the page, that column's `scrollWidth`, and names the
  elements past the viewport with no scroller of their own. `expectReachable()` scrolls a control to the middle of the
  screen and checks that the topmost element at its centre is the control (a Playwright trial click refuses a disabled
  control and races the header, which shrinks once the page is scrolled). `expectModalFits()` is inside the viewport's
  width, inside its height or scrolling inside itself, with its buttons reachable. `obscuredFocus()` is the "focus not
  obscured" check behind the Tab-through tests.
- **Back and Forward keep no list state.** The search, sort, page and type of a list are component state, not URL:
  Back to a list comes back reset and Forward reopens what was left. The three `[known failure: RPS-1668]`
  tests (repository list, package list, Users list) pin that with `test.fail`; the passing ones assert the honest part
  (fresh server data, box and rows in agreement).
- **History traps.** A route that redirects (a repository that is gone, `/login` for a signed-in visitor) must
  REPLACE its own entry: pushing the target on top made Back land on the same route again, which redirected again.
  RPS-1650 made the repository resolver answer with a `RedirectCommand`, the protocol shells replace with
  `{ replaceUrl: true }` and `AuthRedirectGuard` answer with a `UrlTree` (as `AuthGuard` already did). The
  `Navigation API` (`window.navigation.entries()`) shows the real entry list when a history test misbehaves.
- **Pinned, not fixed** (`test.fail`, each with the ticket to file): `RPS-1668` (above),
  `RPS-1669` (every list re-renders behind a spinner on each load, so the focus falls to the document after a
  page change and after a row is deleted), `RPS-1669` (the mobile drawer neither takes the focus nor
  gives it back), `RPS-1670` (the detail pages of nine protocols clip a very long name or tag on a
  phone), `RPS-1670` (a list that answered "not found" on refresh keeps showing the deleted rows).
- **Stale page, honest answer.** Deleting, revoking or renaming under an open page is asserted as an error toast
  (`... not found`, allowed with its reason through the page-error fixture), never a success one, the page alive and
  nothing changed. `NAV-18` is the account whose session is dead: the next click ends on `/login?returnUrl=`, and a
  reload and Back show no private page.

### Security scanning UI (RPS-1259)

Every piece of scanner UI (the badges on the repository, package and version lists, the scan section of
a version page, the Vulnerability Scanning toggle of the settings, the content of `/security`) is gated
by `GET /api/security/supported-repo-types`, which is `[]` in the e2e stack (`SECURITY_SCANNER=disabled`).
These specs therefore **stub the scanner-facing calls with `page.route`** and let everything else
(login, repositories, packages, settings) hit the real backend. They are tagged `@mocked`
(`./run.sh test --protocol ui --grep @mocked`; SEC-02a..e, 51 tests, no scanner, no extra
stack); one is also `@smoke`. The real-scanner half (SEC-01, a stub scanner in an opt-in stack) is
"Scanner stack" below. The `@mocked` specs assume the DEFAULT stack (scanner off): run them there.

| File                                           | What it is                                                                                                                                                                                                                                                                                                                                |
| ---------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `src/ui/security-stubs.ts`                     | typed stubs: `stubSupportedRepoTypes`, `stubRepoSecuritySummary`, `stubArtifactSecuritySummary`, `stubVersionSecuritySummary`, `stubRepoSecurityDetail`, `stubArtifactSecurityDetail`, `stubVersionScans` (+ `ScanScript`), `stubSecurityScans`, `stubSecurityScansSummary`, builders `finding`, `findings`, `scanInfo`, `severityCounts` |
| `src/ui/security-fixtures.ts`                  | `test` = `package-fixtures` + an automatic teardown that `unrouteAll`s the page                                                                                                                                                                                                                                                           |
| `src/ui/pages/security.ts`                     | `SecurityPage` (`/security`), `ScanSection`, `SecurityModal`, `VulnerabilityScanningSection`, `SelectorControl`, `securityBadgeIn`, `badgeText`, `severityBadge`                                                                                                                                                                          |
| `tests/ui/security/cases.ts`                   | the four seedable protocols (maven, npm, pypi, docker) and where each shows its package badge                                                                                                                                                                                                                                             |
| `tests/ui/security/badges.spec.ts`             | SEC-02a: repo, package and version badges and their modals                                                                                                                                                                                                                                                                                |
| `tests/ui/security/scan-section.spec.ts`       | SEC-02b: the scan section, "See Security Details", Pending to Completed by polling, rescan, history, findings paging and sort                                                                                                                                                                                                             |
| `tests/ui/security/settings-toggle.spec.ts`    | SEC-02c: the settings toggle per repo type, the PUT body, persistence                                                                                                                                                                                                                                                                     |
| `tests/ui/security/security-page.spec.ts`      | SEC-02d: `/security` (distribution, filters, empty states, paging, row navigation)                                                                                                                                                                                                                                                        |
| `tests/ui/security/dashboard-overview.spec.ts` | SEC-02e: the dashboard's Security Overview                                                                                                                                                                                                                                                                                                |

How the stubs are typed, and the rules they follow:

- **Typed from the spec.** Every body is a `RestResponse*` model of `src/api/generated` (built from
  `openapi-spec.yaml` by `pnpm gen:api`) and every helper takes the generated models as parameters, so
  a renamed or retyped field breaks `tsc` instead of rendering nothing. Enums (`Severity`, `ScanStatus`,
  `RepoType`) come from the same models.
- **Register before navigating.** `SecurityScanSupportService` reads `supported-repo-types` once per SPA
  load; a list asks for its summary as soon as it renders. To flip an answer, stub again and `reload()`
  (the newest route for a URL wins). Stubs are idempotent (the answer depends on the request and on the
  state object the test passed in, never on a call count); a handle counts calls only for assertions.
- **The scanner is a script the test drives.** `ScanScript` holds one version's scans (newest first);
  `setStatus()` moves the newest one Pending, Queued, Running, Completed or Failed, `rescan()` adds one
  (what `POST .../scan` does). The scan section polls `GET /api/repos/{repo}/scans/{id}` every 3 s while a
  scan is unfinished, so a test flips a status and then waits, bounded (15 s), for the panel to show it:
  web-first assertions and `expect.poll`, never a fixed sleep. The overview's counters are the newest
  COMPLETED scan's, the scan's `status` is the newest scan's, and a scan reports findings only once it is
  COMPLETED (the contract in `openapi-spec.yaml`).
- **Two things are the stub's own assumptions**, not the backend's: `stubSecurityScans` filters
  `repoName` as a case-insensitive substring and orders newest first, and findings sort by severity rank
  (Critical first for `ASC`). What a test asserts about them is the request the panel sent
  (`handle.last().searchParams`) and the rows it drew.
- **What is real.** The repositories and packages (raw-HTTP seeded), the routes the rows navigate to (a
  `/security` row and a modal's recent-scan row must land on the page the protocol descriptor names, at
  `#security`), and, for SEC-02c, the settings: the PUT goes to the backend and the test reads the stored
  value back.
- **The sidebar Security link does not need a scanner**: it shows for every admin (`isAdmin` only), and
  `/security` then shows its empty states with a type filter that offers only `ALL`.

### Scanner stack (RPS-1270): the real scanner path, offline and fast

The default stack has `SECURITY_SCANNER=disabled`, so the specs above stub the scanner calls in the
browser. SEC-01 proves the wiring instead: an **opt-in overlay** starts a deterministic **stub of
`repsy-scanner-trivy`** and Repsy with the scanner enabled, so the real backend-to-scanner path (the
submit, the polling, the scan states, the stored findings, every badge and page that shows them) runs
with no Trivy and no vulnerability database download. The stub was chosen over the real Trivy
container because a scan then takes 2 seconds instead of minutes, the findings are known in advance,
and a failed or refused scan can be produced on demand; the backend's Trivy client itself is covered
by the backend's own ITs.

| Cost                  | Real `repsy-scanner-trivy` (not used)       | The stub                                |
| --------------------- | ------------------------------------------- | --------------------------------------- |
| First start           | image pull + Trivy DB download (minutes)    | a tiny Node image, seconds              |
| One scan              | seconds to minutes, depends on the artifact | 2 s by default, a few seconds on demand |
| Findings              | whatever the DB says today                  | fixed by the package name               |
| Failed / refused scan | cannot be produced                          | by the package name                     |

The stack does not use the published scanner image (`repo.repsy.io/repsy/os/repsy-scanner-trivy`, released
with every Repsy version since RPS-1400) for the same reasons, and the stub is a deliberate, permanent choice
rather than a placeholder: the leg has to be offline, fast and able to produce failures. The published image
is therefore not exercised by any e2e leg; its build is the only thing the release workflow checks.

```bash
./run.sh local up --scanner          # (or REPSY_E2E_SCANNER=1) postgres + Repsy + the stub scanner; add --h2 for H2
REPSY_UI_OPT_IN=scanner ./run.sh test --protocol ui --grep @scanner       # with REPSY_E2E_SCANNER=1 the opt-in is implied
./run.sh local down --scanner        # give down the same flags as up
```

What that starts, and what it does not change:

- `docker-compose.stack-scanner.yml` is an **overlay**, passed as a second `-f` after
  `docker-compose.stack.yml` (or `-stack-h2.yml`): it adds the `scanner-stub` service (built from
  `runners/scanner-stub.Dockerfile`, published on `127.0.0.1:${REPSY_E2E_SCANNER_PORT:-8090}`, which `run.sh` moves by the port offset) and sets
  `SECURITY_SCANNER=enabled`, `TRIVY_SCANNER_BASE_URL=http://scanner-stub:8090`, `TRIVY_SCANNER_API_KEY`
  and `TRIVY_POLL_INTERVAL_MS=1000` on `repsy`. It is an overlay and not a compose `profile` because a
  profile cannot change the environment of `repsy`, which the scanner needs. The default stack file,
  the H2 stack file and every existing suite are unchanged: `docker compose config` of either stack
  file is byte-identical with and without this change, and nothing starts a scanner unless a command
  passes the overlay.
- What a workflow (or a per-agent stack) runs is exactly what `run.sh` runs:
  `docker compose -p <project> -f docker-compose.stack.yml -f docker-compose.stack-scanner.yml [-f <override>] up -d --wait --build`,
  then `REPSY_UI_OPT_IN=scanner ./run.sh test --protocol ui --grep @scanner` with `REPSY_E2E_SCANNER_PORT`
  (and `REPSY_SCANNER_STUB_URL`) pointing at the published port when it is not 8090.
- The `@scanner` specs (`tests/ui/security-real/`) **skip themselves** unless `REPSY_UI_OPT_IN` contains
  `scanner` (`skipUnlessScannerOptedIn()`), so the default `--protocol ui` run reports them as skipped.
  Opted in on a stack without the scanner they **fail** with a message that says how to start it
  (the `scanner` fixture checks the stub's `/health` and `GET /api/security/supported-repo-types`).
- On the scanner stack run only `--grep @scanner`: the `@mocked` specs of RPS-1259 assume the scanner is
  off, and a few of them read the real, unscanned state of the stack.

The stub (`src/stubs/scanner/`, Node's own type stripping, no dependencies) speaks the contract of
`repsy-scanner-trivy` (`ScanController`, `ApiKeyAuthFilter`): `GET /health`; `POST /scan` (multipart
`scanId`, `repoType`, `artifactName`, `artifactVersion` and a `file` part, or `dockerImageReference`
for Docker) answering `{"scanId","status":"QUEUED"}`; `GET /scan/{scanId}` answering `QUEUED`,
`RUNNING`, `COMPLETED` (with `result.findings`) or `FAILED` (with `errorMessage`), 404 for an unknown
job; `POST /advisories` (RPS-1610, RPS-1613: the synchronous lookup of name/version pairs an `npm audit` makes
Repsy ask, `{"ecosystem":"npm","packages":[{"name","version"}]}` answered `{"dbUpdatedAt","scannerVersion",
"findings"}`, with the scanner's own checks: 400 for a malformed request, 413 above 20,000 pairs or 10 MiB, 415 for
a body that is not JSON; what it finds is scripted, see "Advisory lookup" below); the `X-Scanner-Api-Key`
header on everything but `/health`. Its unit tests are
`tests/skeleton/scanner-stub.spec.ts` (run in the `skeleton` runner, no stack needed).

**What a scan reports is decided by the artifact's name and version**, which are all the backend sends
(never the repo name): they are lower-cased and searched for these whole-word tokens
(`scanPackageName()` in `src/ui/scanner-fixtures.ts` builds a valid name per protocol around one):

| Token                | Effect                                                                        |
| -------------------- | ----------------------------------------------------------------------------- |
| none, or `clean`     | completes with no findings                                                    |
| `vuln-critical`      | 2 CRITICAL + 1 HIGH                                                           |
| `vuln-high`          | 2 HIGH + 1 MEDIUM                                                             |
| `vuln-medium`        | 1 MEDIUM                                                                      |
| `vuln-low`           | 1 LOW                                                                         |
| `vuln-mixed`         | 1 each of CRITICAL, HIGH, MEDIUM, LOW, UNKNOWN                                |
| `vuln-many`          | 12 findings (2 C, 3 H, 4 M, 2 L, 1 U): two pages of the findings table        |
| `fail`               | the job ends FAILED with `stub scanner: simulated scan failure`               |
| `unavailable`        | `POST /scan` is refused with 503: the scan is FAILED and never became a job   |
| `slow`               | `submit5 queue6 run6`: Waiting, Queued and Scanning each last several seconds |
| `submit<N>`          | the submit answer is held N s (the backend's scan is PENDING, shown Waiting)  |
| `queue<N>`, `run<N>` | the job stays QUEUED / RUNNING for N s (default 1 s each)                     |

Several `vuln-*` tokens: the first row above wins. `unavailable` beats `fail` beats findings; explicit
timings beat `slow`; `submit` is capped at 8 s (the backend gives up on a submit after 10 s), the
others at 120 s. Findings are fixed too: the n-th finding of a severity is always
`CVE-2099-<rank><nnn>` (CRITICAL `1001`, `1002`; HIGH `2001` ...) in package `stub-lib-<severity>-<n>`,
so a test can name the exact row (rows of one severity are ordered by a random finding id, so compare a
severity's block as a set). `rules.ts` is the single definition; `tests/skeleton/scanner-stub.spec.ts`
pins the table.

**Control API**, for what a name cannot say (`ScannerStubClient`, `src/stubs/scanner/client.ts`, the
`scanner` fixture): behind the same API key, and published on loopback only, it lets a test read what the
backend handed the scanner and override one artifact's result.

| Call                                         | Effect                                                                                                                                                                                                                                                                                                                                                    |
| -------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `GET /control/calls[?artifactName=]`         | every `POST /scan` seen: scan id, type, name, version, file name and size (or the Docker reference), accepted or refused                                                                                                                                                                                                                                  |
| `PUT /control/scripts`                       | `{artifactName, script: {submitSeconds, queueSeconds, runSeconds, outcome, findings: [severity or {severity, packageName?, packageVersion?, cveId?, description?}...], errorMessage}}`: every later scan of that exact name follows it. A finding given as an object can name the package (and version) it is on, see "Wire clients on the scanner stack" |
| `DELETE /control/scripts[?artifactName=]`    | drops one script or all                                                                                                                                                                                                                                                                                                                                   |
| `PUT /control/advisories`                    | `{packageName, script: {outcome, findings: [{version, severity, cveId?, description?}...]}}`: how `POST /advisories` answers the pairs of that exact package name, see "Advisory lookup"                                                                                                                                                                  |
| `DELETE /control/advisories[?packageName=]`  | drops one advisory script or all                                                                                                                                                                                                                                                                                                                          |
| `GET /control/advisory-calls[?packageName=]` | every `POST /advisories` seen (its distinct pairs, how it was answered, how many findings it carried), filtered to the lookups that asked about a name                                                                                                                                                                                                    |
| `POST /control/reset`                        | forgets scripts (advisory ones too), calls and jobs (a running scan then reads as "job lost"): never from a test that runs beside others                                                                                                                                                                                                                  |

Tests are independent because every name carries the test's run id, so a script or a `calls` filter only
ever touches its own package. `SCANNER_STUB_CONTROL=disabled` turns `/control` off.

What `tests/ui/security-real/` covers (20 tests, all `@scanner`, nothing stubbed in the browser):

| File                    | What it checks                                                                                                                                                                                                                                                                |
| ----------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `scan-flow.spec.ts`     | per protocol (maven, npm, pypi, docker): the scanner received the artifact (file, or the Docker reference), the stored scan carries the stub's version, the scan section, the exact findings, and the version, package and repo badges. Also Clean, and twelve findings paged |
| `scan-states.spec.ts`   | Waiting, Queued, Scanning, Completed on screen while the panel polls; `Scanning...` badges on the three lists until done; a Docker scan                                                                                                                                       |
| `scan-failures.spec.ts` | a failed scan (Failed, badge `Scan failed`, the scanner's message stored), a refused submit (503), Re-scan after a failure, Re-scan of a clean version with the old result kept until the new one completes, the history                                                      |
| `scan-settings.spec.ts` | the settings section exists exactly for the supported types (the backend's own answer), off means a push is not scanned and on means it is, Scan Now works either way                                                                                                         |
| `security-page.spec.ts` | `/security` for one repo (rows, outcomes, severity and type filters, row navigation), the distribution card equals the backend's summary, the dashboard's Security Overview equals the backend's count                                                                        |

A run of the whole `@scanner` set takes about two and a half minutes with two workers.

#### Wire clients on the scanner stack (RPS-1484)

The `@scanner` specs are not only the ui runner's. The runners with a real client publish a package and
read what the scanner made of it, on the same stack (`REPSY_E2E_SCANNER=1 ./run.sh local up`, then
`REPSY_E2E_SCANNER=1 ./run.sh test --protocol <runner> --grep @scanner`; `run.sh test` gives every runner the
opt-in, and `docker-compose.runners.yml` gives every runner the stub's control URL and key,
`REPSY_SCANNER_STUB_URL` / `REPSY_SCANNER_API_KEY`). Their `test` is `src/scenarios/scanner-fixtures.ts`
(the scenario suite's fixtures plus the `scanner` client, no browser); the ui runner keeps its own.

| Spec                                                    | Client                     | What it proves                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| ------------------------------------------------------- | -------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `tests/npm-clients/matrix/audit-scanner.spec.ts`        | npm, pnpm, yarn berry, bun | `lib@1.0.0` published with a scripted HIGH finding on itself, `lib@2.0.0` published clean. `audit` of a `1.0.0` consumer exits non-zero and reports the advisory (severity `high`, title `CVE-2099-7001: Prototype pollution in lib`, the finding's url, vulnerable version `1.0.0`) in the client's own report; a threshold above `high` exits 0; a `2.0.0` consumer audits clean with exit 0. Every client asks `POST /<repo>/-/npm/v1/security/advisories/bulk` (pnpm too) with its token, once per audit. npm alone also flips the repository scan setting: off reports nothing, on reports the advisory again                                                                        |
| `tests/npm-clients/matrix/audit-lookup-scanner.spec.ts` | npm, pnpm                  | the audit of pairs the repository does NOT store, from the stub's scripted `POST /advisories` (RPS-1613, "Advisory lookup"): a pair stored nowhere is reported (severity, title, url, vulnerable version) and another version of the name is not; a finding the stored scan and the lookup both report is listed once, beside one only the lookup knows; with the lookup down (503, 504, a body that is not JSON) the audit is answered from the stored findings alone with the same exit code and no error, and a lookup-only pair audits clean with exit 0; with the repository's scan setting off nothing is reported and the stub records no lookup, on again it is asked and reports |
| `tests/maven/scanner.spec.ts`                           | `mvn deploy`               | one scan per deploy, of `groupId:artifactId` and the version, with the jar as the file; the panel API holds the COMPLETED scan and its findings                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| `tests/pypi/scanner.spec.ts`                            | `twine upload`             | one scan of the name and version, with the wheel as the file; the panel API holds the scan and its findings                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| `tests/helm/scanner.spec.ts` (RPS-1719)                 | `helm push`                | one scan of the chart name and version, with the chart `.tgz` as the file; the panel API holds the scan and its findings                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| `tests/docker/scanner.spec.ts`                          | `crane push`               | the scanner gets no file but the image reference `<registry>/<repo>/<image>:<tag>` and a registry token; the panel API holds the scan and its findings                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |

The audit needs the stub to name the published package: Repsy matches an advisory on the finding's package
name and version (`NpmAdvisorySource`), and the stub's own findings are made-up `stub-lib-*` packages. So
a script's `findings` may hold `{severity, packageName, packageVersion, cveId, description}` (only the
severity is required; the rest keep the defaults above), and the spec registers one for the exact name it
is about to publish (`scanner.script(name, {findings: [{severity: 'HIGH', packageName: name, packageVersion:
'1.0.0'}]})`). The finding's description is the advisory's title.

Client differences the audit spec pins (probed live): `npm audit --audit-level=critical` still prints the
high advisory but exits 0; `pnpm audit --audit-level critical` prints none; `yarn npm audit --severity
critical` prints `No audit suggestions`; `bun audit --json --audit-level=critical` still lists the advisory
and exits 1 (the flag only takes effect in text mode, so the spec runs bun's threshold in text mode).
Berry's JSON report is empty, so its advisory is read from its own text report.

**Advisory lookup (RPS-1613).** `npm audit` reports what the scanner's database knows about the pairs the
audit sends, stored in the repository or not (`README.md` "Auditing npm packages", RPS-1612), so the stub answers
`POST /advisories` too, from a script per package name: `scanner.advisories(name, {findings: [{version,
severity, cveId?, description?}], outcome})` (`src/stubs/scanner/advisories.ts`). A pair no script mentions has no
advisory (an unrelated audit finds nothing), and a finding is on the exact pair it was scripted for. `outcome` is
`ok` (default), `unavailable` (503, as while a scan holds the database), `timeout` (504) or `garbled` (200 with a
body that is not JSON); a failing script fails every request that names its package. `scanner.advisoryCalls(name)`
returns the lookups that asked about a name, which is how a spec proves that Repsy did, or did not, ask. The
request checks mirror the real service (400, 413, 415), and `src/stubs/scanner/contract.ts` holds the same cases
against the real scanner (`@trivy`), so the two cannot drift. The consumers of `audit-lookup-scanner.spec.ts` have
a lockfile and nothing installed (`renderLockfileOnlyConsumer`, `src/clients/npm-family/audit-drivers.ts`, which
also holds the report parsers `audit-scanner.spec.ts` shares), so the audited pair exists in no registry; npm and
pnpm are the clients that audit a lockfile they can write by hand, yarn berry and bun (their own lockfile formats)
stay with the stored-findings spec. Not covered: the lookup of more than 20,000 pairs (five requests, a backend
unit test), a lookup that takes longer than `TRIVY_REQUEST_TIMEOUT_SECONDS`, and the scanner being unreachable
(the stub always answers).

The Docker, Maven, PyPI and Helm specs script a finding list by name (`SCRIPTED_SEVERITIES`) because the
catalog's names carry no directive. The scanner leg of the nightly runs `ui`, `npm-clients`, `docker`, `maven`
and `pypi` (RPS-1719's `tests/helm/scanner.spec.ts` is not in that workflow list yet — CI wiring is out of
scope for that story, see its ticket);
its step "Check the opt-in specs ran" fails a runner that skipped or ran nothing.

### Real scanner stack (RPS-1484): `repsy-scanner-trivy` itself, once

The stub scanner above stands in for `repsy-scanner-trivy`, so nothing but a mirror of its contract keeps the two
alike. `./run.sh local up --trivy` (or `REPSY_E2E_TRIVY=1`, `docker-compose.stack-trivy.yml`) runs the REAL
service instead: the image built from the repository root with `repsy-scanner-trivy/Dockerfile` (Trivy 0.66 inside), started with
`SCANNER_API_KEY` (`REPSY_SCANNER_API_KEY`, default `e2e-scanner-key`, the same value the backend gets as
`TRIVY_SCANNER_API_KEY`), and Repsy with `SECURITY_SCANNER=enabled`, `TRIVY_SCANNER_BASE_URL=http://scanner-trivy:8090`,
`DOCKER_INTERNAL_REGISTRY_BASE_URL=http://repsy:9090` (so the scanner can pull a Docker image from Repsy over the
compose network, plain http, hence `--insecure`) and `TRIVY_MAX_SCAN_DURATION_SECONDS=900` (default 330). It is an
alternative to `--scanner`, never combined with it (`run.sh` refuses the pair): both publish the scanner port
(`REPSY_E2E_SCANNER_PORT`, 8090 + offset) and set the backend's scanner URL. The `@scanner` specs need the stub's
`/control` API and do not run on it.

The scanner scans what an artifact contains, bundled only: it runs `trivy rootfs`, which reads installed packages and not lock files or declared dependencies, so a spec that expects a finding must bundle the vulnerable package (README "Vulnerability Scanning" in the repository root, "What a scan covers").

```bash
export REPSY_E2E_PROJECT=rps-1484 REPSY_E2E_PORT_OFFSET=900   # optional, "Parallel stacks"
./run.sh local up --trivy          # about 3 minutes on a cold cache (network needed, see below)
REPSY_E2E_TRIVY=1 ./run.sh test --protocol api --grep @trivy
./run.sh local down --trivy        # keeps the trivy-cache volume; `docker compose ... down -v` drops it
```

**The network.** Trivy keeps its vulnerability databases (the general one and the Java one, about 1.4 GB on disk) in
the `trivy-cache` volume of the compose project and downloads them from `ghcr.io` (falling back to `mirror.gcr.io`)
when the scanner starts. The scanner holds its readiness (`/actuator/health/readiness`) until that is done, so
`local up --wait` returns when the first scan can run (about 2 minutes of the 3), and the spec waits for readiness
too (5 minutes at most, its message names the download). A download that keeps failing does not stop the scanner from
starting: its first scan retries (5 attempts, 5 s doubling) and then ends FAILED with Trivy's own message. **A red leg
whose failure reads `scan failed: trivy exited with code 1: ... FATAL ... failed to download vulnerability DB: OCI
artifact error ... connection refused / unexpected status code / toomanyrequests` is the registry not answering (a
network hiccup or a rate limit), not a Repsy fault: run the leg again. `TRIVY_DB_REPOSITORY` and
`TRIVY_JAVA_DB_REPOSITORY` of the scanner point it at a mirror** (the overlay passes both through from the environment of
`local up`, and keeps the scanner's own defaults when they are unset; the nightly reads the repository variables
`E2E_TRIVY_DB_REPOSITORY` and `E2E_TRIVY_JAVA_DB_REPOSITORY`, "CI"). The contract spec retries once for exactly this
reason (`test.describe.configure({ retries: 1 })`, the one place of the `api` project that does).

`tests/api/trivy-contract.spec.ts` (`@trivy`, opt-in `trivy`, the `api` runner, 20 tests):

- **The contract cases the stub is held to as well** (`src/stubs/scanner/contract.ts`, run by this spec against the real
  scanner and by `tests/skeleton/scanner-stub.spec.ts` against the stub): `GET /health` needs no key; a call without
  the right key is a 401 `{"message":"unauthorized"}`; a submit without a required field, or with an empty or missing
  file, is a 400 (the empty-file one with `{"message":"file must not be empty"}`) and makes no job; a body that is not
  multipart is a 415; an unknown scan id is a 404 `{"message":"No scan job found for scanId: <id>"}`; an accepted scan
  is `{"scanId","status":"QUEUED"}`, every answer has the job shape (`scanId`, `status`, `result`, `errorMessage`),
  and it ends COMPLETED with a `findings` list. The text of a 400/415 body is Spring's, and differs, so it is not compared.
  The first run of this list found two drifts, now fixed in the stub: the 404 message and the 415 for a body that is not
  multipart (the stub said 400). A third, the text of the 400 of a missing field (the stub had a message, the real one
  has none of its own), is why 400 bodies are not compared. Four more cases (RPS-1613) hold `POST /advisories` to the
  same list: a 401 without the key; a 415 for a body that is not JSON; a 400 with a `message` for a JSON syntax error,
  an empty body, another or no ecosystem, no list, a blank, slashed, scope-only or over-long (215) name, a blank or
  over-long (257) version, a control character and a null pair; a 413 for 20,001 pairs and for a body of 10 MiB and a
  byte, while exactly 20,000 pairs is not refused; and a 200 `{dbUpdatedAt, scannerVersion, findings}` for an empty list
  and for a pair the database knows nothing of (`left-pad@1.3.0`). What a lookup FINDS is not common to the two (Trivy's
  database against a script), so it is in the next item and in the stub leg.
- **The status and the advisory lookup** (RPS-1610, RPS-1611; contract in `repsy-scanner-trivy/README.md`, 4 tests; the
  stub's counterpart of what it finds is scripted, "Advisory lookup" above): `GET /status` is a 401 without the key and reports `trivyVersion` and the
  database dates with it (`/health` still says only `{"status":"ok"}`); `POST /advisories` is a 401 without the key and a
  400 for another ecosystem, no list, an empty name or a name with a second `/`; a pair that is stored nowhere is looked
  up in Trivy's own database (`lodash@4.17.20` has `CVE-2021-23337`, `@babel/traverse@7.20.0` is found under its scoped
  name, `left-pad@1.3.0` and `lodash@latest` have nothing), with the `dbUpdatedAt` of `/status` in the answer; an empty
  list is answered without a lookup. A lookup that answers 503 (a scan holds the database at that moment, the scanner
  cannot share it, see its README) is repeated for up to a minute.
- **A real `npm audit` through Repsy** (RPS-1613, 1 test): a project whose lockfile pins `lodash@4.17.20` (a
  `package-lock.json` written by hand, nothing installed) is audited with the real `npm` client against an empty Repsy npm
  repository, so the pair is stored nowhere and was never scanned; the audit exits non-zero and its report holds
  `CVE-2021-23337` (`high`, vulnerable version `4.17.20`, a reference url) on `lodash`, which can only come from the lookup
  in Trivy's database through Repsy's `POST /advisories` call. The audit is repeated (up to 90 s) while it does not report
  it, because the lookup is best-effort: a scan holding the database makes the scanner answer 503 and Repsy then answers
  from the stored findings alone. npm only: the `api` runner has the base image's `npm`, not the other clients of the
  `npm-clients` runner (the stub leg runs npm and pnpm).
- **A real scan, directly**: a tarball that bundles `lodash@4.17.20` ends COMPLETED, every finding has the fields of
  `ScannerFinding` in the service's order, and `CVE-2021-23337` is HIGH, fixed in 4.17.21.
- **A real scan through Repsy, npm**: the same tarball published to an npm repository; the panel's
  `listVersionScans` shows a COMPLETED scan (HIGH, scanner `trivy`, its `major.minor.patch` version) whose findings hold that CVE.
- **A real scan through Repsy, Docker, by reference**: an image pushed with raw HTTP whose one layer holds
  `app/node_modules/lodash/package.json`; the scanner pulls it from `repsy:9090/<repo>/<image>:<tag>` with the
  registry token the backend gives it, and the same CVE is in the panel.

What the probes showed (Trivy 0.66.0), so the spec is built the way it is:

- The scanner runs `trivy rootfs` on the extracted tarball. It reads the **installed** packages (a `node_modules/*/package.json`),
  **not lockfiles**: a `package-lock.json` in the tarball that pins `lodash@4.17.20` finds nothing (COMPLETED, no findings),
  and neither does a `package.json` that only declares the dependency. So the npm scan sees a vulnerable dependency
  only when the package bundles it.
- Trivy's JSON has no `Trivy` object, so the scanner reads `scannerVersion` from the binary instead (`trivy version --format json`,
  once, cached; RPS-1578). A real scan reports the Trivy release (`0.66.0`, the `TRIVY_VERSION` of the scanner Dockerfile) and
  `scannerName: trivy`; the spec asserts a `major.minor.patch` version that is not the stub's.

The trivy leg of the nightly runs this spec (`api` runner, `--grep @trivy`, the step "Check the opt-in specs ran"
fails it when the spec skipped) and takes 45 minutes at most: the scanner image is built on the runner (a Maven build,
about 3 minutes) and the databases downloaded (about 2).

## Running

```bash
./run.sh local up            # starts postgres:18 + Repsy (built from the repo root Dockerfile on every
                              # `up`, so a stale repsy-os-e2e:local is never reused; the layer cache
                              # keeps an unchanged rebuild fast. Set REPSY_IMAGE to test a published
                              # image instead: that one is not built)
./run.sh test                # runs the "skeleton" runner container against it
./run.sh test --protocol maven
./run.sh test --protocol npm
./run.sh test --protocol cargo
./run.sh test --protocol nuget
./run.sh test --protocol docker
./run.sh test --protocol helm   # runs BOTH Helm modes (OCI + classic/ChartMuseum) from one runner
./run.sh test --protocol pypi
./run.sh test --protocol go
./run.sh test --protocol ruby
./run.sh test --protocol stack  # docker-exec cases against the local stack's Repsy container (see "Stack runner")
./run.sh test --protocol ui     # the panel UI suite in headless Chromium (see "UI suite")
./run.sh test --protocol skeleton,maven,npm,cargo,nuget,docker,helm,pypi,go,ruby
./run.sh test --grep '@smoke'
./run.sh test -b             # rebuild the runner image(s) first (Dockerfile/lockfile changed)
./run.sh local down
./run.sh sweep               # deletes e2e-* leftovers older than 24h; --hours N or --all

./run.sh local up --h2       # starts the H2 profile instead: Repsy alone, embedded H2, no postgres
                              # (same ports, so stop the postgres profile first if it is up)
REPSY_E2E_PROJECT=mine REPSY_E2E_PORT_OFFSET=100 ./run.sh local up   # a private stack next to the
                              # default one: see "Parallel stacks" (give the same to test/sweep/down)
./run.sh test --protocol skeleton,maven,npm,cargo,nuget,docker,helm,pypi,go,ruby --grep '@smoke'
./run.sh test --protocol maven   # one full catalog against H2 -- see "Stack profiles" above
./run.sh local ps --h2       # the stack's containers ("local logs --h2" prints their logs)
./run.sh local down --h2
```

`run.sh test` accepts `--target local|remote|ci` and `--protocol a,b` (a comma-separated list of
runner services: `skeleton`, `maven`, `npm`, `cargo`, `nuget`, `docker`, `helm`, `pypi`, `go`,
`ruby`, `stack`, `ui`) — identically whichever stack profile is up (see "Stack profiles (postgres and H2)" above).
Reports land under `e2e/test-results/` (JUnit
XML) and
`e2e/playwright-report/` (HTML) — one `run.sh test` invocation covering several `--protocol` services
overwrites that JUnit file per service, so diff/compare a single protocol's run in isolation
(`--protocol maven` alone) rather than a combined one if you need its own report.

`run.sh` creates `e2e/test-results/` and `e2e/playwright-report/` itself, as the invoking user, before
any subcommand that starts a runner container (`test` and `sweep`; any new one must do the same via
`ensure_runner_dirs`). The runners bind-mount both directories, and Docker would otherwise create a
missing one as root, so the next runner (which runs as your uid) fails with `EACCES` writing its
reports. If you already have root-owned ones from an older checkout, remove them once
(`sudo rm -r test-results playwright-report`).

Editing a test, a file under `src/`, or the openapi spec needs no image rebuild: both are
bind-mounted into the runner container, which regenerates the API client on start when the spec changed
(a stamp, see "The generated client"). Only a
change to `runners/base.Dockerfile` or `pnpm-lock.yaml` needs `-b`.

The runner container runs as the invoking host user, not root (`docker-compose.runners.yml`'s
`user:`, fed by `run.sh`'s `HOST_UID`/`HOST_GID`), so the regenerated API client and test reports
come out owned by that user on the host, not root. `entrypoint.sh` calls the installed binaries
directly (`node_modules/.bin/...`) rather than through `pnpm run`/`pnpm exec`: pnpm's script runner
re-verifies `node_modules` against its store on every invocation, which fails under that non-root,
host-matching uid even though the packages themselves only need to be read.

## Runner images and pins (RPS-1597)

A green run has to mean the same thing tomorrow, so a runner image is built from bytes a reviewer can name: what
a tag or a URL resolves to today must not be able to change under a build without failing it. One policy for
every client of every `runners/*.Dockerfile`; `docker-compose.runners.yml` (`build.args`) is the single source of
the values and `runners/bump-pins.sh` keeps them fresh.

| What the runner gets                                                                                     | How it is pinned                                                                                                                                                                                                                                         | Where                                                                                                                                                                                                                                                                     |
| -------------------------------------------------------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| a release binary or tarball (regctl, oras, helm, Temurin, Maven, Gradle, sbt, Ant, Ivy)                  | version ARG + a checksum in this repository (per arch where the file is), `sha256sum -c`/`sha512sum -c` fails the build on a mismatch. Never a checksum fetched from the host that serves the file, never `latest`                                       | `REGCTL_`/`ORAS_`/`HELM_SHA256_AMD64`/`_ARM64`, `TEMURIN_SHA256` (x64 only, as before), `MAVEN_SHA512`, `GRADLE_SHA256`, `ANT_SHA512`, `ANT_LAUNCHER_SHA512`, `IVY_SHA512`; `SBT_SHA256` lives in `maven.Dockerfile` (with `runners/sbt-warmup/project/build.properties`) |
| a toolchain copied out of an image (crane, Go, Rust, .NET, CPython, uv, Ruby, bun, deno, the docker CLI) | `FROM <image>:<tag>@sha256:<digest>`: the tag says what a human means, the digest of the multi-arch LIST (so arm64 builds keep working) is what is pulled. The `--version` checks after the copy stay                                                    | `*_IMAGE_DIGEST` args, no default in the Dockerfile on purpose: a build without one fails                                                                                                                                                                                 |
| skopeo (a source build: it publishes no binary)                                                          | the tag AND its commit: the build fails unless `git rev-parse HEAD` is `SKOPEO_COMMIT`; it compiles with `GOFLAGS=-mod=vendor GOPROXY=off GOTOOLCHAIN=local` from skopeo's own `vendor/`, so nothing is fetched                                          | `SKOPEO_VERSION`, `SKOPEO_COMMIT`, `docker.Dockerfile`                                                                                                                                                                                                                    |
| a client installed from npm (pnpm, yarn classic, yarn berry) or PyPI (pip, twine)                        | an exact version; the registry verifies integrity. No content pin: accepted as is                                                                                                                                                                        | `PNPM_CLIENT_VERSION`, `YARN_*`, `PIP_VERSION`, `TWINE_VERSION`                                                                                                                                                                                                           |
| the Helm `cm-push` plugin                                                                                | an exact version, installed with `--verify=false`: the plugin publishes no signature or checksum for its release. **The one client whose bytes are not pinned**; an in-repo checksum of its per-arch tarball is the way to close it if that ever matters | `HELM_PUSH_VERSION`                                                                                                                                                                                                                                                       |

**What floats on purpose** (none of it is a client under test, or it is one a moving base decides):

- `node:24-bookworm-slim`, the base of every runner (the harness itself), and with it **npm**, the baseline client
  of the npm runners (`tests/npm-clients/versions.spec.ts` asserts its major, 11, not its exact version), and
  Debian's own packages installed with `apt` (`curl`, `gpg` 2.2 for the signed-deploy specs, `git`, `gcc`, the
  libraries the copied toolchains link against). The `debian:bookworm-slim` download stages of `docker.Dockerfile`
  and `helm.Dockerfile` only fetch a file that is then checked against its checksum, so they float too.
- The harness's own `pnpm` (an exact version, `pnpm@12.5.1`, matching `pnpm-lock.yaml`) and the transitive
  dependencies of pip, twine and the npm-installed clients, which their registries resolve.
- Whatever a client downloads at run time from the internet (Maven and Gradle plugins from Maven Central, the
  Scala compilers sbt resolves at build time, Playwright's Chromium in the `ui` runner, whose version follows
  `pnpm-lock.yaml`).

A floating part re-resolves whenever the image is rebuilt from scratch, which is what every nightly run does (a
fresh GitHub runner has no layer cache): **when one of them breaks something, the nightly (`e2e-nightly.yml`)
is what tells you**, on the `wire` leg of the runner concerned. Locally a cached image keeps the old bytes until
`./run.sh test --protocol <p> -b`.

### Bumping a client

1. Change the version arg in `docker-compose.runners.yml` (`*_VERSION`). A Dockerfile default (`ARG X_VERSION=`)
   that repeats it is changed with it; the digests and checksums have no Dockerfile default.
2. `runners/bump-pins.sh --write` re-resolves every pin for the versions now in the file (image digests with
   `docker buildx imagetools inspect`, checksums from the publisher's checksum file, skopeo's commit from
   `git ls-remote <tag>^{}`, regctl's by hashing the release binary) and rewrites what differs. Read
   `git diff`: for a new checksum the version and the checksum must move together; a digest that moved WITHOUT
   a version change means a tag was re-published, and taking it is a decision.
3. `./run.sh test --protocol <runner> -b --grep @smoke`, then the full runner if the client's behaviour is
   what the suite pins (`--version` checks in the Dockerfile and `tests/npm-clients/versions.spec.ts` must
   agree with the new version; `src/clients/helm.ts` and `src/packages/maven/plugin-pom.template.xml` name
   Helm's and Maven's versions in comments and fixtures).
4. `runners/bump-pins.sh` with no argument prints `ok`/`DIFFERS` per pin and exits 1 when anything differs. Run
   it now and then without touching a version: it answers "was a tag I pin moved or an image re-published?".
   It talks to public registries only (anonymous Docker Hub pulls are rate limited: `429` is reported as an
   error, never as an ok), needs `docker buildx`, `curl` and `git`, and fails when a Dockerfile uses a digest arg
   that compose does not set, when two services disagree on a repeated value (`TEMURIN_*`, `MAVEN_*`,
   `GO_*`, `CRANE_*`: the `stack` and `maven` runners, the `docker` and `go` runners), or when a pin has no
   resolver, so a new pin cannot be added without a way to keep it fresh.

Dependabot cannot do this: its Docker ecosystem does not read a `FROM` line that is built from `ARG`s, and the
checksums are not dependencies to it. Nothing here adds a PR check; the script is run by whoever bumps a client.

## CI

`.github/workflows/e2e-nightly.yml` ("E2E Nightly") runs this harness on GitHub Actions: the panel UI
suite, the wire-level protocol runners, the embedded-H2 smoke run plus one rotating full catalog on H2, and
the scanner-stub UI specs, the real-scanner contract spec and the `@smoke` of every client over Repsy's own TLS. **It runs nightly (01:23 UTC)
and on demand only, by the product owner's decision (RPS-1260): it has no `pull_request` or
`push` trigger.** PR checks are switched off in this repo on purpose (`pr-checks.yml` is
`workflow_dispatch` only, `AGENTS.md` "Merging to main"), and this workflow is not a required check.

### Triggering it

```bash
gh workflow run e2e-nightly.yml                            # everything, like the nightly run
gh workflow run e2e-nightly.yml -f suite=ui                # one leg: ui | wire | h2 (both H2 legs) | scanner | throttle | limits | cors | browsers | proxy | upgrade (both) | trivy | tls | all
gh workflow run e2e-nightly.yml -f protocol=maven,npm      # only these runners (of the chosen legs)
gh workflow run e2e-nightly.yml -f suite=upgrade -f upgrade_from=26.08.3   # the upgrade legs from another release
gh workflow run e2e-nightly.yml -f suite=h2 -f h2_full=docker   # the full catalog of this runner on H2, not tonight's
gh workflow run e2e-nightly.yml -f grep=@smoke             # a Playwright --grep for every leg
gh workflow run e2e-nightly.yml -f keep_stack_logs=true    # upload the container logs of a green run too
gh workflow run e2e-nightly.yml --ref some-branch -f suite=ui   # a branch (the file must exist there)
gh run watch                                               # follow the run started last
```

`suite=ui` with `protocol=maven` selects nothing and fails the plan job with a message. A scheduled
run is always "everything". `h2_full` names the runner of the `h2-full` leg and applies whatever `protocol`
says; without it the leg takes tonight's runner of the rotation and `protocol` filters it like any other. Only one run is active at a time: see
"Concurrency" below.

### What runs

| Job / leg           | Stack                                       | Runs                                                                                                                                                                                                                                                                                                                                                                                                                                          | Timeout                                                                    |
| ------------------- | ------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | -------------------------------------------------------------------------- |
| `image`             |                                             | builds the Repsy image from the checkout (layer cache) and hands it to the legs as an artifact                                                                                                                                                                                                                                                                                                                                                | 40 min                                                                     |
| `typecheck`         |                                             | `tsc --noEmit` and `eslint .` of this harness against the client generated from `openapi-spec.yaml`, no stack ("UI suite: route stubs typed from the OpenAPI models")                                                                                                                                                                                                                                                                         | 10 min                                                                     |
| `ui`                | PostgreSQL                                  | `--protocol ui`, the whole panel UI suite                                                                                                                                                                                                                                                                                                                                                                                                     | 60 min                                                                     |
| `wire`              | PostgreSQL                                  | `--protocol` `skeleton`, `npm`, `npm-clients`, `cargo`, `nuget`, `docker`, `helm`, `pypi`, `go`, `ruby`, `api`, one `run.sh test` each (RPS-1857: `maven` and `stack` have legs of their own below)                                                                                                                                                                                                                                           | 60 min                                                                     |
| `wire-maven-kotlin` | PostgreSQL                                  | `--protocol maven --grep <MAVEN_KOTLIN>` (the pattern is in the plan job): the Gradle Kotlin DSL family (publish/consume, locking, plugin), the Groovy locking spec and sbt 1.x (`sbt.spec.ts`, RPS-2962), 74 tests (RPS-1857)                                                                                                                                                                                                                | 60 min                                                                     |
| `wire-maven-rest`   | PostgreSQL                                  | `--protocol maven --grep-invert <MAVEN_KOTLIN>`: the rest of the maven catalog (204 tests: Gradle Groovy, sbt 2, plain `mvn`, Ivy, signing). On a runner the two took about 25 and 54 minutes of tests before sbt 1.x moved (RPS-2962); now each is about 40 to 45. The two legs cover the 278 tests exactly once. With the `grep` input set the pair runs as one `wire-maven` leg (one `--grep` cannot carry both the split and the pattern) | 60 min                                                                     |
| `wire-stack`        | PostgreSQL                                  | `--protocol stack`: the cases that restart, crash and recreate the Repsy container                                                                                                                                                                                                                                                                                                                                                            | 30 min                                                                     |
| `browsers`          | PostgreSQL                                  | `ui-firefox`, then `ui-webkit`: `@smoke`, `@tls` (skips here) and A11Y-13 of the UI suite in each engine ("UI suite: Firefox and WebKit"), one runner per browser so a failure names it                                                                                                                                                                                                                                                       | 30 min                                                                     |
| `h2`                | embedded H2 (`docker-compose.stack-h2.yml`) | `@smoke` of every wire runner above; `stack` has no `@smoke` test, so it runs whole (the "Scope decision" above)                                                                                                                                                                                                                                                                                                                              | 90 min                                                                     |
| `h2-ui`             | embedded H2                                 | `--protocol ui`, the WHOLE panel UI suite on H2 ("UI suite: the complete suite on H2")                                                                                                                                                                                                                                                                                                                                                        | 45 min                                                                     |
| `h2-full`           | embedded H2                                 | the WHOLE catalog of one runner per night, rotating over `maven`, `npm`, `npm-clients`, `cargo`, `nuget`, `docker`, `helm`, `pypi`, `go`, `ruby` by date (`ordinal % 10`, UTC); `h2_full` picks another                                                                                                                                                                                                                                       | 90 min                                                                     |
| `scanner`           | PostgreSQL + the stub scanner overlay       | `REPSY_E2E_OPT_IN=scanner`, `--grep @scanner` only, on the `ui` (20 tests, "Scanner stack" above), `npm-clients`, `docker`, `maven` and `pypi` ("Wire clients on the scanner stack") runners, never the whole `ui` suite                                                                                                                                                                                                                      | 60 min                                                                     |
| `throttle`          | PostgreSQL + the auth-throttle overlay      | `REPSY_E2E_OPT_IN=throttle`, `--grep @throttle` on `stack` then `ui` (last), 9 tests, "Auth-throttle leg"                                                                                                                                                                                                                                                                                                                                     | 30 min                                                                     |
| `probe-ban`         | PostgreSQL + the strict probe-ban overlay   | `REPSY_E2E_OPT_IN=probe-ban`, `--grep @smoke` on every protocol runner but `stack` and `api`, and on `ui`, then `--grep @probe-ban` on `stack` (last), "Probe-ban leg": a client the probe ban counts bans the gateway and fails the leg                                                                                                                                                                                                      |
| `sso`               | PostgreSQL + the SSO overlay (Keycloak)     | `REPSY_E2E_OPT_IN=sso`, `--grep @sso` on `ui`, 7 tests, "SSO leg"                                                                                                                                                                                                                                                                                                                                                                             | 30 min                                                                     |
| `encrypted`         | PostgreSQL + the encrypted storage overlay  | `@smoke` of maven, npm, cargo, nuget, docker, helm, pypi, go and ruby, then `REPSY_E2E_OPT_IN=encrypted`, `--grep @encrypted` on `stack`, 7 tests, "Encrypted storage leg"                                                                                                                                                                                                                                                                    | 75 min                                                                     |
| `limits`            | PostgreSQL + the tiny-upload-limit overlay  | `REPSY_E2E_OPT_IN=limits`, `--grep @limits` on `pypi`, `helm`, `nuget`, `ruby`, `cargo`, `go` and `api`, 16 tests, "Size-limit leg"                                                                                                                                                                                                                                                                                                           | 60 min                                                                     |
| `upgrade`           | PostgreSQL + the upgrade overlay            | `REPSY_E2E_OPT_IN=upgrade`, `--grep @upgrade` on `stack`: the previous release, populated, recreated on this image (5 tests, "Upgrade path")                                                                                                                                                                                                                                                                                                  | 30 min                                                                     |
| `upgrade-h2`        | embedded H2 + the upgrade overlay           | the same on the H2 stack                                                                                                                                                                                                                                                                                                                                                                                                                      | 30 min                                                                     |
| `trivy`             | PostgreSQL + the real scanner overlay       | `REPSY_E2E_OPT_IN=trivy`, `--grep @trivy` on `api`, 20 tests, "Real scanner stack": the contract the stub mimics, the status and advisory lookup, one real `npm audit` and one real scan of an npm package and of a Docker image                                                                                                                                                                                                              | 45 min                                                                     |
| `tls`               | PostgreSQL + the TLS overlay                | `REPSY_E2E_OPT_IN=tls` and `REPSY_E2E_TLS=1`, `@smoke` of `skeleton`, `maven`, `npm`, `npm-clients`, `cargo`, `nuget`, `docker`, `helm`, `pypi`, `go`, `ruby` and `api` over Repsy's https listeners ("TLS stack"), and `@smoke                                                                                                                                                                                                               | @tls`of`ui`, `ui-firefox`and`ui-webkit`("The panel over https"); no`stack` | 75 min |
| `proxy`             | PostgreSQL + the reverse proxy overlay      | `REPSY_E2E_OPT_IN=proxy` and `REPSY_E2E_PROXY=1`: `@smoke\|@proxy` of `ui` and `@proxy` of `api` through an nginx that terminates TLS ("Reverse proxy stack"); every case must run                                                                                                                                                                                                                                                            | 45 min                                                                     |

The legs run in parallel on separate runners, each with its own stack; a red leg does not stop the
others. Every leg does the same: load the image (the tag has the run id, `repsy-os-e2e:ci-<run id>`; a leg on the host that built it finds it already there and skips the download and the load, RPS-1857), `./run.sh local up [--h2]` (with `REPSY_IMAGE` set, so
`run.sh` starts the loaded image as it is instead of building), `./run.sh test --target ci --protocol
<runner>` per runner, `./run.sh sweep --all --dry-run` as a **leak check**, a job summary, the
artifacts, and `./run.sh local down`. The leg fails when a runner fails, **or** when the leak check
lists an `e2e-*` repository or user that a run left behind (the dry run always exits 0, so the step
greps its `[dry-run] would delete` lines). `CI=true` reaches EVERY runner (`docker-compose.runners.yml`), which gives
each one `forbidOnly` (a stray `test.only` fails the run instead of silently narrowing it); whether a project also
retries is decided per project ("Retries and flaky tests" below). A test that only passes on its retry does not fail
the leg, but it is visible twice: the step "Flag the tests that needed a retry" turns every such test into a `Flaky
test` warning annotation on the run, and the job summary lists it as a flake candidate. Give each one a ticket; it is
not a pass to ignore.

A leg's default `--grep` can be replaced for single runners: the plan job's `RUNNER_GREP` (`{"stack": ""}` on
`h2`) makes that runner take another pattern, `""` meaning its whole catalog. The `grep` input, when given,
overrides it, being the person's choice.

The `scanner` leg starts the stack with `./run.sh local up --scanner` (Repsy with the scanner enabled plus the
stub of `repsy-scanner-trivy`, built from `runners/scanner-stub.Dockerfile` on the runner) and ignores the
`grep` input: it always runs `@scanner`, because the `@mocked` specs of the plain `ui` leg assume the scanner
is off. The `@scanner` specs skip themselves without the opt-in, and a skipped test is not a failure, so the
step "Check the opt-in specs ran" fails the leg when the `junit.xml` of any of its runners holds no test or any
skipped one; every overlay leg (`matrix.opt_in` set, "Stack overlays") gets that check.

The `upgrade` and `upgrade-h2` legs (two legs, because a leg has one stack and the two databases migrate differently)
start with `./run.sh local up --upgrade [--h2]`: `REPSY_IMAGE` (the loaded image) is the image under test and the
previous release is pulled and started instead; only the `stack` runner runs, `--grep @upgrade`, the `grep` input is
ignored, and `upgrade_from` (default `PREVIOUS_RELEASE`) picks the release. A release whose image cannot be pulled
fails `local up` with a message; a spec that skipped fails the leg ("Upgrade path").

The `throttle` leg is the same with `./run.sh local up --throttle`, the `stack` runner first and the `ui` runner
last (both `--grep @throttle`, `grep` input ignored), and one extra step, "Wait out the throttle window" (12 s):
AUTH-11 leaves the docker gateway's bucket, admin included, locked for the window, and the leak check logs in.

The `probe-ban` leg is the same with `./run.sh local up --probe-ban`: `@smoke` of the protocol runners and of
`ui`, then the `stack` runner LAST with `--grep @probe-ban` (it reads the log of the whole leg). The `grep` input
of the workflow does not apply to this leg (the stack runner takes a pattern of its own). The step "Check the
opt-in specs ran" only demands that `probe-ban.spec.ts` did not skip, as in the `tls` leg (the runners skip
cases of their own).

The `sso` leg is the same with `./run.sh local up --sso` and `--grep @sso` on the `ui` runner alone (the `grep` input
is ignored): the specs change the one SSO connection of the instance, so nothing else runs on that stack.

The `limits` leg is the same with `./run.sh local up --limits` and `--grep @limits` (the `grep` input is ignored)
on seven runners, one `run.sh test` each; the step "Check the opt-in specs ran" fails it when any of them skipped.

The `tls` leg is `./run.sh local up --tls`, then every runner but `stack` with `--grep @smoke` (the `grep`
input may replace it, as on `h2`; the three ui runners take `@smoke|@tls` through `RUNNER_GREP`, since the panel spec is tagged
`@tls` only). `test` cannot see the stack, so the leg also exports `REPSY_E2E_TLS=1` for the step
that runs the tests (the plan job's `SWITCHES`, the matrix field `switches`): that is what points the runners at the
https URLs and gives every client its CA (`tls_run_args` in `run.sh`). Its check "Check the opt-in specs ran" cannot
demand zero skips (the go TLS-shim case skips by design on https), so the plan job's `OPT_IN_PROBE` names
`tls-listeners.spec.ts` instead: the leg fails when a case of that file skipped (the opt-in never arrived) or a runner
ran no test, and lists the other skips as notices.

The `proxy` leg is `./run.sh local up --proxy` and `REPSY_E2E_PROXY=1` for the tests, on `ui` (`@smoke|@proxy`, the `grep` input may replace
it) and `api` (`@proxy` through `RUNNER_GREP`, its `@smoke` cases assume the ports of a plain stack); it demands zero skips like the other
opt-in legs. The `browsers` leg has no overlay: `ui-firefox` and `ui-webkit` on the default stack, each with the project's own filter
(`playwright.config.ts`), so its default grep is empty and a `grep` input narrows it further.

Each runner gets its own `run.sh test` invocation because every invocation overwrites `test-results/`
and `playwright-report/` (see "Running"); the workflow copies each runner's output aside first.

### Retries and flaky tests (RPS-1595)

Retries are per Playwright project (`retriesFor()` in `playwright.config.ts`), and `CI` reaches every runner:

| Where                                                 | Retries under `CI` | Why                                                                                                                                                                         |
| ----------------------------------------------------- | ------------------ | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `ui`                                                  | 1                  | a browser: render and network timing; the trace is kept on the first retry (`trace: on-first-retry`)                                                                        |
| `maven`                                               | 1                  | the one protocol runner that waits on the internet: plugin resolution from Maven Central on a cold `maven_m2_shared` volume                                                 |
| `tests/api/trivy-contract.spec.ts` (the `api` runner) | 1, also outside CI | Trivy downloads its vulnerability databases from ghcr.io; the spec's own `test.describe.configure({ retries: 1 })`                                                          |
| `stack`                                               | never              | a retried `test.describe.serial` (`upgrade.spec.ts`) runs `beforeAll` again on an already upgraded container and `persistence.spec.ts` restarts the container mid-retry     |
| every other runner                                    | 0                  | the protocol suites are sealed from the network by design, so a failure is a Repsy fault or a client race and must be a ticket (RPS-1355 was found that way), not a warning |

Two switches, so the packaged harness serves other targets without a fork (RPS-1512, Repsy Cloud against DEV):
`REPSY_E2E_RETRIES=<n>` sets the count of every project but `stack` (`0` turns the `ui` and `maven` retry off under `CI`
too; the trivy spec keeps its own), and `REPSY_TARGET=remote` (a shared instance, where network flakes are real) makes every
project but `stack` retry once under `CI`. `test.fail()` is unchanged by all of this: a pin that fails as expected passes on
its first attempt (no retry), and one that unexpectedly passes is retried and reported failed only if it passes again, which
is the "the fix landed, remove the pin" signal.

`REPSY_E2E_TEST_TIMEOUT=<ms>` raises the default test timeout of every project (120 s; a spec's own `test.setTimeout`
still wins) for a slow host, such as a cold Maven cache through the Central mirror (Repsy Cloud's encrypted storage leg).

A retry that passes leaves no trace in `junit.xml` (it reports the test as passed) and no `<test>-retry1` directory unless the
attempt wrote something (the `ui` runner's trace does; a `maven` or `api` test does not), so the config also writes
`test-results/results.json` (the json reporter) and the nightly reads the tests whose status is `flaky` from it, for the
warning annotations, the "retried" column of the job summary and the artifact `<runner>/results.json`.

**Rule: a `Flaky test` annotation becomes a ticket by the next working day**, naming the leg, the runner and the test. The
retry is there so one network hiccup does not turn a leg red, not so a flake can stay; a summary nobody opens is how the
`USR-01` flake of 25 Sep stayed unticketed. A test that failed on its retry too is a plain failure and is listed as such.

### Concurrency (one run at a time)

The workflow has `concurrency: { group: e2e-nightly, cancel-in-progress: false }`, which GitHub applies as: one run of the
group in progress, at most ONE more pending, and a newer arrival **cancels the pending one** (the running one is never
cancelled). So two manual dispatches in a row while a run is in progress cancel the one in between (the second wins, the first
shows "cancelled"), and a manual run that is in progress at 01:23 UTC delays the scheduled nightly until it finishes (and a
schedule that arrives behind a running dispatch and a pending one cancels the pending one). Dispatch one run, wait for it
(`gh run watch`), then dispatch the next; use `-f suite=` to run only the legs you care about, `all` takes about an hour.

### The runner host and the `hetzner-e2e` label (RPS-1982)

> **Superseded (RPS-2381):** the e2e workflow no longer reads `E2E_RUNNER`; every job runs on `ubicloud-standard-4`. This section describes the self-hosted host as it was and is kept for that history.

The self-hosted runners are containers on ONE machine (an AMD Ryzen 5 3600: 6 cores, 12 threads, 62 GB): `hetzner-sm-1..10`
(1 CPU, 2 GB), `hetzner-md-1..4` (2 CPUs, 6 GB) and `hetzner-lg-1..3` (4 CPUs, 15 GB), shared by the workflows of repsy and
repsy-mono. What the e2e legs start (the stack, the Playwright runner containers) are not children of the runner
containers: they are sibling containers started through the host's Docker socket, so the runner containers' CPU limits do
not apply to them and the e2e containers have no limits of their own. Measured on 2026-10-07 with the nightly running: load
average 25-30 on 12 threads, 1% idle, no IO or memory pressure: the host is CPU-bound, and a full nightly needs about 550
thread-minutes, so about 50 minutes at best. Four `hetzner-md` slots are enough for that; more slots cannot help.

What does help is keeping the nightly away from the slots that PR checks need: 59% of the nightly's run time in the week
before was overlapped by another job of the organisation. For that the e2e jobs take their label from the repository
variable `E2E_RUNNER` (`vars.E2E_RUNNER || 'hetzner-md'`), and three more runner containers with their own label
`hetzner-e2e` can be added:

```bash
# on the runner host, as a user who may use its Docker daemon (RPS-1982); the first call is a dry run
./e2e/runners/host/add-e2e-runners.sh
./e2e/runners/host/add-e2e-runners.sh --apply
```

The script clones `hetzner-md-1` (image, restart policy, limits, mounts, entrypoint, environment) as `hetzner-e2e-1..3`
with label `hetzner-e2e,hetzner` and its own work directory. The environment holds the runner registration credentials; the
script never prints or writes them (it passes them to `docker run` through the docker client's environment) and its dry run
prints variable names only. It skips containers that exist, so it can be run again. Then, in this order:

1. Check that `hetzner-e2e-1..3` are online in the organisation's runner list.
2. `gh variable set E2E_RUNNER --body hetzner-e2e --org repsyio --visibility selected --repos repsy,repsy-mono` (or per
   repository). A label without a runner leaves its jobs queued forever, so never set the variable first.
3. Dispatch a `suite=all` run and compare its wall time and its `Test timeout` count with the runs before (about 63 minutes,
   none, with four slots). With three slots the floor is about 65 minutes.

Roll back with `gh variable delete E2E_RUNNER` (the workflows fall back to `hetzner-md`) and
`docker rm -f hetzner-e2e-1 hetzner-e2e-2 hetzner-e2e-3`. The runners serve the whole organisation: do not touch the
`hetzner-md`, `hetzner-sm` or `hetzner-lg` containers for this. A job that is cancelled or times out leaves its Playwright
runner container running on the host (RPS-1981); the workflow removes those at the start of a run and in `Stop the stack`.

### Trivy database mirror and cache (RPS-1600)

The `trivy` leg downloads about 1.4 GB of vulnerability databases from ghcr.io on a shared runner egress, where
`toomanyrequests` is common. The overlay passes `TRIVY_DB_REPOSITORY` and `TRIVY_JAVA_DB_REPOSITORY` through to the scanner
(unset or empty: the scanner's own defaults, ghcr.io then mirror.gcr.io), and the workflow's "Start the stack" step sets them
from the repository variables `E2E_TRIVY_DB_REPOSITORY` and `E2E_TRIVY_JAVA_DB_REPOSITORY` (Settings, Secrets and variables,
Actions, Variables): comma lists of OCI repositories, tried in order, for example a private mirror of
`ghcr.io/aquasecurity/trivy-db:2` and `ghcr.io/aquasecurity/trivy-java-db:1`. Nothing is set today.

There is deliberately no `actions/cache` step for the `trivy-cache` volume: Trivy's `metadata.json` carries
`NextUpdate = UpdatedAt + 24 h` (probed on 26 Sep: `UpdatedAt 12:58:40Z`, `NextUpdate` the next day, same time) and it downloads
again once that has passed, so a cache keyed by week is stale at every nightly and would only save the download on a second run
of the same day. A cache keyed by day would need the runner to export the docker volume to a directory and back, owned by the
scanner's uid, for a benefit of one download a day; the mirror variable is the fix that helps. Revisit it if the mirror is not enough.

### Reading the result

- **Job summary** (the run page, one section per leg): a table per runner with tests, passed, failed,
  skipped, time and retried tests, built from `junit.xml`, the names of the failing tests, the tests that
  needed a retry, the leak check outcome and whether Chromium's sandbox was on.
- **Artifacts** (run page, "Artifacts"):
  - `e2e-<leg>-results` (14 days): `<runner>/junit.xml`, `<runner>/results.json` (the json report: which tests retried),
    `<runner>/playwright-report/` (the HTML report,
    open `index.html` after unzipping, or `pnpm exec playwright show-report <dir>`) and
    `<runner>/test-results/` (per failed test: `trace.zip`, screenshot and, for the `ui` runner, the video;
    `pnpm exec playwright show-trace <trace.zip>`).
  - `e2e-<leg>-stack-logs` (7 days): `docker compose logs` and `ps` of the stack, uploaded when the leg
    failed, or always with `keep_stack_logs=true`.
  - `e2e-repsy-image` (1 day): the image the legs ran, `gunzip -c repsy-image.tar.gz | docker load`
    reproduces the stack locally (`REPSY_IMAGE=repsy-os-e2e:ci-<run id> ./run.sh local up`, or any local tag).
- A failure has no other notification: the run status is it (no Slack, no secrets). Watch the workflow's
  page, or subscribe to its failures in the GitHub notification settings.

### Running the same commands locally

The workflow only calls `run.sh`; nothing in it is CI-specific. From `e2e/`, with `.env` set up as under
"Setup":

```bash
./run.sh local up                                          # postgres profile; add --h2 for the H2 one
./run.sh test --target ci --protocol ui                    # the `ui` leg
for p in skeleton maven npm npm-clients cargo nuget docker helm pypi go ruby stack; do ./run.sh test --target ci --protocol "$p"; done
./run.sh sweep --all --dry-run                             # the leak check: it must print no "would delete" line
./run.sh local down
CI=true ./run.sh test --protocol ui --grep @smoke          # with the CI behaviour: forbidOnly, and the ui project's retry and trace
```

The `h2` leg is the same with `./run.sh local up --h2` and `--grep @smoke` on every runner (and `ui`, and no
`--grep` for `stack`); `h2-full` is `./run.sh local up --h2` and one `./run.sh test --target ci --protocol <runner>`
without `--grep`. The stack logs of a failed leg are `./run.sh local ps [--h2|--scanner|--throttle|--limits|--cors|--tls]` and
`./run.sh local logs [--h2|--scanner|--throttle|--limits|--cors|--tls]` (the step "Collect the stack logs" calls them, so a new stack flag needs
no change in the workflow). To run against an image you already built, set `REPSY_IMAGE` to its tag.

### Runner requirements and the Chromium sandbox

- Linux with a Docker daemon (Compose v2, Buildx), about 4 vCPU and 8 GB or more: the `ui` leg starts
  the Repsy JVM, PostgreSQL and `REPSY_UI_WORKERS` (4) Chromiums. The runner runs the ui container with
  `network_mode: host` and `ipc: host`, as it does locally, so a runner that forbids either (some
  container-based or rootless runners) cannot run it.
- (Since RPS-1829 the default is `hetzner-md` and the plan job runs on `hetzner-sm`; see "The runner host and the `hetzner-e2e` label" below.) The jobs use `runs-on: ${{ vars.E2E_RUNNER || 'ubuntu-24.04' }}` (the plan job `ubuntu-24.04`), not
  `ubuntu-latest`, which moves to Ubuntu 26 on 2026-10-19 (RPS-1600): the Chromium sandbox probe, the Docker version
  and the docker socket's gid of the `stack` runner all change with the image, so the pin moves on purpose, in a PR of
  its own, after a manual `suite=all` run on the new one (`release.yml` still uses `ubuntu-latest`). Set the repository variable `E2E_RUNNER` (Settings, Secrets and variables,
  Actions, Variables) to another label, for example a larger Hetzner runner than the `hetzner` label that
  `pr-checks.yml` uses (a small runner is too little for the `ui` leg), without editing the workflow.
- Images come from Docker Hub (`postgres:18`, the `node`, `maven`, `rust`, ... bases of the runner
  images), the OpenAPI generator jar comes from the cache that `openapi-generator-cache.yml` seeds
  (else Maven Central), and the wire clients download their own toolchains at image-build time.
- **Sandbox**: the `ui` runner uses Chromium's sandbox with `runners/ui-seccomp.json`. Before the UI
  tests, the workflow launches Chromium once with the sandbox on ("Probe the Chromium sandbox" step). If
  that fails (a kernel or runner that forbids unprivileged user namespaces), it sets
  `REPSY_UI_NO_SANDBOX=1` for that leg only, prints a warning annotation and says so in the job summary;
  otherwise the sandbox stays on. Never an unconditional `--no-sandbox`. Look at that line of the summary
  on the first run of a new runner type.
- There are no secrets: the stack is a throwaway one per leg, its admin password is a literal in the
  workflow (`E2eAdmin-Pass1`, which also satisfies the panel login form).

### Adding a PR smoke gate later (not enabled)

The nightly workflow is deliberately not on the PR path. If the maintainers restore PR checks and want
a fast gate, add a job that runs only `@smoke` of the `ui` runner (about 1 min of stack boot plus about
5 min of tests, once the image is built) to a workflow with the `pull_request` trigger. Copy the `image` job and
the `ui` leg of `e2e-nightly.yml` (a matrix of one: `stack: ""`, `protocols: ui`, `grep: @smoke`,
`ui: true`), add a `pull_request` trigger, and add the job's name to the required checks
of the `protect default` ruleset. Do not enable it while `pr-checks.yml` stays off.

### Not covered yet

- **Stacks shaped differently** are covered by the `tls`, `limits`, `cors`, `upgrade` and `upgrade-h2` legs of
  "What runs" and, for a restart, by `tests/stack/persistence.spec.ts` (RPS-1476, the `stack` runner). A
  new stack shape gets its own row there.
- **H2 gets one full wire catalog a night**, not all ten: a protocol's whole catalog meets H2 every ten nights
  (`h2-full`), its `@smoke` subset every night (`h2`). The panel UI suite is the exception: all of it runs on H2 every
  night (`h2-ui`).
- **The visual baseline is not a nightly leg** (yet): `ui-visual` is run by hand and before a change to the panel's
  look ("UI suite: visual regression").
- **Only `ui`, `maven` and the trivy contract spec retry** ("Retries and flaky tests"), so a flaky test of any other runner fails its leg outright, on purpose.

## Panel API facts this step verified against a running instance

- `POST /api/auth/login` → `{ data: { token, refreshToken } }`; every other call in `os-panel-backend.ts`
  sends `Authorization: Bearer <token>`. The openapi spec only lists `Authorization` as an explicit
  parameter for `users` routes; `repos` and
  `deploy-tokens` routes need it too, just via an argument resolver the spec
  does not document.
- `POST /api/users`, `DELETE /api/users/{userId}`, `GET /api/users` (ADMIN only).
- `POST /api/repos` (the body carries `name`, `type` (upper-case `RepoType`: `MAVEN`, `NPM`, ...),
  `privateRepo`, `description`; the answer is the created repository), `DELETE /api/repos/{repoName}`,
  `GET /api/repos` (`type`, `q`, `page`, `size` 1-100, `sort`: the paged list; `OsPanelBackend.listRepos` reads a
  page, `listAllRepos` all pages), `GET /api/repos/counts` (`PanelBackend.repoCounts`), `GET`/`PUT
/api/repos/{repoName}/settings`.
- `POST /api/repos/{repoName}/deploy-tokens` (`name`, `readOnly`, `expirationDate`, `username`; answers `201`
  with the bare `{ tokenId, ... }` body and `Cache-Control: no-store`; its `Location` names the future detail route, there is none yet),
  `DELETE .../deploy-tokens/{tokenId}` (`204`), `POST .../deploy-tokens/{tokenId}/actions/rotate` (rotate; the old
  `PUT .../deploy-tokens/{tokenId}` is gone, RPS-1269), `GET
.../deploy-tokens` (a bare `PagedModel`; the rotate response is a bare JSON string with `no-store`).
- A **past `expirationDate` is accepted** — `DeployTokenService.createDeployToken` does not
  reject it — which is how `seeder.ts` creates an already-expired token.
- Deleting an already-deleted repo or user answers `404` (`repoNotFound`/`userNotFound`); `Seeder.
cleanup()` tolerates exactly that status.
- On the repo port, a `GET` on a private repo's root with **Basic** auth (any username, the deploy
  token as the password): a **valid read-write token answers `200`**; an **expired token answers
  `401`** (`deployTokenExpired`). Both were probed against a running instance before being pinned
  in `tests/skeleton/seed.spec.ts`.

## Verification

```bash
cd e2e
pnpm install
pnpm gen:api
pnpm lint
pnpm exec tsc --noEmit
pnpm exec prettier --check .
```

```bash
./run.sh local up
./run.sh test --protocol maven
./run.sh test --protocol maven   # again, without resetting the stack — proves run isolation
./run.sh test --protocol npm
./run.sh test --protocol npm     # again — proves run isolation for npm too
./run.sh test --protocol npm-clients -b   # the npm-family clients (RPS-1330), twice like the others
./run.sh test --protocol cargo
./run.sh test --protocol cargo   # again — proves run isolation for cargo too
./run.sh test --protocol nuget
./run.sh test --protocol nuget   # again — proves run isolation for nuget too
./run.sh test --protocol docker -b  # -b the first time: builds the docker runner image
./run.sh test --protocol docker  # again — proves run isolation for docker too
./run.sh test --protocol helm -b    # -b the first time: builds the helm runner image
./run.sh test --protocol helm    # again — proves run isolation for helm too (both modes)
./run.sh test --protocol pypi
./run.sh test --protocol pypi    # again — proves run isolation for pypi too
./run.sh test --protocol go -b  # -b the first time: builds the go runner image
./run.sh test --protocol go  # again — proves run isolation for go too (H15)
./run.sh test --protocol ruby -b    # -b the first time: builds the ruby runner image
./run.sh test --protocol ruby    # again — proves run isolation for ruby too (H15)
./run.sh test --protocol maven,npm,cargo,nuget,docker,helm,pypi,go -b  # regression: every protocol before ruby stays green
./run.sh test                    # the skeleton project
./run.sh sweep --dry-run         # before tearing down: confirms nothing was left behind
./run.sh local down
```

After a run, confirm no `e2e-*` repos or users remain: `GET /api/repos?q=e2e-` and `GET /api/users` should list none (`./run.sh sweep --all --dry-run` does this for
you). A meaningfulness check for the maven catalog: temporarily flip one scenario's expectation in
`catalog.ts` (e.g. `token-expired`'s publish to `'ok'`, or `redeploy-snapshots-off`'s), confirm
`./run.sh test --protocol maven --grep <id>` fails, then restore it (this was also re-run once for
the docker protocol specifically, flipping `token-expired`'s `publish` to `'ok'`: `./run.sh test
--protocol docker --grep token-expired` failed as expected, with `crane push`'s own raw-probe status
`401` reported against the flipped `'ok'` expectation; and once for helm, adding a temporary
`expectByProtocol: { helm: { publish: 'ok' } }` to `token-expired` — `./run.sh test --protocol helm
--grep "helm > token-expired"` failed as expected, `helm push`'s own raw-probe status `401` against
the flipped `'ok'` expectation, then reverted; and once for go, adding a temporary
`expectByProtocol: { go: { publish: 'ok' } }` to `token-expired` — `./run.sh test --protocol
go --grep token-expired` failed as expected (`Error: expected "ok", got "unauthorized" (http 401;
curl/go exit 22; curl ... -u <token>:*** -T module.zip ...)`), then reverted, `git diff` confirmed
clean). `./run.sh sweep --dry-run` lists any `e2e-*` leftovers without deleting them.

The protocol suites carry exactly one `test.fail` pin left (checked on a stack built from `main` at
RPS-1287): docker's R7/B2 (RPS-1216, overriding a tag makes the previous manifest unpullable by
digest, still open), so a docker run prints one `✘` line next to an overall "passed"/exit `0` —
treat those two as authoritative over the per-line glyph. Every other suite (maven, npm, cargo,
nuget, helm, pypi, go, ruby) has none: the pins for RPS-1205/1212/1215/1220/1221-1225 and the
RPS-1124 storage-order family (cargo, pypi, ...) were flipped into plain assertions as their fixes
landed, and a `test.fail` whose bug is fixed makes the runner exit `1` with "Expected to fail, but
passed", so it has to be flipped as part of the fix.

### H2 profile verification (this step)

```bash
./run.sh local up                # postgres profile: unaffected by this step
./run.sh test --protocol maven   # 45 passed -- regression check, byte-for-byte same as before this step
./run.sh local down
./run.sh local up --h2
./run.sh test --protocol skeleton,maven,npm,cargo,nuget,docker,helm,pypi,go,ruby --grep '@smoke' -b
./run.sh test --protocol maven   # one full catalog on H2: 45 passed
./run.sh test --protocol maven   # again, no stack reset: 45 passed -- proves run isolation on H2 too
./run.sh sweep --dry-run         # "sweep: deleted 0 repo(s) and 0 user(s)" -- nothing left behind
./run.sh local down --h2
./run.sh local up --h2 && ./run.sh local down --h2   # confirms a second up starts empty
```

All of the above ran clean (exit `0`) against the locally built `repsy-os-e2e:local` image. The
`--grep '@smoke'` run across all 10 runners reported 38 passed total (skeleton 2, maven 4, npm 2,
cargo 2, nuget 3, docker 4, helm 5, pypi 4, go 6, ruby 6), including the same `test.fail`-routed
tests reporting a per-line `✘` with an overall "passed"/`0` (npm's RPS-1205 real-client test, cargo's
hyphenated-crate-name test, helm's HL1/HL2) documented above for the postgres profile — parity
confirmed between the two database profiles for every runner, not just maven.

The fresh-DB-per-`up` claim was confirmed directly, not just inferred: after the second `local up
--h2` above, `GET /api/repos?type=MAVEN` (then `/api/repos/MAVEN/info`) returned exactly the one default `maven` repo (fresh
`createdAt`, `diskUsage: 0`) and `GET /api/users` returned exactly the one `admin` user — no
leftovers from the runs immediately before it.

## UI test ids (data-testid conventions)

The Playwright UI suite (RPS-1248) selects panel elements by `data-testid`, added to the Angular
templates by RPS-1249. Why: before it exactly one id existed (`readme`); native ids are duplicated
(`username` x5, `name` x3, `description` x3); every list renders a desktop grid and a mobile card
list at once, so text and role locators match twice; and Tailwind classes change with every restyle.
Selector priority: `getByTestId` first, then `getByRole`/`getByLabel`, never CSS classes.

### Rules

1. Format `<page>-<element>`, kebab-case. Static: `data-testid="x"`. Dynamic:
   `[attr.data-testid]="'x-' + key"` (never `[data-testid]`, never `data-testid="x-{{ key }}"`; both
   fail to compile). Never on `<ng-container>`, `<ng-template>` or control-flow blocks.
2. Row keys are the raw identity (repo name, username, version, `@scope/name`, `group:artifact`,
   `golang.org/x/mod`): unmodified, so they can contain `@ / : .` and upper case. `getByTestId`
   matches the exact string.
3. Desktop list container `<page>-table`, row `<page>-row-<key>`; mobile container `<page>-cards`,
   card `<page>-card-<key>`. `-row-` and `-card-` differ on purpose, so `getByTestId('repo-row-x')`
   never hits the hidden mobile duplicate. The row/card id sits on the clickable element.
4. Elements inside a row or card use short page-independent ids (`row-name`, `row-menu`,
   `row-delete`, ...). They repeat per row: always scope them,
   `page.getByTestId('repo-row-x').getByTestId('row-delete')`.
5. Shared components carry fixed internal ids (table below). To tell two instances apart, the usage
   site puts a static `data-testid` on the component host (`<app-searchbox data-testid="repo-search">`)
   and the page object chains `getByTestId('repo-search').getByTestId('search-input')`. Never add an
   `@Input() testId`.
6. Validation messages: `<form>-<field>-error-<validator>`, validator names as Angular reports them
   (`required`, `minlength`, `maxlength`, `pattern`; `mismatch` for confirm-password checks). Key by
   validator, never by text (the sentences live once in `src/ui/credential-messages.ts`).
7. Error branch: `<page>-error` on the wrapper, `<page>-error-message` on the message. Custom empty
   state: `<page>-empty`; `<app-empty-list>` is the shared `empty-list`.
8. `data-testid="readme"` (cargo/npm/nuget version detail) predates the scheme and Karma specs assert
   it: it is the one id without a page prefix and must not change.
9. An id is never reused with a different meaning on the same page, and never sits on an element that
   exists in only one of the two list variants with another meaning in the other.
10. Ids are inert: no class, structure or behaviour change. The only structural additions are the
    class-less mobile wrapper `<div data-testid="<page>-cards">` around each mobile `@for` and the
    `<span data-testid="repo-count-value-<type>">` around each dashboard repo count.

### Shared component ids (fixed, scoped by the host id of rule 5)

| Component        | Ids                                                                                                                                                                                                                                                 |
| ---------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `danger-modal`   | `danger-modal`, `-backdrop`, `-title`, `-close`, `-question`, `-message`, `-cancel`, `-confirm`                                                                                                                                                     |
| `pagination`     | `pagination`, `pagination-prev`, `pagination-next`, `pagination-page-<n>` (1-based), `pagination-ellipsis`                                                                                                                                          |
| `breadcrumb`     | `breadcrumb`, `breadcrumb-item-<i>` (0-based), `breadcrumb-link`, `breadcrumb-current`                                                                                                                                                              |
| `toast`          | `toast-stack`, `toast` (+ `data-toast-type` = `success`/`error`), `toast-message`, `toast-close`                                                                                                                                                    |
| `searchbox`      | `searchbox`, `search-input`                                                                                                                                                                                                                         |
| `selector`       | `selector`, `selector-toggle`, `selector-menu`, `selector-option-<raw value>`                                                                                                                                                                       |
| `sort-selector`  | `sort-selector`, `sort-selector-toggle`, `sort-selector-menu`, `sort-option-<name>`                                                                                                                                                                 |
| `dropdown`       | `dropdown`, `dropdown-toggle`, `dropdown-menu`                                                                                                                                                                                                      |
| `toggle`         | `toggle`, `toggle-input` (assert `toBeChecked()`; CLICK the `toggle` label, the slider intercepts the input), `toggle-label`                                                                                                                        |
| `radio-group`    | `radio-group`, `radio-option-<value>`                                                                                                                                                                                                               |
| `copy-clipboard` | `copy-button` (+ `data-copied`)                                                                                                                                                                                                                     |
| `tooltip`        | `tooltip-text`, `tooltip-popup`                                                                                                                                                                                                                     |
| others           | `empty-list`, `spinner`, `splash-screen`, `markdown`, `avatar`, `avatar-image`, `avatar-fallback`, `severity-badge` (+ `data-severity`), `severity-breakdown`, `rescan-note`, `status-polling-indicator`, `security-details-link`, `security-badge` |
| shell            | `header`, `header-menu`, `sidebar`, `mobile-sidebar`, `panel-content`, `footer`, `login-page`                                                                                                                                                       |

Modal families use one prefix each (`repo-create-*`, `user-create-*`, `user-edit-*`,
`user-reset-password-*`, `token-create-*`, `token-info-*`, `access-token-create-*`, `access-token-info-*`,
`config-modal-*`, `*-security-modal-*`), each with `-backdrop`, `-close` and its form fields.

### Access tokens, Settings and /cli/auth

| Prefix / id                                                                                                                                                      | Where                                                                                        |
| ---------------------------------------------------------------------------------------------------------------------------------------------------------------- | -------------------------------------------------------------------------------------------- |
| `settings-title`, `settings-nav`, `settings-nav-<section>` (`access-tokens`)                                                                                     | the Settings page (`/profile/settings`, OS)                                                  |
| `access-tokens-section`, `access-token-create`, `-limit`, `-list`, `-empty`, `-revoke-all`, `-revoke-all-report`                                                 | the access token section (the element id `access-tokens` is the link fragment)               |
| `access-token-row-<name>` with `row-name`, `row-expired`, `row-scopes`, `row-last-used`, `row-expires`, `row-revoke`                                             | one token (rule 2: the raw name; rule 4: short ids, scope them to the row)                   |
| `access-token-form`, `-blocked`, `-name`, `-name-error-<validator>`, `-scopes`, `-scope-<scope>`, `-scopes-error`                                                | the create form (the create modal and `/cli/auth` share it)                                  |
| `access-token-expiration`, `-expiration-error`, `-cancel`, `-submit`                                                                                             | the rest of the form                                                                         |
| `access-token-create-{backdrop,modal,close}`, `access-token-info-{backdrop,modal,close,token,toggle,copy}`                                                       | the two modals; the info modal shows the secret once                                         |
| `cli-auth-title`, `-loading`, `-error`, `-token`, `-copy`, `-manage`                                                                                             | `/cli/auth`: `-loading` while the live tokens are counted, `-error` when they cannot be read |
| `cli-auth-approval`, `-target`, `-account`, `-name`, `-scopes`, `-scope-<scope>`, `-expiry`, `-revoke-old`, `-blocked`, `-approve-error`, `-approve`, `-decline` | `/cli/auth` with a loopback `redirect_uri` (RPS-2039): the approval screen                   |
| `cli-auth-delivered`, `-blocked-by-browser`, `-resend`, `-reveal`, `-revoked`, `-revoke-failed`, `-declined`, `-refused`, `-use-paste`                           | `/cli/auth` after Approve, after Decline, and for a refused `redirect_uri`                   |
| `profile-password-tokens-warning`                                                                                                                                | the password form, while live tokens exist                                                   |
| `header-menu-settings`                                                                                                                                           | the avatar menu, next to `header-menu-profile`                                               |

### Protocol pages

The protocol prefix is neutral: one descriptor-driven page object serves all nine formats.

| Prefix          | Meaning                 | Where                                                            |
| --------------- | ----------------------- | ---------------------------------------------------------------- |
| `pkg-list`      | first level at `/:repo` | maven group list, npm/docker/pypi/cargo/helm/nuget/ruby/go lists |
| `pkg-sublist`   | grouping level          | maven `/:repo/:group`, npm `/:repo/:scope`                       |
| `pkg-versions`  | versions of one item    | all version lists, docker tag list                               |
| `pkg-manifests` | docker only             | `/:repo/:image/:tag`                                             |
| `pkg-detail`    | one version             | all version details, docker tag detail                           |

Every list has `pkg-toolbar`, `pkg-search`, `pkg-sort`, `pkg-refresh`, `pkg-configure`,
`pkg-settings`, `<L>-table`/`<L>-row-<key>`, `<L>-cards`/`<L>-card-<key>` and `pkg-error`. Every
detail page has exactly ONE primary install snippet, `pkg-detail-install` (text in
`pkg-detail-install-text`); every other code block is `pkg-detail-snippet-<slug>`.

### Adding a page

Pick a `<page>` prefix, tag every control, row and state (rows on the clickable element, validation
errors per validator, error and empty branches), and update this section in the same PR. The live
inventory is `grep -rn 'data-testid' repsy-frontend/src/app`; the per-page table is deliberately not
duplicated here.
