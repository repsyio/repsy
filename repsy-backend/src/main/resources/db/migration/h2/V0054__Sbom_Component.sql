-- RPS-2818: the components of the stored SBOMs. Same statements as the PostgreSQL V0054 without
-- text_pattern_ops and lock_timeout, which H2 does not have.
CREATE TABLE IF NOT EXISTS "sbom_component" (
    "id"       uuid          PRIMARY KEY,
    "sbom_id"  uuid          NOT NULL,
    "name"     varchar(512)  NOT NULL,
    "name_key" varchar(512)  NOT NULL,
    "version"  varchar(255),
    "purl"     varchar(1024),
    "purl_key" varchar(1024),
    "type"     varchar(64),
    CONSTRAINT "fk_sbom_component__sbom_id"
    FOREIGN KEY ("sbom_id") REFERENCES "artifact_sbom" ("id") ON DELETE CASCADE
    );

CREATE INDEX "idx_sbom_component__sbom_id" ON "sbom_component" ("sbom_id");
CREATE INDEX "idx_sbom_component__name_key" ON "sbom_component" ("name_key");
CREATE INDEX "idx_sbom_component__purl_key" ON "sbom_component" ("purl_key");
CREATE INDEX "idx_sbom_component__version" ON "sbom_component" ("version");

ALTER TABLE "artifact_sbom" ADD COLUMN IF NOT EXISTS "indexed_component_count" integer;
