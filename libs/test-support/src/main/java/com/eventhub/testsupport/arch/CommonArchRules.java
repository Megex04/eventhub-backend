package com.eventhub.testsupport.arch;

import static com.tngtech.archunit.lang.SimpleConditionEvent.satisfied;
import static com.tngtech.archunit.lang.SimpleConditionEvent.violated;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.library.GeneralCodingRules;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The CLAUDE.md rules that every service shares, whatever its stack (MVC or WebFlux). A service's
 * {@code ArchitectureTest} exposes them as {@code @ArchTest} fields and adds its own: what each
 * layer may depend on differs between a blocking and a reactive service, so those stay local.
 */
public final class CommonArchRules {

  private CommonArchRules() {}

  // ---- layers (parameterised by the service's base package, e.g. "com.eventhub.booking") ----

  public static ArchRule layersOnlyDependInwards(String basePackage) {
    return layeredArchitecture()
        .consideringOnlyDependenciesInLayers()
        .layer("Domain")
        .definedBy(basePackage + ".domain..")
        .layer("Application")
        .definedBy(basePackage + ".application..")
        .layer("Infrastructure")
        .definedBy(basePackage + ".infrastructure..")
        .whereLayer("Infrastructure")
        .mayNotBeAccessedByAnyLayer()
        .whereLayer("Application")
        .mayOnlyBeAccessedByLayers("Infrastructure")
        .whereLayer("Domain")
        .mayOnlyBeAccessedByLayers("Application", "Infrastructure");
  }

  public static ArchRule domainIsPlainJava(String basePackage) {
    return classes()
        .that()
        .resideInAPackage("..domain..")
        .should()
        .onlyDependOnClassesThat()
        .resideInAnyPackage(basePackage + ".domain..", "java..");
  }

  public static final ArchRule PORTS_ARE_INTERFACES_RECORDS_OR_EXCEPTIONS =
      classes()
          .that()
          .resideInAPackage("..application.port..")
          .should()
          .beInterfaces()
          .orShould()
          .beAssignableTo(Record.class)
          .orShould()
          .beAssignableTo(Throwable.class);

  // ---- modelling ----

  public static final ArchRule AGGREGATES_HAVE_NO_PUBLIC_SETTERS =
      noMethods()
          .that()
          .areDeclaredInClassesThat()
          .resideInAPackage("..domain..")
          .and()
          .arePublic()
          .should()
          .haveNameMatching("set[A-Z].*")
          .because("changes go through intention-revealing methods (publish, cancel...)");

  public static final ArchRule TIME_COMES_FROM_AN_INJECTED_CLOCK_IN_DOMAIN_AND_APPLICATION =
      noClasses()
          .that()
          .resideInAnyPackage("..domain..", "..application..")
          .should()
          .callMethod(Instant.class, "now")
          .orShould()
          .callMethod(LocalDate.class, "now")
          .orShould()
          .callMethod(LocalDateTime.class, "now")
          .orShould()
          .callMethod(OffsetDateTime.class, "now")
          .orShould()
          .callMethod(ZonedDateTime.class, "now")
          .orShould()
          .callMethod(System.class, "currentTimeMillis");

  /** Not only domain and application: nothing in the service reads the system clock. */
  public static final ArchRule NOTHING_READS_THE_SYSTEM_CLOCK =
      noClasses()
          .should()
          .callMethod(Instant.class, "now")
          .orShould()
          .callMethod(LocalDate.class, "now")
          .orShould()
          .callMethod(LocalDateTime.class, "now")
          .orShould()
          .callMethod(OffsetDateTime.class, "now")
          .orShould()
          .callMethod(ZonedDateTime.class, "now")
          .orShould()
          .callMethod(System.class, "currentTimeMillis")
          .because("CLAUDE.md: inject java.time.Clock");

  /**
   * Correlation travels through a port ({@code CorrelationIdProvider}); MDC is an adapter detail.
   */
  public static final ArchRule APPLICATION_NEVER_TOUCHES_THE_LOGGING_CONTEXT =
      noClasses()
          .that()
          .resideInAPackage("..application..")
          .should()
          .dependOnClassesThat()
          .haveFullyQualifiedName("org.slf4j.MDC");

  // ---- style ----

  public static final ArchRule NO_FIELD_INJECTION =
      noFields().should().beAnnotatedWith(Autowired.class);

  public static final ArchRule NO_STANDARD_STREAMS =
      GeneralCodingRules.NO_CLASSES_SHOULD_ACCESS_STANDARD_STREAMS;

  public static final ArchRule NO_JAVA_UTIL_LOGGING =
      GeneralCodingRules.NO_CLASSES_SHOULD_USE_JAVA_UTIL_LOGGING;

  public static final ArchRule NO_GENERIC_EXCEPTIONS_ARE_THROWN =
      GeneralCodingRules.NO_CLASSES_SHOULD_THROW_GENERIC_EXCEPTIONS;

  /** {@code catch (Exception e)} and {@code catch (Throwable t)} hide what can really fail. */
  public static final ArchRule NO_GENERIC_CATCH =
      methods()
          .that(areNotSynthetic())
          .should(notCatchExceptionOrThrowable())
          .because("catch the specific failures; an @ExceptionHandler is the place for the rest");

  private static DescribedPredicate<JavaMethod> areNotSynthetic() {
    return DescribedPredicate.describe(
        "are not synthetic", method -> !method.getModifiers().contains(JavaModifier.SYNTHETIC));
  }

  private static ArchCondition<JavaMethod> notCatchExceptionOrThrowable() {
    return new ArchCondition<>("not catch Exception or Throwable") {
      @Override
      public void check(JavaMethod method, ConditionEvents events) {
        method.getTryCatchBlocks().stream()
            .flatMap(block -> block.getCaughtThrowables().stream())
            .filter(CommonArchRules::isGeneric)
            .forEach(caught ->
                events.add(
                    violated(
                        method,
                        "%s catches %s in %s"
                            .formatted(
                                method.getFullName(),
                                caught.getName(),
                                method.getSourceCodeLocation()))));
        if (method.getTryCatchBlocks().isEmpty()) {
          events.add(satisfied(method, method.getFullName() + " has no try/catch"));
        }
      }
    };
  }

  private static boolean isGeneric(JavaClass caught) {
    return caught.isEquivalentTo(Exception.class) || caught.isEquivalentTo(Throwable.class);
  }
}
