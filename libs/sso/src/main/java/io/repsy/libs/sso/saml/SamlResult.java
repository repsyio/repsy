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
package io.repsy.libs.sso.saml;

import io.repsy.libs.sso.SsoClaims;
import java.time.Instant;

/**
 * A SAML response that passed every check.
 *
 * @param claims what the assertion says about the person
 * @param assertionId the id of the assertion; keep it until {@code expiresAt} to refuse a replay
 * @param expiresAt when the assertion can no longer be used, clock skew included
 */
public record SamlResult(SsoClaims claims, String assertionId, Instant expiresAt) {}
