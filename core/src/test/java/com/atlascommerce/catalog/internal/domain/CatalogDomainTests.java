package com.atlascommerce.catalog.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.atlascommerce.platform.Money;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class CatalogDomainTests {

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "AB", "lower-case", "HAS SPACE", "-STARTS-WITH-DASH"})
  void rejectsInvalidSkus(String value) {
    assertThatIllegalArgumentException().isThrownBy(() -> new Sku(value));
  }

  @Test
  void moneyWithTheSameValueIsEqual() {
    assertThat(Money.usd(new BigDecimal("10"))).isEqualTo(Money.usd(new BigDecimal("10.00")));
  }

  @Test
  void moneyIsNeverRoundedSilently() {
    assertThatExceptionOfType(ArithmeticException.class)
        .isThrownBy(() -> Money.usd(new BigDecimal("10.005")));
  }

  @Test
  void productPriceMustBePositive() {
    var category = new Category("Books");

    assertThatIllegalArgumentException()
        .isThrownBy(
            () -> new Product(new Sku("BOOK-1"), "Book", "", Money.usd(BigDecimal.ZERO), category));
  }
}
