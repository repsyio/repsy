/*
 * Copyright 2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.repsy.protocols.shared.constants;

/**
 * The audit action codes the protocol modules emit (RPS-2847, epic RPS-2845), with the target types
 * and detail keys they use. The backend's {@code AuditActions} names them too. A code is a client
 * contract (the panel, {@code rp} and exports read it): it is never renamed or reused.
 */
public final class ProtocolAuditActions {

  /** A new version of a package was published (Docker: see {@link #DOCKER_TAG_PUSH}). */
  public static final String PACKAGE_VERSION_PUBLISH = "package.version.publish";

  /** A version was deleted (npm unpublish, a panel or protocol delete). */
  public static final String PACKAGE_VERSION_DELETE = "package.version.delete";

  /** A whole package was deleted at once. */
  public static final String PACKAGE_DELETE = "package.delete";

  public static final String PACKAGE_VERSION_YANK = "package.version.yank";
  public static final String PACKAGE_VERSION_UNYANK = "package.version.unyank";
  public static final String PACKAGE_VERSION_UNLIST = "package.version.unlist";
  public static final String PACKAGE_VERSION_RELIST = "package.version.relist";
  public static final String PACKAGE_VERSION_DEPRECATE = "package.version.deprecate";

  public static final String NPM_DIST_TAG_ADD = "npm.dist-tag.add";
  public static final String NPM_DIST_TAG_REMOVE = "npm.dist-tag.remove";

  /** A Docker or OCI tag was pushed: one event per tag, not per blob or manifest. */
  public static final String DOCKER_TAG_PUSH = "docker.tag.push";

  /** A Docker or OCI tag was deleted. */
  public static final String DOCKER_TAG_DELETE = "docker.tag.delete";

  /** Target type of a version ({@code name@version}) or a Docker tag ({@code image:tag}). */
  public static final String TARGET_PACKAGE_VERSION = "package-version";

  /** Target type of a whole package. */
  public static final String TARGET_PACKAGE = "package";

  /** Detail key: the package (npm scoped name, Maven {@code group:artifact}, Docker image). */
  public static final String DETAIL_PACKAGE_NAME = "packageName";

  /** Detail key: the version (or the Docker tag). */
  public static final String DETAIL_VERSION = "version";

  /** Detail key: an npm dist-tag. */
  public static final String DETAIL_TAG = "tag";

  private ProtocolAuditActions() {}
}
