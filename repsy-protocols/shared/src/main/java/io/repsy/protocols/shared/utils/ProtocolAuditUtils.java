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
package io.repsy.protocols.shared.utils;

import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.protocols.shared.dtos.ProtocolAuditEvent;
import java.util.ArrayList;
import java.util.List;

/**
 * Carries the audit events of a protocol request on its {@link ProtocolContext} (RPS-2847). A
 * protocol facade or handler adds one once its change is done; the backend's audit post-processor
 * records them after the handler returned. A request that failed records nothing, because its
 * handler threw before it added the event, and the post-processors do not run.
 */
public final class ProtocolAuditUtils {

  private static final String AUDIT_EVENTS = "auditEvents";

  /** Adds an event to the request's context. */
  public static void add(final ProtocolContext context, final ProtocolAuditEvent event) {

    final List<ProtocolAuditEvent> existing = context.getProperty(AUDIT_EVENTS);
    final var events = existing == null ? new ArrayList<ProtocolAuditEvent>() : existing;

    events.add(event);
    context.addProperty(AUDIT_EVENTS, events);
  }

  /** The events of the request, in the order they were added. */
  public static List<ProtocolAuditEvent> events(final ProtocolContext context) {

    final List<ProtocolAuditEvent> events = context.getProperty(AUDIT_EVENTS);

    return events == null ? List.of() : List.copyOf(events);
  }

  private ProtocolAuditUtils() {}
}
