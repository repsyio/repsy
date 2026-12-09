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
package io.repsy.os.shared.audit.utils;

import io.repsy.os.shared.audit.dtos.AuditActor;
import io.repsy.os.shared.audit.dtos.AuditChannel;
import jakarta.servlet.http.HttpServletRequest;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Knows who the caller of the current request is, for the audit log (RPS-2846). The code that
 * authenticates a request ({@code PanelAuthHelper}, {@code ProtocolAuthService}) hands the actor to
 * {@link #remember} once it has proved the credential; {@code AuditEventService} reads it back for
 * every event of that request. It is kept in the request's attributes, so it ends with the request
 * and never leaks into another one on the same thread.
 *
 * <p>Outside a request (a scheduled task) the actor is {@link AuditActor#system()}; inside one that
 * authenticated nobody it is {@link AuditActor#anonymous()}.
 */
public final class AuditCallerUtils {

  public static final String ACTOR_ATTRIBUTE = AuditCallerUtils.class.getName() + ".actor";
  public static final String CHANNEL_ATTRIBUTE = AuditCallerUtils.class.getName() + ".channel";

  private static final ThreadLocal<Boolean> SYSTEM_RUN = new ThreadLocal<>();

  private static final int MAX_SOURCE_IP = 64;
  private static final int MAX_USER_AGENT = 200;

  /**
   * Remembers the authenticated caller of the current request; outside a request it does nothing.
   */
  public static void remember(final AuditActor actor) {

    final var attributes = RequestContextHolder.getRequestAttributes();

    if (attributes != null) {
      attributes.setAttribute(ACTOR_ATTRIBUTE, actor, RequestAttributes.SCOPE_REQUEST);
    }
  }

  /**
   * Marks the current request as one of the protocol routes (RPS-2847): its actor is then reported
   * on {@link AuditChannel#PROTOCOL}, whichever credential it used. Outside a request it does
   * nothing.
   */
  public static void rememberProtocolRequest() {

    final var attributes = RequestContextHolder.getRequestAttributes();

    if (attributes != null) {
      attributes.setAttribute(
          CHANNEL_ATTRIBUTE, AuditChannel.PROTOCOL, RequestAttributes.SCOPE_REQUEST);
    }
  }

  /**
   * Runs the instance's own work (a retention or cleanup run, RPS-2847): every event it records is
   * the system's, even on a thread that serves a request, and {@link #isSystemRun} tells the
   * listeners that record one event per deleted version to leave them to the run's own event.
   */
  public static void runAsSystem(final Runnable work) {

    final var outer = SYSTEM_RUN.get();
    SYSTEM_RUN.set(Boolean.TRUE);

    try {
      work.run();
    } finally {
      if (outer == null) {
        SYSTEM_RUN.remove();
      }
    }
  }

  /** Whether the current thread is in {@link #runAsSystem}. */
  public static boolean isSystemRun() {
    return Boolean.TRUE.equals(SYSTEM_RUN.get());
  }

  /** The actor of the current request, or the system outside one. */
  public static AuditActor current() {

    final var attributes = RequestContextHolder.getRequestAttributes();

    if (attributes == null || isSystemRun()) {
      return AuditActor.system();
    }

    final var actor =
        attributes.getAttribute(ACTOR_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST)
                instanceof AuditActor remembered
            ? remembered
            : AuditActor.anonymous();

    return attributes.getAttribute(CHANNEL_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST)
            instanceof AuditChannel channel
        ? actor.withChannel(channel)
        : actor;
  }

  /**
   * The client address of the current request. {@code server.forward-headers-strategy: native}
   * makes it the client behind a trusted reverse proxy.
   */
  public static @Nullable String sourceIp() {

    final var request = currentRequest();

    return request == null ? null : truncate(request.getRemoteAddr(), MAX_SOURCE_IP);
  }

  /** The {@code User-Agent} of the current request, cut to the column's 200 characters. */
  public static @Nullable String userAgent() {

    final var request = currentRequest();

    return request == null
        ? null
        : truncate(request.getHeader(HttpHeaders.USER_AGENT), MAX_USER_AGENT);
  }

  private static @Nullable HttpServletRequest currentRequest() {

    return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes servlet
        ? servlet.getRequest()
        : null;
  }

  public static @Nullable String truncate(final @Nullable String value, final int max) {

    if (value == null) {
      return null;
    }

    return value.length() <= max ? value : value.substring(0, max);
  }

  private AuditCallerUtils() {}
}
