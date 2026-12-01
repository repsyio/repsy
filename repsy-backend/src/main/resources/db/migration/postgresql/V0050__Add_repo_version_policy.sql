-- RPS-2785: the version policy of a repo, which version names an upload may use. NONE (every
-- existing repo) accepts any; SEMVER, CALVER (a calver.org format in version_pattern) and REGEX (a
-- pattern in version_pattern) restrict it. version_policy_exempt_tags is Docker only: tags such as
-- latest, comma-separated, that the policy never checks. Constant defaults and nullable columns are
-- stored in the catalog without rewriting the table.
SET lock_timeout = '5s';

ALTER TABLE "repo" ADD COLUMN IF NOT EXISTS "version_policy" varchar(16) NOT NULL DEFAULT 'NONE';
ALTER TABLE "repo" ADD COLUMN IF NOT EXISTS "version_pattern" varchar(255);
ALTER TABLE "repo" ADD COLUMN IF NOT EXISTS "version_policy_exempt_tags" varchar(2048);
