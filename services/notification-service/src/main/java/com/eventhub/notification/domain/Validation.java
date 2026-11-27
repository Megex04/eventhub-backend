package com.eventhub.notification.domain;

import java.util.UUID;

/** Field-level checks shared by the aggregates and their value objects. */
final class Validation {

  private Validation() {}

  static <T> T required(String field, T value) {
    if (value == null) {
      throw new InvalidValueException(field, field + " is required");
    }
    return value;
  }

  static UUID requiredId(String field, UUID value) {
    return required(field, value);
  }

  static String requiredText(String field, String value) {
    if (value == null || value.isBlank()) {
      throw new InvalidValueException(field, field + " is required");
    }
    return value;
  }
}
