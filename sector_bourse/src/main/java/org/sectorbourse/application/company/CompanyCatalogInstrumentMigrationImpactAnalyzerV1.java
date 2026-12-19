/*
 * 职责：清点核心运行时快照中会被公司目录股票主键迁移影响的已持久化引用。
 * 输入/输出：同一运行时快照与主键映射输出各 owner 的命中数量，不修改任何对象或哈希。
 * 边界：只统计 instrumentId 和 fill portfolio lane key；公司 ID、展示名和市场目录另行迁移。
 * 失败语义：空参数拒绝；映射未命中的标识不误报，结果保持不可变。
 */
package org.sectorbourse.application.company;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.sectorbourse.contracts.company.CompanyCatalogInstrumentMigrationMapV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimePositionSnapshotV1.AccountPositionSnapshotV1;
import org.sectorbourse.contracts.settlement.CompanyTerminationEventV1;

/** 公司目录股票主键迁移的离线影响清点器。 */
public final class CompanyCatalogInstrumentMigrationImpactAnalyzerV1 {
  private CompanyCatalogInstrumentMigrationImpactAnalyzerV1() {}

  /** 统计映射命中的所有已持久化 instrumentId 引用。 */
  public static ImpactV1 analyze(
      CoreSessionRuntimeSnapshotV1 snapshot, CompanyCatalogInstrumentMigrationMapV1 mapping) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(mapping, "mapping");
    MutableCounts counts = new MutableCounts();
    for (OrderV2 order : snapshot.orders().orders()) {
      counts.count(mapping, order.instrumentId(), Kind.ORDER);
    }
    for (AccountPositionSnapshotV1 account : snapshot.positions().accounts().values()) {
      account.lots().forEach(lot -> counts.count(mapping, lot.instrumentId(), Kind.POSITION_LOT));
    }
    for (java.util.List<LedgerTransaction> transactions :
        snapshot.ledger().transactionsByAccount().values()) {
      for (LedgerTransaction transaction : transactions) {
        for (LedgerPosting posting : transaction.postings()) {
          if (posting.instrumentId().isPresent()) {
            counts.count(mapping, posting.instrumentId().get(), Kind.LEDGER_POSTING);
          }
        }
      }
    }
    for (Map.Entry<String, RuntimeFillSnapshotV1> market :
        snapshot.fillPortfolio().markets().entrySet()) {
      counts.count(mapping, market.getKey(), Kind.MARKET_LANE);
      for (FillStagedCommitMarketStateV1 state : market.getValue().marketHistory()) {
        counts.count(mapping, state.snapshot().instrumentId(), Kind.FILL_MARKET_STATE);
      }
      for (FillStagedCommitRecordV1 record : market.getValue().records()) {
        counts.count(mapping, record.intent().instrumentId(), Kind.FILL_INTENT);
        counts.count(mapping, record.attributionRecord().instrumentId(), Kind.FILL_ATTRIBUTION);
      }
    }
    for (CompanyTerminationEventV1 event : snapshot.terminationEvents().events()) {
      counts.count(mapping, event.instrumentId(), Kind.TERMINATION_EVENT);
    }
    return counts.freeze();
  }

  private enum Kind {
    ORDER,
    POSITION_LOT,
    LEDGER_POSTING,
    MARKET_LANE,
    FILL_MARKET_STATE,
    FILL_INTENT,
    FILL_ATTRIBUTION,
    TERMINATION_EVENT
  }

  private static final class MutableCounts {
    private int orders;
    private int positionLots;
    private int ledgerPostings;
    private int marketLanes;
    private int fillMarketStates;
    private int fillIntents;
    private int fillAttributions;
    private int terminationEvents;
    private final Map<String, Integer> referencesByLegacyInstrument =
        new TreeMap<String, Integer>();

    private void count(
        CompanyCatalogInstrumentMigrationMapV1 mapping, String instrumentId, Kind kind) {
      if (!mapping.resolve(instrumentId).isPresent()) {
        return;
      }
      referencesByLegacyInstrument.merge(instrumentId, Integer.valueOf(1), Integer::sum);
      switch (kind) {
        case ORDER:
          orders++;
          break;
        case POSITION_LOT:
          positionLots++;
          break;
        case LEDGER_POSTING:
          ledgerPostings++;
          break;
        case MARKET_LANE:
          marketLanes++;
          break;
        case FILL_MARKET_STATE:
          fillMarketStates++;
          break;
        case FILL_INTENT:
          fillIntents++;
          break;
        case FILL_ATTRIBUTION:
          fillAttributions++;
          break;
        case TERMINATION_EVENT:
          terminationEvents++;
          break;
        default:
          throw new IllegalStateException("unhandled migration reference kind");
      }
    }

    private ImpactV1 freeze() {
      return new ImpactV1(
          orders,
          positionLots,
          ledgerPostings,
          marketLanes,
          fillMarketStates,
          fillIntents,
          fillAttributions,
          terminationEvents,
          referencesByLegacyInstrument);
    }
  }

  /** 各 persisted owner 的只读命中结果。 */
  public static final class ImpactV1 {
    private final int orders;
    private final int positionLots;
    private final int ledgerPostings;
    private final int marketLanes;
    private final int fillMarketStates;
    private final int fillIntents;
    private final int fillAttributions;
    private final int terminationEvents;
    private final Map<String, Integer> referencesByLegacyInstrument;

    private ImpactV1(
        int orders,
        int positionLots,
        int ledgerPostings,
        int marketLanes,
        int fillMarketStates,
        int fillIntents,
        int fillAttributions,
        int terminationEvents,
        Map<String, Integer> referencesByLegacyInstrument) {
      this.orders = orders;
      this.positionLots = positionLots;
      this.ledgerPostings = ledgerPostings;
      this.marketLanes = marketLanes;
      this.fillMarketStates = fillMarketStates;
      this.fillIntents = fillIntents;
      this.fillAttributions = fillAttributions;
      this.terminationEvents = terminationEvents;
      this.referencesByLegacyInstrument =
          Collections.unmodifiableMap(new TreeMap<String, Integer>(referencesByLegacyInstrument));
    }

    public int orders() {
      return orders;
    }

    public int positionLots() {
      return positionLots;
    }

    public int ledgerPostings() {
      return ledgerPostings;
    }

    public int marketLanes() {
      return marketLanes;
    }

    public int fillMarketStates() {
      return fillMarketStates;
    }

    public int fillIntents() {
      return fillIntents;
    }

    public int fillAttributions() {
      return fillAttributions;
    }

    public int terminationEvents() {
      return terminationEvents;
    }

    public Map<String, Integer> referencesByLegacyInstrument() {
      return referencesByLegacyInstrument;
    }

    public int totalReferences() {
      return orders
          + positionLots
          + ledgerPostings
          + marketLanes
          + fillMarketStates
          + fillIntents
          + fillAttributions
          + terminationEvents;
    }

    public boolean requiresMigration() {
      return totalReferences() > 0;
    }
  }
}
