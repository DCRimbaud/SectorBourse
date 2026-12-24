/*
 * 职责：验证信用点格式化端口的 typed 模式转发、只显示缓存和 fail-closed 结果校验。
 * 边界：使用内存调用替身，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import sxb.protocol.LiveOperation;
import sxb.protocol.SxbOp063FormatCreditAmountRequestV1T;
import sxb.protocol.SxbOp063FormatCreditAmountResultV1T;

class StarsectorCreditAmountFormatterPortV1Test {
  @Test
  void forwardsModeAndCachesOnlyDisplayResult() {
    AtomicInteger calls = new AtomicInteger();
    AtomicReference<SxbOp063FormatCreditAmountRequestV1T> request =
        new AtomicReference<SxbOp063FormatCreditAmountRequestV1T>();
    StarsectorCreditAmountFormatterPortV1 port =
        new StarsectorCreditAmountFormatterPortV1(
            true,
            source -> {
              calls.incrementAndGet();
              request.set(source);
              return response("2.15B cr");
            });

    assertEquals("2.15B cr", port.compactCredits(21_500_000_000_000L));
    assertEquals("2.15B cr", port.compactCredits(21_500_000_000_000L));

    assertEquals(1, calls.get());
    assertEquals(21_500_000_000_000L, request.get().getMinorUnits());
    assertTrue(request.get().getAbbreviateLargeAmounts());
    assertEquals("COMPACT_CREDITS", request.get().getMode());
    assertEquals(63, LiveOperation.FORMAT_CREDIT_AMOUNT);
  }

  @Test
  void compactAndFullUseDistinctCacheKeysAndModes() {
    AtomicReference<SxbOp063FormatCreditAmountRequestV1T> lastRequest =
        new AtomicReference<SxbOp063FormatCreditAmountRequestV1T>();
    StarsectorCreditAmountFormatterPortV1 port =
        new StarsectorCreditAmountFormatterPortV1(
            false,
            source -> {
              lastRequest.set(source);
              return response("1000.0000");
            });

    assertEquals("1000.0000", port.compact(10_000_000L));
    assertEquals("COMPACT", lastRequest.get().getMode());
    assertEquals("1000.0000", port.full(10_000_000L));
    assertEquals("FULL", lastRequest.get().getMode());
  }

  @Test
  void malformedOrFailurePayloadFailsClosed() {
    StarsectorCreditAmountFormatterPortV1 malformed =
        new StarsectorCreditAmountFormatterPortV1(false, request -> response(""));
    assertThrows(IllegalStateException.class, () -> malformed.compact(10_000_000L));
  }

  private static SxbOp063FormatCreditAmountResultV1T response(String text) {
    SxbOp063FormatCreditAmountResultV1T result = new SxbOp063FormatCreditAmountResultV1T();
    result.setText(text);
    return result;
  }
}
