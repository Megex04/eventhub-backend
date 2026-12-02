package com.eventhub.notification.support;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import org.slf4j.LoggerFactory;

/** Collects what a logger writes while a test runs, with the MDC each line was written under. */
public final class LogCapture implements AutoCloseable {

  private final Logger logger;
  private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

  private LogCapture(Logger logger) {
    this.logger = logger;
    appender.start();
    logger.addAppender(appender);
  }

  public static LogCapture of(String loggerName) {
    return new LogCapture((Logger) LoggerFactory.getLogger(loggerName));
  }

  public static LogCapture of(Class<?> type) {
    return of(type.getName());
  }

  public List<ILoggingEvent> events() {
    return List.copyOf(appender.list);
  }

  /**
   * Everything the lines say, flattened: each formatted message, its MDC values and, when there is
   * one, the exception with its causes and its stack. What a test looks for must be in none of it.
   */
  public String everything() {
    StringBuilder text = new StringBuilder();
    for (ILoggingEvent event : events()) {
      text.append(event.getFormattedMessage()).append(' ').append(event.getMDCPropertyMap());
      if (event.getThrowableProxy() != null) {
        text.append(' ').append(ThrowableProxyUtil.asString(event.getThrowableProxy()));
      }
      text.append(' ');
    }
    return text.toString();
  }

  public void clear() {
    appender.list.clear();
  }

  @Override
  public void close() {
    logger.detachAppender(appender);
    appender.stop();
  }
}
