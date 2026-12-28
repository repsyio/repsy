-- RPS-2977: proxy repositories. A repo with proxy_enabled answers a file it does not hold from its
-- upstreams (proxy), the lowest priority first, and keeps it with cache_enabled. The password is
-- encrypted with PROXY_ENCRYPT_KEY. The columns have a constant default: a catalog-only change.
SET lock_timeout = '5s';

ALTER TABLE "repo" ADD COLUMN IF NOT EXISTS "proxy_enabled" boolean DEFAULT false NOT NULL;

ALTER TABLE "repo" ADD COLUMN IF NOT EXISTS "cache_enabled" boolean DEFAULT false NOT NULL;

CREATE TABLE IF NOT EXISTS "proxy" (
    "id"                       uuid           PRIMARY KEY,
    "repo_id"                  uuid           NOT NULL,
    "url"                      varchar(2048)  NOT NULL,
    "active"                   boolean        NOT NULL,
    "priority"                 integer        NOT NULL,
    "ssl_validation_disabled"  boolean        NOT NULL,
    "connection_timeout"       integer        NOT NULL,
    "private_proxy"            boolean        NOT NULL,
    "username"                 varchar(255),
    "password"                 varchar(2048),
    "created_at"               timestamp      NOT NULL,
    CONSTRAINT "uq_proxy__repo_id_url" UNIQUE ("repo_id", "url"),
    CONSTRAINT "fk_proxy__repo" FOREIGN KEY ("repo_id") REFERENCES "repo" ("id") ON DELETE CASCADE
    );
