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
package io.repsy.os.shared.audit.mappers;

import io.repsy.os.generated.model.AuditAction;
import io.repsy.os.generated.model.AuditEventItem;
import io.repsy.os.shared.audit.entities.AuditEvent;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Maps a stored audit event to its wire item (RPS-2848). Hand written: the details column is JSON
 * text that becomes a map, and the action code becomes the spec's enum.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AuditEventMapper {

  private static final TypeReference<LinkedHashMap<String, Object>> DETAILS =
      new TypeReference<>() {};

  private final ObjectMapper objectMapper;

  public AuditEventItem toItem(final AuditEvent event) {
    return new AuditEventItem()
        .id(event.getId())
        .createdAt(event.getCreatedAt())
        .actorType(event.getActorType())
        .actorName(event.getActorName())
        .credentialName(event.getCredentialName())
        .channel(event.getChannel())
        .sourceIp(event.getSourceIp())
        .userAgent(event.getUserAgent())
        .action(AuditAction.fromValue(event.getAction()))
        .targetType(event.getTargetType())
        .targetName(event.getTargetName())
        .repoName(event.getRepoName())
        .outcome(event.getOutcome())
        .details(this.detailsOf(event));
  }

  private Map<String, Object> detailsOf(final AuditEvent event) {
    final var json = event.getDetails();

    if (json == null || json.isBlank()) {
      return new LinkedHashMap<>();
    }

    try {
      return this.objectMapper.readValue(json, DETAILS);
    } catch (final JacksonException e) {
      log.warn("Audit event {} has unreadable details", event.getId(), e);
      return new LinkedHashMap<>();
    }
  }
}
