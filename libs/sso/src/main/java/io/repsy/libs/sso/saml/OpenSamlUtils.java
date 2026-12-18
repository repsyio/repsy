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

import net.shibboleth.shared.component.ComponentInitializationException;
import net.shibboleth.shared.xml.ParserPool;
import net.shibboleth.shared.xml.impl.BasicParserPool;
import org.opensaml.core.config.InitializationException;
import org.opensaml.core.config.InitializationService;

/**
 * Initializes OpenSAML and gives the SAML code its XML parser: namespace aware, secure processing,
 * no DOCTYPE (so no DTD and no external entity, XXE) and no entity expansion, the defaults of
 * {@link BasicParserPool}, stated here so they never change silently.
 */
public final class OpenSamlUtils {

  private OpenSamlUtils() {}

  /** Initializes OpenSAML (once per JVM is enough; again is harmless) and builds the parser. */
  public static ParserPool parserPool() {
    try {
      InitializationService.initialize();

      final var pool = new BasicParserPool();
      pool.setNamespaceAware(true);
      pool.setExpandEntityReferences(false);
      pool.setXincludeAware(false);
      pool.setIgnoreComments(true);
      pool.initialize();

      return pool;
    } catch (final InitializationException | ComponentInitializationException e) {
      throw new IllegalStateException("OpenSAML cannot be initialized", e);
    }
  }
}
