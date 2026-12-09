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
package io.repsy.os.shared.audit.configs;

import io.repsy.os.generated.model.AuditAction;
import io.repsy.os.shared.audit.dtos.AuditExportFormat;
import org.springframework.context.annotation.Configuration;
import org.springframework.format.FormatterRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Binds the {@code action} and {@code format} query values of the audit log routes (RPS-2848) by
 * their wire values ({@code auth.login}, {@code csv}). An unknown value fails the conversion, which
 * is a 400 {@code validationError} naming the parameter.
 */
@Configuration
public class AuditWebConfig implements WebMvcConfigurer {

  @Override
  public void addFormatters(final FormatterRegistry registry) {
    registry.addConverter(String.class, AuditAction.class, AuditAction::fromValue);
    registry.addConverter(String.class, AuditExportFormat.class, AuditExportFormat::fromValue);
  }
}
