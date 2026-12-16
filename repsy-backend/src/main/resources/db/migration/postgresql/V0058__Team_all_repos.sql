-- RPS-2916: a team's permission on every repository of the instance, the ones created later
-- included (the OS port of Repsy Cloud's org_team.all_repos_permission). NULL: none. A member's
-- permission on a repository counts it like a grant of the team on that repository. The table holds
-- a few rows, so the column and its check need no batching.
SET lock_timeout = '5s';
ALTER TABLE "team" ADD COLUMN IF NOT EXISTS "all_repos_permission" varchar(16);
SET lock_timeout = '5s';
ALTER TABLE "team" ADD CONSTRAINT "ck_team__all_repos_permission"
    CHECK ("all_repos_permission" IN ('READ', 'WRITE', 'MANAGE'));
