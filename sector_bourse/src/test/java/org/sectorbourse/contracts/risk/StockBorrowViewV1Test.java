/*
 * 职责：验证 ABI12 股票借券池和合同只读 DTO 的供应、状态与归属闭包。
 * 边界：不创建真实借券、订单或账本状态。
 * 最近修改：2026-12-08 03:30:00 +08:00
 */
package org.sectorbourse.contracts.risk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Collections;
import org.junit.jupiter.api.Test;

class StockBorrowViewV1Test {
  private static final String HASH =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

  @Test
  void validPoolAndContractPreserveCapacityAndIdentity() {
    StockBorrowContractViewV1 contract =
        new StockBorrowContractViewV1(
            "borrow-a",
            "acct-a",
            "equity:aaa",
            "pool-a",
            10L,
            10L,
            50L,
            1L,
            3L,
            StockBorrowContractStatusV1.ACTIVE,
            null,
            null,
            null,
            null,
            0L,
            null,
            null,
            0L,
            0L);
    StockBorrowPoolViewV1 pool =
        new StockBorrowPoolViewV1(
            "pool-a",
            "equity:aaa",
            50L,
            100L,
            90L,
            0L,
            10L,
            0L,
            0L,
            1L,
            1L,
            0L,
            HASH,
            Collections.singletonList(contract));

    assertEquals(100L, pool.totalSupplyUnits());
    assertEquals(10L, pool.borrowedQuantityUnits());
    assertEquals("borrow-a", pool.contracts().get(0).borrowId());
  }

  @Test
  void invalidSupplyAndContractOwnershipFailClosed() {
    StockBorrowContractViewV1 contract =
        new StockBorrowContractViewV1(
            "borrow-a",
            "acct-a",
            "equity:aaa",
            "pool-a",
            10L,
            10L,
            50L,
            1L,
            3L,
            StockBorrowContractStatusV1.ACTIVE,
            null,
            null,
            null,
            null,
            0L,
            null,
            null,
            0L,
            0L);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new StockBorrowPoolViewV1(
                "pool-a",
                "equity:aaa",
                50L,
                100L,
                91L,
                0L,
                10L,
                0L,
                0L,
                1L,
                1L,
                0L,
                HASH,
                Collections.singletonList(contract)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new StockBorrowPoolViewV1(
                "pool-b",
                "equity:aaa",
                50L,
                100L,
                90L,
                0L,
                10L,
                0L,
                0L,
                1L,
                1L,
                0L,
                HASH,
                Collections.singletonList(contract)));
  }
}
