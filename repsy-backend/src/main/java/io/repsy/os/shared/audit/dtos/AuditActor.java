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
package io.repsy.os.shared.audit.dtos;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The actor of an audit event.
 *
 * @param type what kind of actor it is
 * @param id the user's id, or the token's id for a token; null when not known
 * @param name the username (for a token, the user it belongs to), or a fixed name for the system
 * @param credentialName the name of the token the user acted with, null for a login
 * @param channel how the action reached Repsy
 */
public record AuditActor(
    AuditActorType type,
    @Nullable UUID id,
    String name,
    @Nullable String credentialName,
    AuditChannel channel) {

  /** The name of the instance's own scheduled work. */
  public static final String SYSTEM_NAME = "system";

  /** The name of an actor that did not sign in. */
  public static final String ANONYMOUS_NAME = "anonymous";

  public static AuditActor user(final UUID userId, final String username) {
    return new AuditActor(AuditActorType.USER, userId, username, null, AuditChannel.PANEL);
  }

  /**
   * A personal access token of {@code username}; a connector token (an MCP client, RPS-2660) acts
   * through the {@link AuditChannel#MCP} channel.
   */
  public static AuditActor accessToken(
      final UUID tokenId, final String username, final String tokenName, final boolean connector) {
    return new AuditActor(
        AuditActorType.ACCESS_TOKEN,
        tokenId,
        username,
        tokenName,
        connector ? AuditChannel.MCP : AuditChannel.PANEL);
  }

  /** Someone who claimed {@code username} but did not prove it (a failed sign-in). */
  public static AuditActor claimed(final @Nullable UUID userId, final String username) {
    return new AuditActor(AuditActorType.USER, userId, username, null, AuditChannel.PANEL);
  }

  /** A deploy token: it belongs to a repo, not a user, so it is named by its own name. */
  public static AuditActor deployToken(final UUID tokenId, final String tokenName) {
    return new AuditActor(
        AuditActorType.DEPLOY_TOKEN, tokenId, tokenName, tokenName, AuditChannel.PROTOCOL);
  }

  /** The same actor, reaching Repsy {@code through} another channel. */
  public AuditActor withChannel(final AuditChannel through) {
    return new AuditActor(this.type, this.id, this.name, this.credentialName, through);
  }

  public static AuditActor system() {
    return new AuditActor(AuditActorType.SYSTEM, null, SYSTEM_NAME, null, AuditChannel.SCHEDULER);
  }

  public static AuditActor anonymous() {
    return new AuditActor(AuditActorType.ANONYMOUS, null, ANONYMOUS_NAME, null, AuditChannel.PANEL);
  }
}
