package com.eventhub.notification.application.service;

import com.eventhub.notification.application.port.out.StreamClosures;
import com.eventhub.notification.application.stream.StreamCloseReason;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Remembers how each stream closed, in order, for the tests that check the reason. */
final class RecordingStreamClosures implements StreamClosures {

  private final List<Closure> closed = new CopyOnWriteArrayList<>();

  @Override
  public void closed(Closure closure) {
    closed.add(closure);
  }

  List<Closure> all() {
    return List.copyOf(closed);
  }

  List<StreamCloseReason> reasons() {
    return closed.stream().map(Closure::reason).toList();
  }
}
