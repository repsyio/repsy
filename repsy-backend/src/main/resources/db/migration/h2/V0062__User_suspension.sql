-- RPS-2933: the H2 twin of the PostgreSQL V0062 (users.suspended_at, NULL while not suspended).
ALTER TABLE "users" ADD COLUMN "suspended_at" timestamp;
