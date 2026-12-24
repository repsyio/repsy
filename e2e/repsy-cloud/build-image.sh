#!/usr/bin/env bash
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

# RPS-2954: builds the image of the encrypted storage leg: the Repsy image under test (BASE_IMAGE) with the
# Repsy Cloud storage plugin in /app/ext, the way repsy-mono builds repo.repsy.io/repsy/os/repsy-s3.
#
#   build-image.sh <base image> <target image>
#
# The plugin (repsy/repsy-os-storage-s3) lives in the private repsy-mono repository, which is not vendored
# here. REPSY_E2E_MONO_DIR names a checkout of it: the plugin is built there (mvn package -pl
# repsy/repsy-os-storage-s3 -am, which needs the repsy-ext-maven credentials in ~/.m2/settings.xml, see
# repsy-mono's AGENTS.md) against the Repsy OS sources of its repsy/repsy-os folder, and the image is built
# from repsy-mono's own plugin Dockerfile on top of BASE_IMAGE. CI checks this repository out into that folder,
# so the plugin compiles against the very code under test. REPSY_E2E_PLUGIN_BUILT=1 skips the Maven build
# (target/repsy-os-storage-s3.jar and target/ext exist already).
set -euo pipefail

if [ $# -ne 2 ]; then
  echo "usage: $0 <base image> <target image>" >&2
  exit 2
fi
BASE_IMAGE="$1"
TARGET_IMAGE="$2"
MONO_DIR="${REPSY_E2E_MONO_DIR:-}"
if [ -z "$MONO_DIR" ] || [ ! -f "$MONO_DIR/repsy/repsy-os-storage-s3/Dockerfile" ]; then
  echo "REPSY_E2E_MONO_DIR must name a repsy-mono checkout (it holds repsy/repsy-os-storage-s3, the Repsy Cloud" >&2
  echo "storage plugin), or set REPSY_E2E_ENCRYPTED_IMAGE to an image that already has the plugin in /app/ext." >&2
  echo "See e2e/README.md \"Encrypted storage leg\"." >&2
  exit 1
fi
PLUGIN_DIR="$MONO_DIR/repsy/repsy-os-storage-s3"

if [ "${REPSY_E2E_PLUGIN_BUILT:-}" != "1" ]; then
  echo "Building the Repsy Cloud storage plugin in $MONO_DIR (against $(git -C "$MONO_DIR/repsy/repsy-os" log -1 --format='%h %s' 2>/dev/null || echo 'its repsy/repsy-os'))"
  # REPSY_E2E_MAVEN_SETTINGS: a settings file in place of ~/.m2/settings.xml (CI: maven-settings.xml next to this script).
  settings=()
  if [ -n "${REPSY_E2E_MAVEN_SETTINGS:-}" ]; then
    settings=(-s "$REPSY_E2E_MAVEN_SETTINGS")
  fi
  mvn -B -ntp -q "${settings[@]}" -f "$MONO_DIR/pom.xml" package -pl repsy/repsy-os-storage-s3 -am \
    -DskipTests -Dcheckstyle.skip -Dfmt.skip -Drat.skip -Djacoco.skip -Dspotbugs.skip -Dmaven.javadoc.skip
fi
test -f "$PLUGIN_DIR/target/repsy-os-storage-s3.jar"
test -d "$PLUGIN_DIR/target/ext"

# repsy-mono's Dockerfile takes the base image as OS_IMAGE:OS_TAG. A local image works with the default
# (docker) builder, which sees the local image store.
base_repo="${BASE_IMAGE%:*}"
base_tag="${BASE_IMAGE##*:}"
if [ "$base_repo" = "$BASE_IMAGE" ]; then
  base_tag=latest
fi
DOCKER_BUILDKIT=1 docker build -q \
  --build-arg "OS_IMAGE=$base_repo" --build-arg "OS_TAG=$base_tag" \
  -t "$TARGET_IMAGE" "$PLUGIN_DIR" > /dev/null
echo "Built $TARGET_IMAGE: $BASE_IMAGE with the Repsy Cloud storage plugin in /app/ext"
