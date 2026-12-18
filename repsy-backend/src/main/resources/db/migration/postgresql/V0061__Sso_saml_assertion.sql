-- RPS-2932: the SAML assertion ids a sign-in used (SHA-256), kept until the assertion expires, so a
-- captured response cannot sign in twice. Purged with the other expired sign-in rows.
CREATE TABLE IF NOT EXISTS "sso_saml_assertion" (
    "id"              uuid          PRIMARY KEY,
    "assertion_hash"  varchar(64)   NOT NULL,
    "expires_at"      timestamp     NOT NULL,
    CONSTRAINT "uk_sso_saml_assertion__assertion_hash" UNIQUE ("assertion_hash")
    );
