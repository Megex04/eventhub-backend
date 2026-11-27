package com.eventhub.booking;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.eventhub.testsupport.arch.CommonArchRules;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import jakarta.persistence.Entity;
import org.springframework.web.bind.annotation.RestController;

/**
 * The rules of CLAUDE.md ("Arquitectura hexagonal", "Modelado de dominio", "Estilo y calidad"). A
 * violation breaks the build. Generated code (contract-first interfaces and DTOs) is part of the
 * analysed classes on purpose: it is what the controllers must implement.
 */
@AnalyzeClasses(
    packages = "com.eventhub.booking",
    importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

  private static final String BASE = "com.eventhub.booking";
  private static final String DOMAIN = BASE + ".domain..";
  private static final String APPLICATION = BASE + ".application..";
  private static final String INFRASTRUCTURE = BASE + ".infrastructure..";

  // ---- layers ----

  @ArchTest
  static final ArchRule layers_only_depend_inwards = CommonArchRules.layersOnlyDependInwards(BASE);

  @ArchTest static final ArchRule domain_is_plain_java = CommonArchRules.domainIsPlainJava(BASE);

  /**
   * Logging context (MDC), web, persistence and JSON are adapter concerns reached through ports.
   */
  @ArchTest
  static final ArchRule application_uses_no_logging_web_persistence_or_json =
      noClasses()
          .that()
          .resideInAPackage("..application..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.slf4j..",
              "ch.qos.logback..",
              "jakarta.persistence..",
              "jakarta.servlet..",
              "org.hibernate..",
              "org.springframework.web..",
              "org.springframework.http..",
              "org.springframework.data..",
              "org.springframework.jdbc..",
              "org.springframework.orm..",
              "org.springframework.security..",
              "tools.jackson..",
              "com.fasterxml..");

  @ArchTest
  static final ArchRule use_case_implementations_only_know_the_domain_and_their_ports =
      classes()
          .that()
          .resideInAPackage("..application.service..")
          .should()
          .onlyDependOnClassesThat()
          .resideInAnyPackage(
              "com.eventhub.booking.domain..",
              "com.eventhub.booking.application..",
              "java..",
              "org.springframework.stereotype..",
              "org.springframework.transaction.annotation..");

  @ArchTest
  static final ArchRule ports_are_interfaces_or_records =
      CommonArchRules.PORTS_ARE_INTERFACES_RECORDS_OR_EXCEPTIONS;

  // ---- adapters ----

  @ArchTest
  static final ArchRule controllers_use_ports_and_generated_interfaces_not_other_adapters =
      noClasses()
          .that()
          .resideInAPackage("..adapter.in.web..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "..adapter.out..",
              "jakarta.persistence..",
              "org.springframework.data..",
              "org.springframework.jdbc..");

  @ArchTest
  static final ArchRule controllers_implement_a_generated_contract_interface =
      classes()
          .that()
          .areAnnotatedWith(RestController.class)
          .should()
          .dependOnClassesThat()
          .resideInAPackage("..adapter.in.web.api..");

  @ArchTest
  static final ArchRule jpa_entities_live_only_in_the_persistence_adapter =
      classes()
          .that()
          .areAnnotatedWith(Entity.class)
          .should()
          .resideInAPackage("..adapter.out.persistence..");

  @ArchTest
  static final ArchRule nothing_but_persistence_uses_jpa_entities =
      noClasses()
          .that()
          .resideOutsideOfPackage("..adapter.out.persistence..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("..adapter.out.persistence..")
          .because("the domain model and the use cases never see persistence classes");

  // ---- modelling ----

  @ArchTest
  static final ArchRule aggregates_have_no_public_setters =
      CommonArchRules.AGGREGATES_HAVE_NO_PUBLIC_SETTERS;

  @ArchTest
  static final ArchRule time_comes_from_an_injected_clock_in_domain_and_application =
      CommonArchRules.TIME_COMES_FROM_AN_INJECTED_CLOCK_IN_DOMAIN_AND_APPLICATION;

  // ---- style ----

  @ArchTest static final ArchRule no_field_injection = CommonArchRules.NO_FIELD_INJECTION;

  @ArchTest static final ArchRule no_standard_streams = CommonArchRules.NO_STANDARD_STREAMS;

  @ArchTest static final ArchRule no_java_util_logging = CommonArchRules.NO_JAVA_UTIL_LOGGING;

  @ArchTest
  static final ArchRule no_generic_exceptions_are_thrown =
      CommonArchRules.NO_GENERIC_EXCEPTIONS_ARE_THROWN;

  @ArchTest static final ArchRule no_generic_catch = CommonArchRules.NO_GENERIC_CATCH;

  // ---- extra rules (B8) ----

  /** The application layer knows Spring only through {@code @Service}/{@code @Transactional}. */
  @ArchTest
  static final ArchRule application_has_no_spring_beyond_stereotype_and_transactional =
      noClasses()
          .that()
          .resideInAPackage("..application..")
          .should()
          .dependOnClassesThat(
              JavaClass.Predicates.resideInAPackage("org.springframework..")
                  .and(
                      DescribedPredicate.not(
                          JavaClass.Predicates.resideInAnyPackage(
                              "org.springframework.stereotype..",
                              "org.springframework.transaction.annotation.."))))
          .because("CLAUDE.md: application depends only on domain and its own ports");

  @ArchTest
  static final ArchRule application_never_touches_the_logging_context =
      CommonArchRules.APPLICATION_NEVER_TOUCHES_THE_LOGGING_CONTEXT;

  @ArchTest
  static final ArchRule nothing_reads_the_system_clock =
      CommonArchRules.NOTHING_READS_THE_SYSTEM_CLOCK;

  // ---- payment gateway (booking-service) ----

  /**
   * The simulated gateway is the only implementation, lives in its adapter package, off in
   * production.
   */
  @ArchTest
  static final ArchRule gateway_implementations_live_in_the_payment_adapter_under_a_profile =
      classes()
          .that()
          .implement(com.eventhub.booking.application.port.out.PaymentGateway.class)
          .should()
          .resideInAPackage("..infrastructure.adapter.out.payment..")
          .andShould()
          .beAnnotatedWith(org.springframework.context.annotation.Profile.class)
          .because(
              "CLAUDE.md: a fake gateway only in local/dev/test; production without one must fail");

  @ArchTest
  static final ArchRule only_the_payment_adapter_and_its_config_know_the_simulated_gateway =
      noClasses()
          .that()
          .resideOutsideOfPackages("..infrastructure.adapter.out.payment..")
          .should()
          .dependOnClassesThat()
          .haveSimpleNameStartingWith("SimulatedPaymentGateway")
          .because("everything else goes through the PaymentGateway port");
}
