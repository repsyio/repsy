-- RPS-2877: the teams of the instance (epic RPS-2868, the OS port of Repsy Cloud's organization
-- teams, RPS-2873). A team groups users and grants them a permission on repositories; a member's
-- permission on a repository is the highest of their own (their role) and their teams' grants. The
-- slug is the team's name in the API, unique in the instance. The members and the grants go with
-- the team, the user or the repository (ON DELETE CASCADE). New tables, so they need no
-- lock_timeout and their indexes no CONCURRENTLY.
CREATE TABLE IF NOT EXISTS "team" (
    "id"           uuid          PRIMARY KEY,
    "name"         varchar(100)  NOT NULL,
    "slug"         varchar(100)  NOT NULL,
    "description"  varchar(300),
    "created_at"   timestamp     NOT NULL,
    CONSTRAINT "uk_team__slug" UNIQUE ("slug")
    );

CREATE TABLE IF NOT EXISTS "team_member" (
    "id"          uuid       PRIMARY KEY,
    "team_id"     uuid       NOT NULL,
    "user_id"     uuid       NOT NULL,
    "created_at"  timestamp  NOT NULL,
    CONSTRAINT "uk_team_member__team_id_user_id" UNIQUE ("team_id", "user_id"),
    CONSTRAINT "fk_team_member__team" FOREIGN KEY ("team_id")
        REFERENCES "team" ("id") ON DELETE CASCADE,
    CONSTRAINT "fk_team_member__user" FOREIGN KEY ("user_id")
        REFERENCES "users" ("id") ON DELETE CASCADE
    );

CREATE INDEX IF NOT EXISTS "idx_team_member__user_id" ON "team_member" ("user_id");

CREATE TABLE IF NOT EXISTS "team_repo" (
    "id"          uuid       PRIMARY KEY,
    "team_id"     uuid       NOT NULL,
    "repo_id"     uuid       NOT NULL,
    "can_read"    boolean    NOT NULL,
    "can_write"   boolean    NOT NULL,
    "can_manage"  boolean    NOT NULL,
    "created_at"  timestamp  NOT NULL,
    CONSTRAINT "uk_team_repo__team_id_repo_id" UNIQUE ("team_id", "repo_id"),
    CONSTRAINT "fk_team_repo__team" FOREIGN KEY ("team_id")
        REFERENCES "team" ("id") ON DELETE CASCADE,
    CONSTRAINT "fk_team_repo__repo" FOREIGN KEY ("repo_id")
        REFERENCES "repo" ("id") ON DELETE CASCADE
    );

CREATE INDEX IF NOT EXISTS "idx_team_repo__repo_id" ON "team_repo" ("repo_id");
