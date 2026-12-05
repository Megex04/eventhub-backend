package com.eventhub.notification.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class MoneyTest {

  @ParameterizedTest
  @CsvSource({"10,10.00", "10.1,10.10", "0.125,0.12", "0.135,0.14", "99.999,100.00"})
  void should_round_half_even_to_two_decimals_when_amount_has_other_scale(
      String raw, String expected) {
    assertThat(Money.of(raw, "PEN").amount()).isEqualTo(new BigDecimal(expected));
  }

  @Test
  void should_be_equal_when_amounts_differ_only_in_scale() {
    assertThat(Money.of("10", "PEN")).isEqualTo(Money.of("10.00", "PEN"));
  }

  @Test
  void should_reject_the_amount_when_it_is_negative() {
    assertThatThrownBy(() -> Money.of("-0.01", "PEN"))
        .isInstanceOf(InvalidValueException.class)
        .hasFieldOrPropertyWithValue("field", "amount");
  }

  @Test
  void should_reject_the_amount_when_it_has_more_than_ten_integer_digits() {
    assertThatThrownBy(() -> Money.of("10000000000.00", "PEN"))
        .isInstanceOf(InvalidValueException.class);
  }

  @Test
  void should_accept_the_amount_when_it_is_the_largest_the_contract_allows() {
    assertThat(Money.of("9999999999.99", "PEN").amount())
        .isEqualTo(new BigDecimal("9999999999.99"));
  }

  @Test
  void should_reject_the_amount_when_it_is_not_numeric() {
    assertThatThrownBy(() -> Money.of("abc", "PEN")).isInstanceOf(InvalidValueException.class);
  }

  @Test
  void should_reject_the_amount_when_it_is_missing() {
    assertThatThrownBy(() -> Money.of(null, "PEN"))
        .isInstanceOf(InvalidValueException.class)
        .hasFieldOrPropertyWithValue("field", "amount");
    assertThatThrownBy(() -> new Money(null, "PEN")).isInstanceOf(InvalidValueException.class);
  }

  @ParameterizedTest
  @ValueSource(strings = {"pen", "PE", "PENN", "XXQ", ""})
  void should_reject_the_currency_when_it_is_not_an_iso_4217_code(String currency) {
    assertThatThrownBy(() -> Money.of("1.00", currency))
        .isInstanceOf(InvalidValueException.class)
        .hasFieldOrPropertyWithValue("field", "currency");
  }

  @Test
  void should_reject_the_currency_when_it_is_missing() {
    assertThatThrownBy(() -> Money.of("1.00", null)).isInstanceOf(InvalidValueException.class);
  }
}
