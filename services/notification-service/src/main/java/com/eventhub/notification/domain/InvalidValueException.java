package com.eventhub.notification.domain;

/** A field value is malformed, missing or out of range (HTTP 400, or a poison message). */
public final class InvalidValueException extends DomainException {

  private final String field;

  public InvalidValueException(String field, String message) {
    super(message);
    this.field = field;
  }

  public String field() {
    return field;
  }
}
