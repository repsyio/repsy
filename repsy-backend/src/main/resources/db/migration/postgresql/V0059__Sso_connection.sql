-- RPS-2930: the single sign-on connection of the instance (epic RPS-2928), the OS counterpart of
-- Repsy Cloud's sso_connection without the organization. At most one row: "singleton" is always
-- true and unique. The OIDC client secret is stored encrypted (v1:sso:..., SSO_ENCRYPT_KEY); the
-- SAML service provider key comes from the environment and is not stored. allowed_domains holds
-- the admin-typed e-mail domains, lower case and comma separated; empty lets every user of the IdP
-- in. require_sso is applied by the sign-in stories. A new table, so it needs no lock_timeout.
CREATE TABLE IF NOT EXISTS "sso_connection" (
    "id"                uuid           PRIMARY KEY,
    "singleton"         boolean        DEFAULT TRUE NOT NULL,
    "protocol"          varchar(8)     NOT NULL,
    "enabled"           boolean        NOT NULL,
    "require_sso"       boolean        NOT NULL,
    "issuer"            varchar(512),
    "client_id"         varchar(255),
    "client_secret"     varchar(4096),
    "scopes"            varchar(255),
    "groups_claim"      varchar(128),
    "idp_entity_id"     varchar(512),
    "idp_sso_url"       varchar(512),
    "idp_certificates"  text,
    "idp_metadata_url"  varchar(512),
    "groups_attribute"  varchar(255),
    "allowed_domains"   text           DEFAULT '' NOT NULL,
    "created_at"        timestamp      NOT NULL,
    "updated_at"        timestamp      NOT NULL,
    CONSTRAINT "uk_sso_connection__singleton" UNIQUE ("singleton"),
    CONSTRAINT "ck_sso_connection__singleton" CHECK ("singleton"),
    CONSTRAINT "ck_sso_connection__protocol" CHECK ("protocol" IN ('OIDC', 'SAML'))
    );
