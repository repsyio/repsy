-- RPS-2814: the SBOM of a package version. A GENERATED row is the CycloneDX document the scanner made
-- from the newest completed scan of the version (a newer scan replaces it); PUBLISHED is kept for the
-- SBOMs a publisher ships (RPS-2816). The document itself is a gzip file in the repo type's storage,
-- under storage_key. A new table, so it needs no lock_timeout and its indexes no CONCURRENTLY.
CREATE TABLE IF NOT EXISTS "artifact_sbom" (
    "id"               uuid         PRIMARY KEY,
    "repo_id"          uuid         NOT NULL,
    "artifact_name"    varchar(512) NOT NULL,
    "artifact_version" varchar(512) NOT NULL,
    "scan_id"          uuid,
    "format"           varchar(32)  NOT NULL,
    "spec_version"     varchar(16)  NOT NULL,
    "source"           varchar(16)  NOT NULL,
    "component_count"  integer      NOT NULL,
    "size_bytes"       bigint       NOT NULL,
    "sha256"           varchar(64)  NOT NULL,
    "storage_key"      varchar(1024) NOT NULL,
    "created_at"       timestamp    NOT NULL,
    CONSTRAINT "fk_artifact_sbom__repo_id"
    FOREIGN KEY ("repo_id") REFERENCES "repo" ("id") ON DELETE CASCADE,
    CONSTRAINT "fk_artifact_sbom__scan_id"
    FOREIGN KEY ("scan_id") REFERENCES "vulnerability_scan" ("id") ON DELETE SET NULL,
    CONSTRAINT "uq_artifact_sbom__version_format_source"
    UNIQUE ("repo_id", "artifact_name", "artifact_version", "format", "source")
    );

CREATE INDEX "idx_artifact_sbom__scan_id" ON "artifact_sbom" ("scan_id");
