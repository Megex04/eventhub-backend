package com.eventhub.notification.infrastructure.config;

import jakarta.validation.MessageInterpolator;
import java.util.Locale;
import java.util.Set;
import org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

/**
 * Bean Validation for the parameters the contract constrains ({@code size}, {@code page}).
 *
 * <p>Hibernate Validator reads its message bundle from a jar the first time it writes a message.
 * Left to itself that happens on the event loop, on the first invalid request, and BlockHound
 * rightly refuses it. Here the bundle is loaded when the validator is built, at startup, and every
 * message is written in English whatever the locale of the JVM or of the request: an API error
 * reads the same wherever it runs, and there is no second bundle to load later. No expression
 * language is used.
 */
@Configuration(proxyBeanMethods = false)
class ValidationConfig {

  @Bean
  static LocalValidatorFactoryBean validator() {
    LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
    validator.setMessageInterpolator(new EnglishOnly());
    return validator;
  }

  /**
   * Spring asks for the locale of the current thread, which is the JVM's when no request context is
   * set; the preloaded interpolator knows only English and refuses any other locale, so the locale
   * asked for is ignored.
   */
  private static final class EnglishOnly implements MessageInterpolator {

    private final MessageInterpolator english =
        new ParameterMessageInterpolator(Set.of(Locale.ENGLISH), Locale.ENGLISH, true);

    @Override
    public String interpolate(String template, Context context) {
      return english.interpolate(template, context, Locale.ENGLISH);
    }

    @Override
    public String interpolate(String template, Context context, Locale ignored) {
      return english.interpolate(template, context, Locale.ENGLISH);
    }
  }
}
