-- RPS-2818: the components of the stored SBOMs, so a component can be found across repos. A row is
-- written with its SBOM and goes with it (ON DELETE CASCADE). name_key and purl_key are the lower
-- case name and purl, which the search matches by prefix; text_pattern_ops lets LIKE 'abc%' use the
-- index whatever the collation. A new table, so its indexes need no CONCURRENTLY.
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
CREATE INDEX "idx_sbom_component__name_key" ON "sbom_component" ("name_key" text_pattern_ops);
CREATE INDEX "idx_sbom_component__purl_key" ON "sbom_component" ("purl_key" text_pattern_ops);
CREATE INDEX "idx_sbom_component__version" ON "sbom_component" ("version");

-- How many components of the SBOM are in sbom_component: fewer than component_count when the SBOM
-- is above the indexing cap, NULL for an SBOM stored before this migration. A nullable column is
-- stored in the catalog without rewriting the table.
SET lock_timeout = '5s';

ALTER TABLE "artifact_sbom" ADD COLUMN IF NOT EXISTS "indexed_component_count" integer;
