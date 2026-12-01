-- RPS-2784: a Docker repo can serve manifests by digest only, so a tag that is moved never changes
-- what a client pulls. Docker only; the column exists on every repo row and is false for all of
-- them. A constant default is stored in the catalog without rewriting the table.
SET lock_timeout = '5s';

ALTER TABLE "repo" ADD COLUMN IF NOT EXISTS "digest_only_pull" boolean NOT NULL DEFAULT false;
