-- RPS-2950 (epic RPS-2948): the data keys of the storage encryption. Each repository has a 256-bit
-- data key that encrypts the content of its objects (STORAGE_ENCRYPTION_ENABLED); the key is stored
-- wrapped by the master key (STORAGE_ENCRYPT_KEY), in the SecretCipherService format
-- "v1:storage:<base64>". The header of every encrypted object names its key by id, so a repository
-- may hold several keys (a rotation adds one; the newest encrypts new objects).
-- repo_id has no foreign key on purpose: an object encrypted with a key may be in the storage before
-- the transaction that created its repository commits, so a key is created in a transaction of its
-- own and outlives a rollback. Deleting the keys of a purged repository is the crypto-shredding of
-- RPS-2952.
CREATE TABLE IF NOT EXISTS "repo_storage_key" (
    "id"           uuid           PRIMARY KEY,
    "repo_id"      uuid           NOT NULL,
    "wrapped_key"  varchar(255)   NOT NULL,
    "created_at"   timestamp      NOT NULL
    );

CREATE INDEX IF NOT EXISTS "idx_repo_storage_key__repo_id" ON "repo_storage_key" ("repo_id");
