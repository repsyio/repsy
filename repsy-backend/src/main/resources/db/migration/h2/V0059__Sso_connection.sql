-- RPS-2930: the SSO connection of the instance (epic RPS-2928). Same statements as the PostgreSQL V0059.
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
