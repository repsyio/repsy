-- RPS-2799, RPS-2802: the retention policy of a repo and the history of its runs. One policy row per
-- repo, created disabled on first read, so nothing is deleted until a manager of the repo enables
-- it. A run deletes the package versions the rules select through the format's own delete path and
-- records each one in retention_run_version. New tables, so they need no lock_timeout and their
-- indexes no CONCURRENTLY.
CREATE TABLE IF NOT EXISTS "retention_policy" (
    "repo_id"            uuid        PRIMARY KEY,
    "enabled"            boolean     NOT NULL DEFAULT FALSE,
    "cadence"            varchar(16) NOT NULL,
    "package_regex"      text        NOT NULL DEFAULT '.*',
    "keep_version_regex" text,
    "keep_last_n"        integer     NOT NULL DEFAULT 10,
    "keep_days"          integer     NOT NULL DEFAULT 30,
    "prerelease_only"    boolean     NOT NULL DEFAULT FALSE,
    "run_requested"      boolean     NOT NULL DEFAULT FALSE,
    "last_run_at"        timestamp,
    "next_run_at"        timestamp,
    "created_at"         timestamp   NOT NULL,
    "updated_at"         timestamp   NOT NULL,
    CONSTRAINT "fk_retention_policy__repo_id"
    FOREIGN KEY ("repo_id") REFERENCES "repo" ("id") ON DELETE CASCADE
    );

CREATE INDEX "idx_retention_policy__due" ON "retention_policy" ("enabled", "next_run_at");

CREATE TABLE IF NOT EXISTS "retention_run" (
    "id"               uuid          PRIMARY KEY,
    "repo_id"          uuid          NOT NULL,
    "manual"           boolean       NOT NULL,
    "status"           varchar(16)   NOT NULL,
    "deleted_versions" integer       NOT NULL DEFAULT 0,
    "failed_versions"  integer       NOT NULL DEFAULT 0,
    "freed_bytes"      bigint        NOT NULL DEFAULT 0,
    "error_message"    varchar(1024),
    "started_at"       timestamp     NOT NULL,
    "finished_at"      timestamp,
    CONSTRAINT "fk_retention_run__repo_id"
    FOREIGN KEY ("repo_id") REFERENCES "repo" ("id") ON DELETE CASCADE
    );

CREATE INDEX "idx_retention_run__repo_id_started_at" ON "retention_run" ("repo_id", "started_at");
CREATE INDEX "idx_retention_run__started_at" ON "retention_run" ("started_at");

CREATE TABLE IF NOT EXISTS "retention_run_version" (
    "id"           uuid         PRIMARY KEY,
    "run_id"       uuid         NOT NULL,
    "package_name" varchar(512) NOT NULL,
    "version"      varchar(255) NOT NULL,
    "freed_bytes"  bigint       NOT NULL DEFAULT 0,
    "deleted_at"   timestamp    NOT NULL,
    CONSTRAINT "fk_retention_run_version__run_id"
    FOREIGN KEY ("run_id") REFERENCES "retention_run" ("id") ON DELETE CASCADE
    );

CREATE INDEX "idx_retention_run_version__run_id" ON "retention_run_version" ("run_id");
