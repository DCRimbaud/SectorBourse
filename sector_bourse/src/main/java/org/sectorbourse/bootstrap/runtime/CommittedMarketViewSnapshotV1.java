/*
 * 职责：冻结 UI 所需的当前市场 lane、前一价和有界 clean-mark 历史。
 * 边界：不包含账户、订单、成交 journal、风险或全市场逐 tick 样本。
 * 不变量：全部市场共享同一 generation/day/tick，历史键必须对应当前市场。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.market.Price;

/** 终端市场区域使用的轻量不可变视图。 */
public final class CommittedMarketViewSnapshotV1 {
  private final CommittedMarketQuoteSnapshotV1 quotes;
  private final Map<String, Price> previousCleanMarks;
  private final Map<String, List<Price>> recentCleanMarks;

  CommittedMarketViewSnapshotV1(
      CommittedMarketQuoteSnapshotV1 quotes,
      Map<String, Price> previousCleanMarks,
      Map<String, List<Price>> recentCleanMarks) {
    this.quotes = Objects.requireNonNull(quotes, "quotes");
    Objects.requireNonNull(previousCleanMarks, "previousCleanMarks");
    Objects.requireNonNull(recentCleanMarks, "recentCleanMarks");
    TreeMap<String, Price> previous = new TreeMap<String, Price>();
    for (Map.Entry<String, Price> entry : previousCleanMarks.entrySet()) {
      if (!quotes.markets().containsKey(entry.getKey())) {
        throw new IllegalArgumentException("previous mark has no current market");
      }
      previous.put(entry.getKey(), Objects.requireNonNull(entry.getValue(), "previous mark"));
    }
    TreeMap<String, List<Price>> recent = new TreeMap<String, List<Price>>();
    for (Map.Entry<String, List<Price>> entry : recentCleanMarks.entrySet()) {
      if (!quotes.markets().containsKey(entry.getKey())) {
        throw new IllegalArgumentException("recent marks have no current market");
      }
      List<Price> values = Objects.requireNonNull(entry.getValue(), "recent marks");
      List<Price> copied = new ArrayList<Price>(values.size());
      for (Price value : values) {
        copied.add(Objects.requireNonNull(value, "recent clean mark"));
      }
      recent.put(entry.getKey(), Collections.unmodifiableList(copied));
    }
    this.previousCleanMarks = Collections.unmodifiableMap(previous);
    this.recentCleanMarks = Collections.unmodifiableMap(recent);
  }

  /** 返回已提交市场身份和当前报价。 */
  public CommittedMarketQuoteSnapshotV1 quotes() {
    return quotes;
  }

  /** 返回主市场 lane。 */
  public FillStagedCommitMarketStateV1 primary() {
    return quotes.primary();
  }

  /** 返回全部当前市场 lane。 */
  public Map<String, FillStagedCommitMarketStateV1> markets() {
    return quotes.markets();
  }

  /** 返回上一 clean mark。 */
  public Map<String, Price> previousCleanMarks() {
    return previousCleanMarks;
  }

  /** 返回按工具索引的有界 clean-mark 历史。 */
  public Map<String, List<Price>> recentCleanMarks() {
    return recentCleanMarks;
  }
}
