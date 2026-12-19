/*
 * 职责：承载 Rust ABI78 已筛选、去重和组合文本的当前市场条件资讯行。
 * 边界：只保留静态委托入口与不可变 RowV1 DTO，不筛选、不拼接商品名，也不计算来源 ID。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.adapters.starsector.observation.GameMarketObservation;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;

/** 公司当前市场条件的只读资讯行入口。 */
public final class CompanyConditionNewsRowsV1 {
  private CompanyConditionNewsRowsV1() {}

  /** 按输入市场顺序投影当前条件行；无游戏日过滤。 */
  public static List<RowV1> project(List<GameMarketObservation> markets, int limit) {
    return StarsectorCompanyNewsProjectionV1.INSTANCE.projectConditions(
        Objects.requireNonNull(markets, "markets"),
        Collections.<PublicMarketSignalV1>emptyList(),
        0L,
        limit,
        false);
  }

  /** 按输入市场顺序投影当前条件行，并关联同一活动条件实例的公开信号方向。 */
  public static List<RowV1> project(
      List<GameMarketObservation> markets,
      List<PublicMarketSignalV1> signals,
      long gameDay,
      int limit) {
    return StarsectorCompanyNewsProjectionV1.INSTANCE.projectConditions(
        Objects.requireNonNull(markets, "markets"),
        Objects.requireNonNull(signals, "signals"),
        gameDay,
        limit,
        true);
  }

  /** 一个可显示的当前条件行。 */
  public static final class RowV1 {
    private final String eventText;
    private final String marketName;
    private final Optional<PublicMarketSignalV1> signal;

    RowV1(String eventText, String marketName, Optional<PublicMarketSignalV1> signal) {
      this.eventText = Objects.requireNonNull(eventText, "eventText");
      this.marketName = Objects.requireNonNull(marketName, "marketName");
      this.signal = Objects.requireNonNull(signal, "signal");
    }

    /** 返回 Rust 组合后的条件和相关商品显示文本。 */
    public String eventText() {
      return eventText;
    }

    /** 返回市场显示名。 */
    public String marketName() {
      return marketName;
    }

    /** 返回匹配到且仍活动的原始公开信号对象。 */
    public Optional<PublicMarketSignalV1> signal() {
      return signal;
    }
  }
}
