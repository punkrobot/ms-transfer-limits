package com.transferlimits;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reglas de capas de {@code CLAUDE.md}, verificadas sobre el bytecode de producción.
 *
 * <p>Una regla que no encuentra clases a las que aplicarse también falla, así que renombrar un
 * paquete no la desactiva en silencio.
 */
class ArchitectureTest {

  private static final String DOMAIN = "com.transferlimits.domain..";
  private static final String APPLICATION = "com.transferlimits.application..";
  private static final String DTO = "com.transferlimits.application.dto..";
  private static final String SERVICE = "com.transferlimits.application.service..";
  private static final String INFRASTRUCTURE = "com.transferlimits.infrastructure..";
  private static final String PERSISTENCE = "com.transferlimits.infrastructure.persistence..";
  private static final String WEB = "com.transferlimits.infrastructure.web..";

  private static final JavaClasses PRODUCTION =
      new ClassFileImporter()
          .withImportOption(new ImportOption.DoNotIncludeTests())
          .importPackages("com.transferlimits");

  @Test
  void domainOnlyUsesTheJdk() {
    classes()
        .that()
        .resideInAPackage(DOMAIN)
        .should()
        .onlyDependOnClassesThat()
        .resideInAnyPackage("java..", DOMAIN)
        .check(PRODUCTION);
  }

  @Test
  void dtosDoNotUseInfrastructure() {
    assertNoDependency(DTO, INFRASTRUCTURE);
  }

  @Test
  void servicesDoNotUseTheWebLayer() {
    assertNoDependency(SERVICE, WEB);
  }

  @Test
  void persistenceDoesNotUseTheLayersAbove() {
    assertNoDependency(PERSISTENCE, APPLICATION, WEB);
  }

  @Test
  void theWebLayerDoesNotUsePersistence() {
    assertNoDependency(WEB, PERSISTENCE);
  }

  @Test
  void onlyServicesAreTransactional() {
    noClasses()
        .that()
        .resideOutsideOfPackage(SERVICE)
        .should()
        .beAnnotatedWith(Transactional.class)
        .check(PRODUCTION);
    noMethods()
        .that()
        .areDeclaredInClassesThat()
        .resideOutsideOfPackage(SERVICE)
        .should()
        .beAnnotatedWith(Transactional.class)
        .check(PRODUCTION);
  }

  private static void assertNoDependency(String from, String... forbidden) {
    noClasses()
        .that()
        .resideInAPackage(from)
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(forbidden)
        .check(PRODUCTION);
  }
}
