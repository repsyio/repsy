-- RPS-2846: the audit log (epic RPS-2845). One row per recorded action: who (actor_type, actor_id,
-- actor_name and, for a token, credential_name), from where (channel, source_ip, user_agent), what
-- (action, target_type, target_name, repo_id and repo_name) and with what outcome. Rows are only
-- inserted and, past repsy.audit.retention, deleted by AuditPurgeTask. There is no foreign key: the
-- names are snapshots, so a row stays readable after its repo, user or token is gone. details is a
-- small JSON object (at most 4 KB, never a secret). A new table, so it needs no lock_timeout and its
-- indexes no CONCURRENTLY.
CREATE TABLE IF NOT EXISTS "audit_event" (
    "id"              uuid         PRIMARY KEY,
    "created_at"      timestamp    NOT NULL,
    "actor_type"      varchar(16)  NOT NULL,
    "actor_id"        uuid,
    "actor_name"      varchar(255) NOT NULL,
    "credential_name" varchar(255),
    "channel"         varchar(16)  NOT NULL,
    "source_ip"       varchar(64),
    "user_agent"      varchar(200),
    "action"          varchar(64)  NOT NULL,
    "target_type"     varchar(32)  NOT NULL,
    "target_name"     varchar(512) NOT NULL,
    "repo_id"         uuid,
    "repo_name"       varchar(255),
    "outcome"         varchar(16)  NOT NULL,
    "details"         text
    );

CREATE INDEX "idx_audit_event__created_at" ON "audit_event" ("created_at");
CREATE INDEX "idx_audit_event__repo_id_created_at" ON "audit_event" ("repo_id", "created_at");
