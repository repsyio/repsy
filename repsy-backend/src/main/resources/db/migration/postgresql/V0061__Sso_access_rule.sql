-- RPS-2934: the access rules of the SSO connection (epic RPS-2928, decision 8), the OS counterpart
-- of Repsy Cloud's RPS-2863. A rule gives the users of an IdP group (group_name), or every SSO user
-- (NULL), either a team (team_id) or the ADMIN role (role); exactly one of the two. The rules are
-- applied at each SSO sign-in. A rule goes with the connection or its team (ON DELETE CASCADE).
-- team_member.source and users.role_source mark what a rule made (SSO) apart from what an ADMIN
-- granted by hand (MANUAL, every existing row): a sign-in adds and removes only the SSO ones.
-- team_member.sso_rule_id names the rule that made a membership, for the audit log. The ALTERs add
-- columns with a constant default to small tables, a catalog-only change.
CREATE TABLE IF NOT EXISTS "sso_access_rule" (
    "id"             uuid           PRIMARY KEY,
    "connection_id"  uuid           NOT NULL,
    "group_name"     varchar(255),
    "team_id"        uuid,
    "role"           varchar(20),
    "created_at"     timestamp      NOT NULL,
    "updated_at"     timestamp      NOT NULL,
    CONSTRAINT "fk_sso_access_rule__connection" FOREIGN KEY ("connection_id")
        REFERENCES "sso_connection" ("id") ON DELETE CASCADE,
    CONSTRAINT "fk_sso_access_rule__team" FOREIGN KEY ("team_id")
        REFERENCES "team" ("id") ON DELETE CASCADE,
    CONSTRAINT "ck_sso_access_rule__target" CHECK (
        ("team_id" IS NOT NULL AND "role" IS NULL) OR ("team_id" IS NULL AND "role" = 'ADMIN'))
    );

CREATE INDEX IF NOT EXISTS "idx_sso_access_rule__connection_id" ON "sso_access_rule" ("connection_id");

CREATE INDEX IF NOT EXISTS "idx_sso_access_rule__team_id" ON "sso_access_rule" ("team_id");

SET lock_timeout = '5s';

ALTER TABLE "team_member" ADD COLUMN "source" varchar(8) DEFAULT 'MANUAL' NOT NULL;

ALTER TABLE "team_member" ADD COLUMN "sso_rule_id" uuid
    REFERENCES "sso_access_rule" ("id") ON DELETE SET NULL;

ALTER TABLE "users" ADD COLUMN "role_source" varchar(8) DEFAULT 'MANUAL' NOT NULL;

