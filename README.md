<a href="https://repsy.io" target="_blank"><img src="./repsy-frontend/src/assets/images/repsy.png" alt="Repsy Logo" width="200"/></a>
# Repsy: The Open Source Universal Package Repository

**Repsy** is an open-source, universal package repository: host, manage and distribute your packages for many ecosystems in one place. It speaks the protocols of Maven, npm, PyPI, Docker, Cargo, Go, Helm, NuGet and RubyGems, so your usual tools work with it unchanged. It needs one container to run, with an embedded H2 database or with PostgreSQL.

**The documentation is at [docs.repsy.io/os](https://docs.repsy.io/os/).**

## Quick Start

```bash
docker run -d \
  --name repsy \
  -p 8080:8080 \
  -p 9090:9090 \
  -v repsy-data:/app/data \
  repo.repsy.io/repsy/os/repsy:latest
```

- **Web UI and API**: http://localhost:8080
- **Package repositories**: http://localhost:9090

Sign in as `admin`. The password is generated at the first start:

```bash
docker logs repsy 2>&1 | grep "password"
```

The volume `repsy-data` holds the database and the package files. The [Quick Start](https://docs.repsy.io/os/getting-started/quick-start/) of the documentation goes on from here to the first package.

## Documentation

| Topic | Pages |
| --- | --- |
| Installation | [Docker](https://docs.repsy.io/os/installation/installing-with-docker/), [Docker with PostgreSQL](https://docs.repsy.io/os/installation/installing-with-docker-and-postgresql/), [Docker Compose](https://docs.repsy.io/os/installation/installing-with-docker-compose/), [Kubernetes](https://docs.repsy.io/os/installation/installing-on-kubernetes-with-helm/), [from source](https://docs.repsy.io/os/installation/installing-from-source/) |
| Package formats | [Maven](https://docs.repsy.io/os/maven/), [npm](https://docs.repsy.io/os/npm/), [PyPI](https://docs.repsy.io/os/pypi/), [Docker](https://docs.repsy.io/os/docker/), [Cargo](https://docs.repsy.io/os/cargo/), [Go](https://docs.repsy.io/os/go/), [Helm](https://docs.repsy.io/os/helm/), [NuGet](https://docs.repsy.io/os/nuget/), [RubyGems](https://docs.repsy.io/os/ruby/) |
| Running it in production | [HTTPS](https://docs.repsy.io/os/administration/enabling-https/), [reverse proxy](https://docs.repsy.io/os/administration/running-behind-a-reverse-proxy/), [security headers and CORS](https://docs.repsy.io/os/administration/security-headers-and-cors/), [data and backups](https://docs.repsy.io/os/administration/persisting-data-and-backups/), [vulnerability scanning](https://docs.repsy.io/os/administration/setting-up-vulnerability-scanning/), [single sign-on](https://docs.repsy.io/os/administration/single-sign-on/) |
| When something is wrong | [Troubleshooting](https://docs.repsy.io/os/administration/troubleshooting/), [recovering a lost password](https://docs.repsy.io/os/administration/recovering-a-lost-password/) |
| Automation | [Authenticating from CI](https://docs.repsy.io/os/administration/authenticating-from-ci/), [API reference](https://docs.repsy.io/os/api/) |

### Configuration

Repsy is configured with environment variables. The [Configuration Reference](https://docs.repsy.io/os/installation/configuration-reference/) lists all of them with their defaults.

### Upgrading

Read [Upgrading Repsy Open Source](https://docs.repsy.io/os/administration/upgrading-repsy-open-source/) before you install a new version. It has the procedure and what changes between releases. An upgrade cannot be undone without a backup.

## Development

This section is for developers who want to contribute to or modify Repsy.

### Prerequisites

- **Java**: JDK 25
- **Spring Boot**: 4.0.5
- **PostgreSQL**: 18
- **Angular**: 21
- **Maven**: 3.9.7 or higher
- **Node.js** 24.x (>=24.0.0 <25.0.0)

### Project Structure

```
repsy/
├── repsy-backend/          # Spring Boot backend
│   ├── src/main/java/         # Java source code
│   ├── src/main/resources/    # Configuration files
│   └── src/test/              # Unit (*Test) and integration (*IT) tests
├── repsy-frontend/         # Angular frontend
│   ├── src/app/               # Angular components
│   └── src/assets/            # Static assets
├── libs/                      # Shared libraries
│   ├── protocol-router/       # Protocol routing
│   ├── multiport/             # Multi-port handling
│   └── storage/               # Storage layer
└── repsy-protocols/           # Protocol implementations
```

### Development Setup

```bash
# 1. Start PostgreSQL for development, or set DB_URL in step 3 for an embedded H2 database:
#    DB_URL='jdbc:h2:file:/tmp/repsy;MODE=PostgreSQL;DB_CLOSE_DELAY=-1'
docker run -d \
  --name repsy-postgres \
  -e POSTGRES_DB=repsy \
  -e POSTGRES_USER=repsy \
  -e POSTGRES_PASSWORD=repsy_123 \
  -p 5432:5432 \
  postgres:18

# 2. Build backend
mvn clean install -DskipTests

# 3. Run backend in development mode
cd repsy-backend
mvn spring-boot:run

# 4. In another terminal, run frontend
cd repsy-frontend
pnpm install
pnpm start
```

Access development environment:
- **Frontend (Web UI)**: http://localhost:4200 (with hot reload)
  (`mvn spring-boot:run` activates the `dev` profile, which lets the dev server at `:4200` call the API cross-origin; an `APP_ALLOWED_ORIGINS` you export wins over it)
- **Backend API**: http://localhost:8080
- **Repository Operations**: http://localhost:9090
- To inspect the embedded H2 database directly, stop the app and open the database file with the H2 shell (see [Recovering a Lost Password](https://docs.repsy.io/os/administration/recovering-a-lost-password/#embedded-h2) for the command) — the TCP server (`H2_TCP_SERVER_ENABLED=true`) only binds inside the container/host loopback, so it is not reachable from an external client and is not a supported inspection path


### Vulnerability scanning in development

With the backend on the host and only PostgreSQL and `repsy-scanner-trivy` in containers, start the scanner with port `8090` published and with `extra_hosts: ["host.docker.internal:host-gateway"]` (needed on Linux), and give the backend:

```bash
SECURITY_SCANNER=enabled
TRIVY_SCANNER_BASE_URL=http://localhost:8090
TRIVY_SCANNER_API_KEY=<the SCANNER_API_KEY of the scanner>
DOCKER_INTERNAL_REGISTRY_BASE_URL=http://host.docker.internal:9090
```

The last address is resolved inside the scanner container, so it must not be `localhost`. See [`repsy-scanner-trivy`](repsy-scanner-trivy/README.md) for the scanner itself.

### Storage backend plugins

`STORAGE_BACKEND` (property `os.app.storage.backend`) defaults to `file-system`, which stores artifacts under `STORAGE_BASE_PATH`. With any other value Repsy does not create the file system strategies, so a jar on the classpath has to provide a `StorageStrategyRegistry` bean (one `StorageStrategy` per repository type, see `libs/storage/storage-gateway`); without one the application does not start.

The Docker image looks for such jars in `/app/ext`. When the directory holds at least one `*.jar`, `entrypoint.sh` starts Spring Boot's `PropertiesLauncher` with `-Dloader.path=/app/ext`, so those jars join the classpath. With the directory empty or missing the image starts exactly as before (`java -jar app.jar`). Build a derived image with `FROM` this image and `COPY` the jars into `/app/ext`. The storage interface has no stability promise between releases: build a plugin against the Repsy release it runs on.

### Building for Production

```bash
# Build Docker image (run from repo root)
docker build -f Dockerfile -t repsy:latest .
```

### Running Tests

```bash
# Unit tests only (*Test.java) - no Docker needed
mvn test

# Unit + integration tests (*IT.java) - requires a running Docker daemon
mvn verify
```

Unit tests are named `*Test` and run in Surefire; integration tests are named `*IT` and run in Failsafe. Integration tests use [Testcontainers](https://testcontainers.com/) to start a real PostgreSQL 18 container.

To run a single integration test class:

```bash
mvn verify -pl repsy-backend -am -Dit.test=ProfileControllerIT
```

### Code Style

- **Java**: Follow Google Java Style Guide
- **TypeScript/Angular**: Follow Angular Style Guide
- **Commits**: Use conventional commits format

### Database Migrations

Migrations are managed with Flyway in `src/main/resources/db/migration/`.

```bash
# File format: V{version}__{description}.sql
# Example: V0002__add_user_roles.sql
```

### Contributing

1. Fork the repository
2. Create feature branch: `git checkout -b feature/amazing-feature`
3. Commit changes: `git commit -m 'feat: add amazing feature'`
4. Push to branch: `git push origin feature/amazing-feature`
5. Open Pull Request

**Contribution Guidelines:**
- Write tests for new features
- Update the documentation in [`repsyio/repsy-docs`](https://github.com/repsyio/repsy-docs) (`content-os/`)
- Follow existing code style
- Keep commits atomic and well-described

## License

This project is licensed under the Apache License, Version 2.0 - see the [LICENSE.txt](LICENSE.txt) file for details.

## Support

- **Documentation**: [docs.repsy.io/os](https://docs.repsy.io/os/)
- **Issues**: [GitHub Issues](https://github.com/repsyio/repsy/issues)

---

Developed using Spring Boot and Angular
