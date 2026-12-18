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
package io.repsy.os.shared.crypto;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The keys of {@link SecretCipherService} (RPS-2930), by key id: {@code repsy.crypto.keys.<id>}, a
 * base64 secret of at least 16 bytes. An empty value is an unset {@code ${ENV:}} placeholder and
 * leaves the key out. The SSO key is {@code repsy.crypto.keys.sso} (env {@code SSO_ENCRYPT_KEY}).
 *
 * @param keys the base64 secrets by key id
 */
@ConfigurationProperties(prefix = "repsy.crypto")
public record CryptoProperties(@DefaultValue Map<String, String> keys) {}
