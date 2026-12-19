/*
 * 职责：判断运行时或市场 lane 应继续旧公司身份还是使用可移植目录身份。
 * 边界：只做只读模式判断；不迁移状态、不修改快照、不从显示名或 Ticker 反推身份。
 * 失败语义：同一批股票 lane 混用 legacy 与 portable 身份时拒绝继续开日，等待显式迁移。
 */
package org.sectorbourse.contracts.company;

import java.util.Collection;
import java.util.Objects;

/** 公司身份解析模式的只读兼容策略。 */
public final class CompanyCatalogIdentityModeV1 {
  private static final String STOCK_PREFIX = "eq.";
  private static final String PORTABLE_STOCK_PREFIX = STOCK_PREFIX + CompanyPortableIdV1.PREFIX;

  private CompanyCatalogIdentityModeV1() {}

  /**
   * 判断既有生命周期快照是否可继续启用目录化新公司。
   *
   * <p>只要仍存在旧势力×语义行业财团，就继续旧路径；全新空快照或全部为目录身份时启用新路径。
   */
  public static boolean catalogContinuationEnabled(CompanyLifecycleSnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    return catalogContinuationEnabled(snapshot.states());
  }

  /** 按当前公司状态判断是否可继续启用目录化新公司。 */
  public static boolean catalogContinuationEnabled(Collection<CompanyLifecycleStateV1> states) {
    Objects.requireNonNull(states, "states");
    for (CompanyLifecycleStateV1 state : states) {
      CompanyLifecycleStateV1 checked = Objects.requireNonNull(state, "state");
      CompanyIdentityV1 identity = checked.identity();
      if (identity.aggregationKind() == CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM
          && !identity.independentMarketId().isPresent()) {
        return false;
      }
    }
    return true;
  }

  /**
   * 判断给定股票 lane 集合是否全部采用目录身份。
   *
   * <p>非股票或没有股票的集合返回 {@code false}，由调用方保持旧兼容路径。混合股票 lane 直接拒绝。
   */
  public static boolean catalogMarketSet(Collection<String> instrumentIds) {
    Objects.requireNonNull(instrumentIds, "instrumentIds");
    boolean legacy = false;
    boolean catalog = false;
    for (String value : instrumentIds) {
      String instrumentId = Objects.requireNonNull(value, "instrumentId");
      if (!instrumentId.startsWith(STOCK_PREFIX)) {
        continue;
      }
      if (instrumentId.startsWith(PORTABLE_STOCK_PREFIX)) {
        catalog = true;
      } else {
        legacy = true;
      }
    }
    if (legacy && catalog) {
      throw new IllegalArgumentException(
          "mixed legacy and catalog company instruments require explicit migration");
    }
    return catalog;
  }
}
