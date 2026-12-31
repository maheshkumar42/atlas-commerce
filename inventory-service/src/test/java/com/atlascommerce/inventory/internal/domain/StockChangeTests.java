package com.atlascommerce.inventory.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.atlascommerce.inventory.internal.domain.StockChange.Type;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StockChangeTests {

  @Test
  void aReceiptMustAddUnits() {
    assertThatIllegalArgumentException().isThrownBy(() -> change("SKU-1", Type.RECEIVED, 0));
    assertThatIllegalArgumentException().isThrownBy(() -> change("SKU-1", Type.RECEIVED, -1));
  }

  @Test
  void anAdjustmentCanAddOrRemoveUnitsButNotZero() {
    assertThat(change("SKU-1", Type.ADJUSTED, 5).quantity()).isEqualTo(5);
    assertThat(change("SKU-1", Type.ADJUSTED, -5).quantity()).isEqualTo(-5);
    assertThatIllegalArgumentException().isThrownBy(() -> change("SKU-1", Type.ADJUSTED, 0));
  }

  @Test
  void rejectsAnInvalidSku() {
    assertThatIllegalArgumentException().isThrownBy(() -> change("not a sku", Type.RECEIVED, 1));
  }

  private static StockChange change(String sku, Type type, long quantity) {
    return new StockChange(UUID.randomUUID(), UUID.randomUUID(), sku, type, quantity, "Test");
  }
}
