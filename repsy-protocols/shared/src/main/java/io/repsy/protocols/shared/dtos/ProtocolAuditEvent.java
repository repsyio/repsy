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
package io.repsy.protocols.shared.dtos;

import io.repsy.protocols.shared.constants.ProtocolAuditActions;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * An audit event a protocol request leaves on its context (RPS-2847). The backend records it, with
 * the caller and the repo of the request, once the request has succeeded.
 *
 * @param action one of {@link ProtocolAuditActions}
 * @param targetType {@link ProtocolAuditActions#TARGET_PACKAGE_VERSION} or {@link
 *     ProtocolAuditActions#TARGET_PACKAGE}
 * @param targetName {@code name@version}, or the package name
 * @param details only keys of {@link ProtocolAuditActions}
 */
public record ProtocolAuditEvent(
    String action, String targetType, String targetName, Map<String, Object> details) {

  /** An event on one version of {@code packageName}. */
  public static ProtocolAuditEvent onVersion(
      final String action, final String packageName, final String version) {
    return onVersion(action, packageName, version, null);
  }

  /** An event on one version of {@code packageName}, with an npm dist-tag. */
  public static ProtocolAuditEvent onVersion(
      final String action,
      final String packageName,
      final String version,
      final @Nullable String tag) {

    final var details = new LinkedHashMap<String, Object>();
    details.put(ProtocolAuditActions.DETAIL_PACKAGE_NAME, packageName);
    details.put(ProtocolAuditActions.DETAIL_VERSION, version);
    if (tag != null) {
      details.put(ProtocolAuditActions.DETAIL_TAG, tag);
    }

    return new ProtocolAuditEvent(
        action,
        ProtocolAuditActions.TARGET_PACKAGE_VERSION,
        packageName + "@" + version,
        Map.copyOf(details));
  }

  /** An event on a whole package. */
  public static ProtocolAuditEvent onPackage(final String action, final String packageName) {
    return new ProtocolAuditEvent(
        action,
        ProtocolAuditActions.TARGET_PACKAGE,
        packageName,
        Map.of(ProtocolAuditActions.DETAIL_PACKAGE_NAME, packageName));
  }

  /** An event on an npm dist-tag of a package that names no version (a tag removed). */
  public static ProtocolAuditEvent onPackageTag(
      final String action, final String packageName, final String tag) {
    return new ProtocolAuditEvent(
        action,
        ProtocolAuditActions.TARGET_PACKAGE,
        packageName,
        Map.of(
            ProtocolAuditActions.DETAIL_PACKAGE_NAME,
            packageName,
            ProtocolAuditActions.DETAIL_TAG,
            tag));
  }
}
