-- RPS-2931: OIDC sign-in through the instance's SSO connection (epic RPS-2928).
-- sso_login_request: a started sign-in (state and nonce only as SHA-256, the PKCE verifier and the
--   redirect URI the IdP was given), used once and for 10 minutes.
-- sso_identity: the IdP's person (connection, subject) and the user it signs in to.
-- sso_handoff_code: the one-time code (SHA-256, 60 seconds) the panel exchanges for tokens.
-- sso_link_request: a sign-in that named an existing user, which that user finishes after one
--   password sign-in (decision 6), 10 minutes.
-- users.sso_connection_id marks a user managed by the connection; a user made by SSO (JIT) has no
-- password, so users.hash may be NULL. Both are catalog-only changes of a small table.
CREATE TABLE IF NOT EXISTS "sso_login_request" (
    "id"             uuid            PRIMARY KEY,
    "connection_id"  uuid            NOT NULL,
    "state_hash"     varchar(64)     NOT NULL,
    "nonce_hash"     varchar(64)     NOT NULL,
    "code_verifier"  varchar(128)    NOT NULL,
    "redirect_uri"   varchar(2048)   NOT NULL,
    "return_url"     varchar(2048),
    "expires_at"     timestamp       NOT NULL,
    CONSTRAINT "uk_sso_login_request__state_hash" UNIQUE ("state_hash"),
    CONSTRAINT "fk_sso_login_request__connection" FOREIGN KEY ("connection_id")
        REFERENCES "sso_connection" ("id") ON DELETE CASCADE
    );

CREATE TABLE IF NOT EXISTS "sso_identity" (
    "id"             uuid           PRIMARY KEY,
    "connection_id"  uuid           NOT NULL,
    "subject"        varchar(255)   NOT NULL,
    "user_id"        uuid           NOT NULL,
    "email"          varchar(320)   NOT NULL,
    "created_at"     timestamp      NOT NULL,
    "last_login_at"  timestamp      NOT NULL,
    CONSTRAINT "uk_sso_identity__connection_subject" UNIQUE ("connection_id", "subject"),
    CONSTRAINT "fk_sso_identity__connection" FOREIGN KEY ("connection_id")
        REFERENCES "sso_connection" ("id") ON DELETE CASCADE,
    CONSTRAINT "fk_sso_identity__user" FOREIGN KEY ("user_id")
        REFERENCES "users" ("id") ON DELETE CASCADE
    );

CREATE INDEX IF NOT EXISTS "idx_sso_identity__user_id" ON "sso_identity" ("user_id");

CREATE TABLE IF NOT EXISTS "sso_handoff_code" (
    "id"          uuid          PRIMARY KEY,
    "code_hash"   varchar(64)   NOT NULL,
    "user_id"     uuid          NOT NULL,
    "expires_at"  timestamp     NOT NULL,
    CONSTRAINT "uk_sso_handoff_code__code_hash" UNIQUE ("code_hash"),
    CONSTRAINT "fk_sso_handoff_code__user" FOREIGN KEY ("user_id")
        REFERENCES "users" ("id") ON DELETE CASCADE
    );

CREATE TABLE IF NOT EXISTS "sso_link_request" (
    "id"             uuid           PRIMARY KEY,
    "token_hash"     varchar(64)    NOT NULL,
    "connection_id"  uuid           NOT NULL,
    "subject"        varchar(255)   NOT NULL,
    "email"          varchar(320)   NOT NULL,
    "user_id"        uuid           NOT NULL,
    "expires_at"     timestamp      NOT NULL,
    CONSTRAINT "uk_sso_link_request__token_hash" UNIQUE ("token_hash"),
    CONSTRAINT "fk_sso_link_request__connection" FOREIGN KEY ("connection_id")
        REFERENCES "sso_connection" ("id") ON DELETE CASCADE,
    CONSTRAINT "fk_sso_link_request__user" FOREIGN KEY ("user_id")
        REFERENCES "users" ("id") ON DELETE CASCADE
    );

SET lock_timeout = '5s';

ALTER TABLE "users" ADD COLUMN "sso_connection_id" uuid
    REFERENCES "sso_connection" ("id") ON DELETE SET NULL;

ALTER TABLE "users" ALTER COLUMN "hash" DROP NOT NULL;
