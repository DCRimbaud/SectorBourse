/*
 * 职责：向终端提供当前可用的 Java 或 Rust 交易运行时只读会话。
 * 边界：无写会话时返回空，不创建运行时、不读取隐藏业务状态。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.Optional;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;

/** 向终端视图提供当前只读实时交易运行时。 */
@FunctionalInterface
public interface TradingSessionProvider {
  /** 存在可写会话时返回活动运行时，否则返回空。 */
  Optional<? extends TradingRuntimeSessionV1> read();

  /** UI 打开期间由同一战役时钟推进市场；默认无操作，测试替身可忽略。 */
  default void advanceMarketClock(long timestamp) {}

  /**
   * 提交市场命令前把运行时追平到战役时钟；返回 false 时调用方必须拒绝命令。
   *
   * <p>默认实现面向只读测试替身，视一次普通推进为完成对齐；生产提供者必须覆盖为真实有界对齐检查。
   */
  default boolean alignMarketClockForCommand(long timestamp) {
    advanceMarketClock(timestamp);
    return true;
  }
}
