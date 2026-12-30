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

set -eu

: "${API_BASE_URL:=}"
: "${REPO_BASE_URL:=http://localhost:9090}"

STATIC_ENV_FILE="./static/assets/static-env.js"

if [ -f "$STATIC_ENV_FILE" ]; then
  sed -i \
    -e "s|__API_BASE_URL__|${API_BASE_URL}|g" \
    -e "s|__REPO_BASE_URL__|${REPO_BASE_URL}|g" \
    "$STATIC_ENV_FILE"
fi

# RPS-1401: before this release the image stored artifacts in /home/appuser/.repsy (the writable
# layer, unless the operator mounted it). The image default is now /app/data/storage, on the volume.
# When the default is in effect, is still empty and the old directory holds data, keep using the old
# directory, so an upgraded container that mounted it does not start with an empty repository.
LEGACY_STORAGE_DIR="${HOME:-/home/appuser}/.repsy"
DEFAULT_STORAGE_DIR="/app/data/storage"
if [ "${STORAGE_BASE_PATH:-}" = "$DEFAULT_STORAGE_DIR" ] \
   && [ -z "$(ls -A "$DEFAULT_STORAGE_DIR" 2>/dev/null || true)" ] \
   && [ -n "$(ls -A "$LEGACY_STORAGE_DIR" 2>/dev/null || true)" ]; then
  export STORAGE_BASE_PATH="$LEGACY_STORAGE_DIR"
  echo "WARN: $LEGACY_STORAGE_DIR holds artifacts and $DEFAULT_STORAGE_DIR is empty: keeping" \
       "STORAGE_BASE_PATH=$LEGACY_STORAGE_DIR. Move its content into the /app/data volume" \
       "(for example: docker cp the directory to /app/data/storage) or set STORAGE_BASE_PATH" \
       "explicitly; see https://docs.repsy.io/os/administration/upgrading-repsy-open-source/ (RPS-1401)." >&2
fi

# RPS-2971: `restore [latest|<backup name>]` restores a database backup into the empty database of a new
# installation before the migrations, then starts as usual (repsy-docs, "Backing Up and Restoring the Database"). Run it
# once: a later start with it fails, because the database is no longer empty.
if [ "${1:-}" = "restore" ]; then
  export REPSY_BACKUP_RESTORE="${2:-latest}"
  echo "INFO: restoring the database backup '$REPSY_BACKUP_RESTORE' into the empty database" >&2
fi

# RPS-2646: -XX:-UseBASE64Intrinsics turns off the AVX-512 VBMI Base64 decoder intrinsic, which writes past its
# buffer on a malformed input (CVE-2026-114938, "Java4Shell"; reachable before authentication through Bearer
# tokens and Basic auth headers). Only x86-64 CPUs with AVX-512 VBMI are affected; elsewhere the flag changes
# nothing. Remove it once the base image carries a fixed JDK (Temurin 25.0.5.1 or later).

# RPS-2580: a storage backend (or any other extension) ships as a jar in /app/ext, usually copied there
# by a derived image. With at least one jar there, start Spring Boot's PropertiesLauncher, which adds
# the directory to the classpath, instead of `java -jar`. With none (or no directory) nothing changes.
# RPS-2970: `migrate-storage` (the container's argument) runs the migration to encrypted storage
# (STORAGE_MIGRATION_TARGET) in the foreground and exits with its result: 0 once every object is
# copied and verified. Run it while the server is stopped, right before the switch.
APP_ARGS=""
if [ "${1:-}" = "migrate-storage" ]; then
  APP_ARGS="--repsy.storage.migration.command=true"
fi

EXT_DIR="${REPSY_EXT_DIR:-/app/ext}"
if [ -n "$(find "$EXT_DIR" -maxdepth 1 -name '*.jar' 2>/dev/null | head -n 1)" ]; then
  echo "INFO: jars found in $EXT_DIR: starting with PropertiesLauncher (loader.path=$EXT_DIR)" >&2
  # shellcheck disable=SC2086 # APP_ARGS is empty or one word
  exec java -XX:-UseBASE64Intrinsics -Dloader.path="$EXT_DIR" -cp app.jar org.springframework.boot.loader.launch.PropertiesLauncher $APP_ARGS
fi

# shellcheck disable=SC2086 # APP_ARGS is empty or one word
exec java -XX:-UseBASE64Intrinsics -jar app.jar $APP_ARGS
