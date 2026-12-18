-- RPS-2933: an ADMIN suspends a user that the SSO connection manages (epic RPS-2928). A suspended
-- user keeps its row; its sessions and tokens end and its next sign-in is refused until it is
-- reactivated. users.suspended_at is NULL while the user is not suspended. A nullable column with no
-- default is a catalog-only change.
SET lock_timeout = '5s';

ALTER TABLE "users" ADD COLUMN "suspended_at" timestamp;
