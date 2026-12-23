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
package io.repsy.os.shared.storage.keys;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * RPS-2951: the master key stays on the local disk. The classes that read, write or export it never
 * reach the storage strategies, so the decorated storage (a file system, S3 or Repsy Cloud) never
 * sees the key file, whatever the backend.
 */
@DisplayName("Storage master key isolation")
class StorageKeyIsolationTest {

  @Test
  @DisplayName("the key code does not depend on the storage strategies")
  void keyCodeDoesNotUseTheStorage() {
    final var classes =
        new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("io.repsy.os.shared.storage");

    noClasses()
        .that()
        .haveSimpleNameStartingWith("StorageMasterKey")
        .or()
        .haveSimpleNameStartingWith("RecoveryFile")
        .or()
        .haveSimpleNameStartingWith("LocalKeyWrapper")
        .or()
        .haveSimpleName("KeyWrapper")
        .should()
        .dependOnClassesThat()
        .haveNameMatching("io\\.repsy\\.libs\\.storage\\..*|.*StorageStrategyRegistry")
        .check(classes);
  }
}
