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
package io.repsy.os.shared.audit.services;

import io.repsy.core.web.utils.LikePatterns;
import io.repsy.os.shared.audit.dtos.AuditEventFilter;
import io.repsy.os.shared.audit.entities.AuditEvent;
import io.repsy.os.shared.audit.repositories.AuditEventRepository;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads the audit log (RPS-2848). Only the filters that are set become predicates, so the planner
 * sees a query it can serve from {@code idx_audit_event__created_at} or {@code
 * idx_audit_event__repo_id_created_at}.
 */
@Service
@RequiredArgsConstructor
public class AuditEventQueryService {

  private static final String CREATED_AT = "createdAt";
  private static final String ID = "id";

  private final AuditEventRepository auditEventRepository;

  /**
   * One page of the matching events; ties of the requested order are broken by id, newest first.
   */
  @Transactional(readOnly = true)
  public Page<AuditEvent> findEvents(final AuditEventFilter filter, final Pageable pageable) {

    final var sort = pageable.getSort().and(Sort.by(Sort.Direction.DESC, ID));
    final var page = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), sort);

    return this.auditEventRepository.findAll(specificationOf(filter), page);
  }

  @Transactional(readOnly = true)
  public long countEvents(final AuditEventFilter filter) {
    return this.auditEventRepository.count(specificationOf(filter));
  }

  /** The newest-first order of an export page. */
  public static Sort newestFirst() {
    return Sort.by(Sort.Direction.DESC, CREATED_AT);
  }

  private static Specification<AuditEvent> specificationOf(final AuditEventFilter filter) {
    return (root, query, cb) -> cb.and(predicatesOf(filter, root, cb).toArray(Predicate[]::new));
  }

  private static List<Predicate> predicatesOf(
      final AuditEventFilter filter, final Root<AuditEvent> root, final CriteriaBuilder cb) {

    final var predicates = new ArrayList<Predicate>();

    if (filter.repoId() != null) {
      predicates.add(cb.equal(root.get("repoId"), filter.repoId()));
    }
    if (filter.repoName() != null) {
      predicates.add(cb.equal(root.get("repoName"), filter.repoName()));
    }
    if (!filter.actions().isEmpty()) {
      predicates.add(root.get("action").in(filter.actions()));
    }
    if (filter.actorType() != null) {
      predicates.add(cb.equal(root.get("actorType"), filter.actorType()));
    }
    if (filter.outcome() != null) {
      predicates.add(cb.equal(root.get("outcome"), filter.outcome()));
    }
    predicates.addAll(textPredicates(filter, root, cb));
    predicates.addAll(timePredicates(filter, root, cb));

    return predicates;
  }

  private static List<Predicate> textPredicates(
      final AuditEventFilter filter, final Root<AuditEvent> root, final CriteriaBuilder cb) {

    final var predicates = new ArrayList<Predicate>();
    final var actorName = filter.actorName();
    final var query = filter.query();

    if (actorName != null && !actorName.isBlank()) {
      predicates.add(
          cb.equal(cb.lower(root.get("actorName")), actorName.strip().toLowerCase(Locale.ROOT)));
    }
    if (query != null && !query.isBlank()) {
      final var pattern = LikePatterns.of("%", query.strip().toLowerCase(Locale.ROOT), "%");

      predicates.add(
          cb.or(
              cb.like(cb.lower(root.get("actorName")), pattern, '\\'),
              cb.like(cb.lower(root.get("targetName")), pattern, '\\')));
    }

    return predicates;
  }

  private static List<Predicate> timePredicates(
      final AuditEventFilter filter, final Root<AuditEvent> root, final CriteriaBuilder cb) {

    final var predicates = new ArrayList<Predicate>();

    if (filter.from() != null) {
      predicates.add(cb.greaterThanOrEqualTo(root.get(CREATED_AT), filter.from()));
    }
    if (filter.to() != null) {
      predicates.add(cb.lessThan(root.get(CREATED_AT), filter.to()));
    }

    return predicates;
  }
}
