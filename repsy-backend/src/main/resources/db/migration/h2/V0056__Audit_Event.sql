-- RPS-2846: the audit log (epic RPS-2845). Same statements as the PostgreSQL V0056.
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
