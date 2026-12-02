package com.eventhub.notification.infrastructure.adapter.in.messaging;

import com.eventhub.notification.application.port.in.RecordNotificationUseCase.Command;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the envelope v1 of a booking event ({@code contracts/events/envelope.v1.schema.json}) into
 * the command of the use case. The envelope is checked here; what the {@code data} of each type
 * must contain is checked by the domain mapping, so the two never disagree about a field. {@code
 * data} travels as plain JDK values: Jackson does not leave the infrastructure layer.
 */
final class BookingEventReader {

  static final int SUPPORTED_VERSION = 1;

  private final JsonMapper json;

  BookingEventReader(JsonMapper json) {
    this.json = json;
  }

  Command read(byte[] body) {
    JsonNode root = tree(body);
    String messageId = text(root, "messageId");
    String type = text(root, "type");
    int version = version(root);
    if (version > SUPPORTED_VERSION) {
      throw new UnsupportedVersionException(type, version);
    }
    if (version < SUPPORTED_VERSION) {
      throw new PoisonMessageException("Required integer field malformed: version");
    }
    return new Command(messageId, type, data(root));
  }

  private JsonNode tree(byte[] body) {
    try {
      JsonNode root = json.readTree(body);
      if (root == null || !root.isObject()) {
        throw new PoisonMessageException("The body is not a JSON object");
      }
      return root;
    } catch (JacksonException e) {
      // No cause: the parser quotes the text it choked on, and that is payload.
      throw new PoisonMessageException("The body is not valid JSON");
    }
  }

  private static String text(JsonNode parent, String field) {
    JsonNode value = parent.get(field);
    if (value == null || !value.isString() || value.asString().isBlank()) {
      throw new PoisonMessageException("Required text field missing or malformed: " + field);
    }
    return value.asString();
  }

  private static int version(JsonNode root) {
    JsonNode value = root.get("version");
    if (value == null || !value.isIntegralNumber() || !value.canConvertToInt()) {
      throw new PoisonMessageException("Required integer field missing or malformed: version");
    }
    return value.asInt();
  }

  private Map<String, ?> data(JsonNode root) {
    JsonNode data = root.get("data");
    if (data == null || !data.isObject()) {
      throw new PoisonMessageException("Required object field missing or malformed: data");
    }
    return json.convertValue(
        data, new tools.jackson.core.type.TypeReference<Map<String, Object>>() {});
  }
}
