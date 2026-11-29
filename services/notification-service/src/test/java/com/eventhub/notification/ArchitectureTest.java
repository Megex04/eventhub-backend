package com.eventhub.notification;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.eventhub.testsupport.arch.CommonArchRules;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * The rules of CLAUDE.md and of its notification-service annex. A violation breaks the build. The
 * rules every service shares live in {@link CommonArchRules}; here is what is specific to a
 * reactive service: the domain knows no Reactor, the application may use it (it is a library, not
 * an application framework) but no Spring.
 */
@AnalyzeClasses(
    packages = "com.eventhub.notification",
    importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

  private static final String BASE = "com.eventhub.notification";

  // ---- shared with the other services ----

  @ArchTest
  static final ArchRule layers_only_depend_inwards = CommonArchRules.layersOnlyDependInwards(BASE);

  @ArchTest static final ArchRule domain_is_plain_java = CommonArchRules.domainIsPlainJava(BASE);

  @ArchTest
  static final ArchRule ports_are_interfaces_or_records =
      CommonArchRules.PORTS_ARE_INTERFACES_RECORDS_OR_EXCEPTIONS;

  @ArchTest
  static final ArchRule aggregates_have_no_public_setters =
      CommonArchRules.AGGREGATES_HAVE_NO_PUBLIC_SETTERS;

  @ArchTest
  static final ArchRule time_comes_from_an_injected_clock_in_domain_and_application =
      CommonArchRules.TIME_COMES_FROM_AN_INJECTED_CLOCK_IN_DOMAIN_AND_APPLICATION;

  @ArchTest
  static final ArchRule nothing_reads_the_system_clock =
      CommonArchRules.NOTHING_READS_THE_SYSTEM_CLOCK;

  @ArchTest
  static final ArchRule application_never_touches_the_logging_context =
      CommonArchRules.APPLICATION_NEVER_TOUCHES_THE_LOGGING_CONTEXT;

  @ArchTest static final ArchRule no_field_injection = CommonArchRules.NO_FIELD_INJECTION;

  @ArchTest static final ArchRule no_standard_streams = CommonArchRules.NO_STANDARD_STREAMS;

  @ArchTest static final ArchRule no_java_util_logging = CommonArchRules.NO_JAVA_UTIL_LOGGING;

  @ArchTest
  static final ArchRule no_generic_exceptions_are_thrown =
      CommonArchRules.NO_GENERIC_EXCEPTIONS_ARE_THROWN;

  @ArchTest static final ArchRule no_generic_catch = CommonArchRules.NO_GENERIC_CATCH;

  // ---- reactive service ----

  /** The model is plain Java: Reactor, a library of the application layer, never reaches it. */
  @ArchTest
  static final ArchRule domain_knows_no_reactor =
      noClasses()
          .that()
          .resideInAPackage("..domain..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage("reactor..", "org.reactivestreams..")
          .because("CLAUDE.md (notification annex): domain without Reactor, without Spring");

  /** Reactor is allowed here; Spring is not (the beans are wired in infrastructure). */
  @ArchTest
  static final ArchRule application_has_no_spring =
      noClasses()
          .that()
          .resideInAPackage("..application..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("org.springframework..")
          .because("CLAUDE.md (notification annex): application without Spring annotations");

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
              "io.r2dbc..",
              "jakarta..",
              "tools.jackson..",
              "com.fasterxml..");

  @ArchTest
  static final ArchRule use_case_implementations_only_know_the_domain_their_ports_and_reactor =
      classes()
          .that()
          .resideInAPackage("..application.service..")
          .should()
          .onlyDependOnClassesThat()
          .resideInAnyPackage(
              "com.eventhub.notification.domain..",
              "com.eventhub.notification.application..",
              "java..",
              "reactor..",
              "org.reactivestreams..");
}
