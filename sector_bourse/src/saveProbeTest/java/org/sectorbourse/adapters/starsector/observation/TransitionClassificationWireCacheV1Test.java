/*
 * 测试职责：验证日切分类 DTO 只在同一活动作用域的同一分类对象上复用。
 * 边界：不访问游戏对象、原生库或存档，只检查引用身份与作用域清理。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import sxb.protocol.SxbEconomyCompanyProjectionClassificationBatchRequestV1T;

class TransitionClassificationWireCacheV1Test {
  @Test
  void reusesEncodedClassificationOnlyWithinOneMatchingTransitionScope() {
    EconomySectorClassificationBatchV1 classification =
        EconomySectorClassificationBatchV1.fromAuthoritativeFields(
            Collections.emptyList(), repeat('1', 64), repeat('2', 64));
    EconomySectorClassificationBatchV1 other =
        EconomySectorClassificationBatchV1.fromAuthoritativeFields(
            Collections.emptyList(), repeat('3', 64), repeat('4', 64));

    SxbEconomyCompanyProjectionClassificationBatchRequestV1T first;
    TransitionClassificationWireCacheV1.begin();
    try {
      first = TransitionClassificationWireCacheV1.encode(classification);
      assertSame(first, TransitionClassificationWireCacheV1.encode(classification));
      assertNotSame(first, TransitionClassificationWireCacheV1.encode(other));
    } finally {
      TransitionClassificationWireCacheV1.end();
    }
    assertNotSame(first, TransitionClassificationWireCacheV1.encode(classification));
  }

  private static String repeat(char value, int count) {
    StringBuilder result = new StringBuilder(count);
    for (int index = 0; index < count; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
