/*
 * 职责：在一次日切观察作用域内复用同一分类批次的 typed wire 编码。
 * 数据流：日开 bootstrap 先编码分类批次，公司日 ABI138 随后复用同一不可变 DTO，避免重复分配嵌套数组。
 * 边界：只缓存适配层 DTO，不缓存业务结论或跨作用域状态；调用方必须把返回对象视为只读序列化输入。
 * 失败语义：非日切作用域不复用；作用域结束立即清除分类与 DTO 引用，禁止泄漏到下一游戏日或另一线程。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.util.Objects;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import sxb.protocol.SxbEconomyCompanyProjectionClassificationBatchRequestV1T;

/** 日切作用域内的分类批次 typed 编码缓存。 */
final class TransitionClassificationWireCacheV1 {
  private static final ThreadLocal<ScopeV1> CURRENT = ThreadLocal.withInitial(ScopeV1::new);

  private TransitionClassificationWireCacheV1() {}

  /** 开始新的日切作用域；上一作用域残留引用一律丢弃。 */
  static void begin() {
    CURRENT.get().begin();
  }

  /** 结束日切作用域并释放所有分类引用。 */
  static void end() {
    CURRENT.get().end();
  }

  /**
   * 编码分类批次；仅当同一对象仍在同一活动作用域内时复用 DTO。
   *
   * <p>分类对象是不可变契约，Op126 与 Op138 对同一批次只做只读序列化。这里按对象身份判断复用，不尝试猜测内容相等，因此任何重新计算得到的分类都会重新编码。
   */
  static SxbEconomyCompanyProjectionClassificationBatchRequestV1T encode(
      EconomySectorClassificationBatchV1 classification) {
    Objects.requireNonNull(classification, "classification");
    ScopeV1 scope = CURRENT.get();
    if (scope.active && scope.classification == classification && scope.encoded != null) {
      return scope.encoded;
    }
    SxbEconomyCompanyProjectionClassificationBatchRequestV1T encoded =
        StarsectorEconomyCompanyProjectionAdapterV1.encodeClassificationBatch(classification);
    if (scope.active) {
      scope.classification = classification;
      scope.encoded = encoded;
    }
    return encoded;
  }

  private static final class ScopeV1 {
    private boolean active;
    private EconomySectorClassificationBatchV1 classification;
    private SxbEconomyCompanyProjectionClassificationBatchRequestV1T encoded;

    private void begin() {
      active = true;
      classification = null;
      encoded = null;
    }

    private void end() {
      active = false;
      classification = null;
      encoded = null;
    }
  }
}
