package com.eventhub.catalog.support;

/**
 * The catalog database of the shared test PostgreSQL (see {@link
 * com.eventhub.testsupport.SharedPostgres}).
 */
public final class SharedPostgres extends com.eventhub.testsupport.SharedPostgres {

  public SharedPostgres() {
    super("catalog");
  }
}
