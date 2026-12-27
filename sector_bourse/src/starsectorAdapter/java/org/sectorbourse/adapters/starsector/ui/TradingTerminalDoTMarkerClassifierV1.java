/*
 * 职责：按已提交成交顺序计算需要标记为做 T 的完成腿，保持 Presenter 只负责投影编排。
 * 边界：只读取只读成交事实与排除集合，不修改运行时状态、订单或票据。
 * 失败语义：缺失或非法输入返回空集合，不把普通日内开平误标成做 T。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.FillPositionEffectV1;

/** 图表做 T 标记的纯分类器。 */
final class TradingTerminalDoTMarkerClassifierV1 {
  private TradingTerminalDoTMarkerClassifierV1() {}

  /**
   * 只把“已有隔夜底仓 + 同日反向成交可配对”的完成腿标为做 T。
   *
   * <p>先按 committed fill 顺序重建每个交易日的起始多空持仓；开盘底仓为零时不把普通日内开平当成做 T。风险订单成交和 UNKNOWN
   * 效果不参与配对，避免把止损、止盈或旧存档缺字段误标成做 T。
   */
  static Set<String> completionFillIds(
      List<CashTradingAccountReadViewV1.FillV1> fills,
      String instrumentId,
      Set<String> excludedFillIds) {
    if (instrumentId == null || instrumentId.isEmpty() || fills == null || fills.isEmpty()) {
      return Collections.emptySet();
    }
    List<CashTradingAccountReadViewV1.FillV1> ordered =
        new ArrayList<CashTradingAccountReadViewV1.FillV1>();
    for (CashTradingAccountReadViewV1.FillV1 fill : fills) {
      if (fill != null && instrumentId.equals(fill.instrumentId())) {
        ordered.add(fill);
      }
    }
    if (ordered.isEmpty()) {
      return Collections.emptySet();
    }
    Collections.sort(
        ordered,
        new Comparator<CashTradingAccountReadViewV1.FillV1>() {
          @Override
          public int compare(
              CashTradingAccountReadViewV1.FillV1 left, CashTradingAccountReadViewV1.FillV1 right) {
            int day = Long.compare(left.gameDay(), right.gameDay());
            if (day != 0) {
              return day;
            }
            int tick = Long.compare(left.transactionTick(), right.transactionTick());
            return tick != 0 ? tick : left.fillId().compareTo(right.fillId());
          }
        });

    Set<String> excluded =
        excludedFillIds == null ? Collections.<String>emptySet() : excludedFillIds;
    Set<String> completions = new LinkedHashSet<String>();
    long activeDay = Long.MIN_VALUE;
    long longUnits = 0L;
    long shortUnits = 0L;
    boolean longReliable = true;
    boolean shortReliable = true;
    boolean longBaseAvailable = false;
    boolean shortBaseAvailable = false;
    long pendingLongOpen = 0L;
    long pendingLongClose = 0L;
    long pendingShortOpen = 0L;
    long pendingShortClose = 0L;

    for (CashTradingAccountReadViewV1.FillV1 fill : ordered) {
      if (fill.gameDay() != activeDay) {
        activeDay = fill.gameDay();
        pendingLongOpen = 0L;
        pendingLongClose = 0L;
        pendingShortOpen = 0L;
        pendingShortClose = 0L;
        longBaseAvailable = longReliable && longUnits > 0L;
        shortBaseAvailable = shortReliable && shortUnits > 0L;
      }

      FillPositionEffectV1 effect = fill.positionEffect();
      long units = fill.quantity().units();
      if (units <= 0L) {
        continue;
      }
      if (effect == FillPositionEffectV1.UNKNOWN) {
        longReliable = false;
        shortReliable = false;
        pendingLongOpen = 0L;
        pendingLongClose = 0L;
        pendingShortOpen = 0L;
        pendingShortClose = 0L;
        continue;
      }

      boolean eligible = !excluded.contains(fill.fillId());
      if (!eligible) {
        pendingLongOpen = 0L;
        pendingLongClose = 0L;
        pendingShortOpen = 0L;
        pendingShortClose = 0L;
      }

      if (effect == FillPositionEffectV1.OPEN_LONG) {
        if (eligible && longBaseAvailable) {
          long remaining = units;
          long matched = Math.min(remaining, pendingLongClose);
          pendingLongClose -= matched;
          remaining -= matched;
          if (matched > 0L) {
            completions.add(fill.fillId());
          }
          pendingLongOpen += remaining;
        }
        if (Long.MAX_VALUE - longUnits < units) {
          longReliable = false;
          pendingLongOpen = 0L;
          pendingLongClose = 0L;
        } else {
          longUnits += units;
        }
      } else if (effect == FillPositionEffectV1.CLOSE_LONG) {
        if (eligible && longBaseAvailable) {
          long remaining = units;
          long matched = Math.min(remaining, pendingLongOpen);
          pendingLongOpen -= matched;
          remaining -= matched;
          if (matched > 0L) {
            completions.add(fill.fillId());
          }
          pendingLongClose += remaining;
        }
        if (units > longUnits) {
          longReliable = false;
          longUnits = 0L;
          pendingLongOpen = 0L;
          pendingLongClose = 0L;
        } else {
          longUnits -= units;
        }
      } else if (effect == FillPositionEffectV1.OPEN_SHORT) {
        if (eligible && shortBaseAvailable) {
          long remaining = units;
          long matched = Math.min(remaining, pendingShortClose);
          pendingShortClose -= matched;
          remaining -= matched;
          if (matched > 0L) {
            completions.add(fill.fillId());
          }
          pendingShortOpen += remaining;
        }
        if (Long.MAX_VALUE - shortUnits < units) {
          shortReliable = false;
          pendingShortOpen = 0L;
          pendingShortClose = 0L;
        } else {
          shortUnits += units;
        }
      } else if (effect == FillPositionEffectV1.CLOSE_SHORT) {
        if (eligible && shortBaseAvailable) {
          long remaining = units;
          long matched = Math.min(remaining, pendingShortOpen);
          pendingShortOpen -= matched;
          remaining -= matched;
          if (matched > 0L) {
            completions.add(fill.fillId());
          }
          pendingShortClose += remaining;
        }
        if (units > shortUnits) {
          shortReliable = false;
          shortUnits = 0L;
          pendingShortOpen = 0L;
          pendingShortClose = 0L;
        } else {
          shortUnits -= units;
        }
      }
    }
    return completions;
  }
}
