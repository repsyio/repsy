#!/bin/sh
# Copyright 2026 the original author or authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#      https://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.

# RPS-2954: the minio-mc service of docker-compose.stack-encrypted.yml. Creates the bucket that stands in for
# B2's repsy-vault and two users that stand in for the short-lived keys Repsy Cloud mints (RPS-2968): both
# limited to the account prefix, one read-write and one read-only. Then it stays up, so the @encrypted specs
# can `docker exec` mc into it to read the raw bucket (alias "vault", as the root user).
set -eu

until mc alias set vault http://minio:9000 "$MINIO_ROOT_USER" "$MINIO_ROOT_PASSWORD" > /dev/null 2>&1; do
  sleep 1
done

mc mb --ignore-existing "vault/$VAULT_BUCKET"

policy() {
  # $1 policy name, $2 object actions
  cat > "/tmp/$1.json" <<JSON
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Effect": "Allow",
      "Action": ["s3:GetBucketLocation"],
      "Resource": ["arn:aws:s3:::$VAULT_BUCKET"]
    },
    {
      "Effect": "Allow",
      "Action": ["s3:ListBucket"],
      "Resource": ["arn:aws:s3:::$VAULT_BUCKET"],
      "Condition": {"StringLike": {"s3:prefix": ["$VAULT_PREFIX*"]}}
    },
    {
      "Effect": "Allow",
      "Action": [$2],
      "Resource": ["arn:aws:s3:::$VAULT_BUCKET/$VAULT_PREFIX*"]
    }
  ]
}
JSON
  mc admin policy create vault "$1" "/tmp/$1.json"
}

policy e2e-account-rw '"s3:GetObject", "s3:PutObject", "s3:DeleteObject", "s3:AbortMultipartUpload", "s3:ListMultipartUploadParts"'
policy e2e-account-ro '"s3:GetObject"'

mc admin user add vault "$RW_ACCESS_KEY" "$RW_SECRET_KEY"
mc admin user add vault "$RO_ACCESS_KEY" "$RO_SECRET_KEY"
mc admin policy attach vault e2e-account-rw --user "$RW_ACCESS_KEY"
mc admin policy attach vault e2e-account-ro --user "$RO_ACCESS_KEY"

touch /tmp/minio-ready
echo "minio-mc: bucket $VAULT_BUCKET, users $RW_ACCESS_KEY (read-write) and $RO_ACCESS_KEY (read-only) on $VAULT_PREFIX"
exec sleep infinity
