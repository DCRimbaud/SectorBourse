/*
 * 职责：从完整 committed 运行时快照派生不可变公司历史新闻档案。
 * 边界：只读公司生命周期与成交市场父历史中的公开信号，不生成模板新闻或本地化文本。
 * 失败语义：空参数拒绝；无公司/无来源输出空档案；同一来源哈希重复观察只保留首次冻结事实。
 */
package org.sectorbourse.application.company;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.sectorbourse.contracts.company.CompanyLifecycleEventV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveEntryV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSealedSnapshotV1;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;

/** 从 committed 运行时代际派生完整历史新闻档案。 */
public final class CompanyNewsArchiveDerivationV1 {
  private CompanyNewsArchiveDerivationV1() {}

  /** 派生完整、去重、确定性排序的历史新闻档案。 */
  public static CompanyNewsArchiveSnapshotV1 derive(CoreSessionRuntimeSnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    Map<String, Set<String>> companiesByMarket =
        companiesByMarket(snapshot.companyLifecycle().states());
    if (companiesByMarket.isEmpty()) {
      return new CompanyNewsArchiveSnapshotV1();
    }
    List<CompanyNewsArchiveEntryV1> entries = new ArrayList<CompanyNewsArchiveEntryV1>();
    Set<String> entryIds = new TreeSet<String>();
    for (RuntimeFillSnapshotV1 market : snapshot.fillPortfolio().markets().values()) {
      for (FillStagedCommitMarketStateV1 state : market.marketHistory()) {
        appendSignalEntries(companiesByMarket, state, entries, entryIds);
      }
    }
    for (CompanyLifecycleEventV1 event : snapshot.companyLifecycle().events()) {
      CompanyNewsArchiveEntryV1 entry = CompanyNewsArchiveEntryV1.fromLifecycleEvent(event);
      if (entryIds.add(entry.entryId())) {
        entries.add(entry);
      }
    }
    return new CompanyNewsArchiveSnapshotV1(entries);
  }

  /**
   * 从 sealed 运行时的近期窗口与公司生命周期派生可安全重建的历史新闻子集。
   *
   * <p>旧前缀只能由已持久化的 journal 档案保留；调用方必须与既有档案合并，不能用本结果 替换旧档案。
   */
  public static CompanyNewsArchiveSnapshotV1 derive(CoreSessionRuntimeSealedSnapshotV1 snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    Map<String, Set<String>> companiesByMarket =
        companiesByMarket(snapshot.companyLifecycle().states());
    if (companiesByMarket.isEmpty()) {
      return new CompanyNewsArchiveSnapshotV1();
    }
    List<CompanyNewsArchiveEntryV1> entries = new ArrayList<CompanyNewsArchiveEntryV1>();
    Set<String> entryIds = new TreeSet<String>();
    for (org.sectorbourse.contracts.runtime.RuntimeFillSealedSnapshotV1 lane :
        snapshot.fillPortfolio().markets().values()) {
      for (FillStagedCommitMarketStateV1 state : lane.retainedHistory()) {
        appendSignalEntries(companiesByMarket, state, entries, entryIds);
      }
    }
    for (CompanyLifecycleEventV1 event : snapshot.companyLifecycle().events()) {
      CompanyNewsArchiveEntryV1 entry = CompanyNewsArchiveEntryV1.fromLifecycleEvent(event);
      if (entryIds.add(entry.entryId())) {
        entries.add(entry);
      }
    }
    return new CompanyNewsArchiveSnapshotV1(entries);
  }

  /** 合并既有持久化档案与本次完整父历史派生结果；同 entryId 异载荷拒绝。 */
  public static CompanyNewsArchiveSnapshotV1 merge(
      CompanyNewsArchiveSnapshotV1 existing, CompanyNewsArchiveSnapshotV1 derived) {
    Objects.requireNonNull(existing, "existing");
    Objects.requireNonNull(derived, "derived");
    Map<String, CompanyNewsArchiveEntryV1> byId = new TreeMap<String, CompanyNewsArchiveEntryV1>();
    for (CompanyNewsArchiveEntryV1 entry : existing.entries()) {
      byId.put(entry.entryId(), entry);
    }
    for (CompanyNewsArchiveEntryV1 entry : derived.entries()) {
      CompanyNewsArchiveEntryV1 previous = byId.put(entry.entryId(), entry);
      if (previous != null && !previous.equals(entry)) {
        throw new IllegalArgumentException("conflicting historical news entry identity");
      }
    }
    return new CompanyNewsArchiveSnapshotV1(
        new ArrayList<CompanyNewsArchiveEntryV1>(byId.values()));
  }

  private static void appendSignalEntries(
      Map<String, Set<String>> companiesByMarket,
      FillStagedCommitMarketStateV1 state,
      List<CompanyNewsArchiveEntryV1> entries,
      Set<String> entryIds) {
    if (!state.participantContext().isPresent()) {
      return;
    }
    long day = state.snapshot().dayId();
    long tick = state.snapshot().tick();
    for (PublicMarketSignalV1 signal : state.participantContext().get().sourceSignals()) {
      Set<String> companies = companiesByMarket.get(signal.marketId());
      if (companies == null) {
        continue;
      }
      for (String companyId : companies) {
        CompanyNewsArchiveEntryV1 entry =
            CompanyNewsArchiveEntryV1.fromSignal(companyId, signal, day, tick);
        if (entryIds.add(entry.entryId())) {
          entries.add(entry);
        }
      }
    }
  }

  private static Map<String, Set<String>> companiesByMarket(List<CompanyLifecycleStateV1> states) {
    TreeMap<String, Set<String>> mutable = new TreeMap<String, Set<String>>();
    for (CompanyLifecycleStateV1 state : states) {
      String companyId = state.identity().companyId();
      for (String marketId : state.coveredMarketIds()) {
        Set<String> companies = mutable.get(marketId);
        if (companies == null) {
          companies = new TreeSet<String>();
          mutable.put(marketId, companies);
        }
        companies.add(companyId);
      }
    }
    TreeMap<String, Set<String>> immutable = new TreeMap<String, Set<String>>();
    for (Map.Entry<String, Set<String>> entry : mutable.entrySet()) {
      immutable.put(
          entry.getKey(), Collections.unmodifiableSet(new TreeSet<String>(entry.getValue())));
    }
    return Collections.unmodifiableMap(immutable);
  }
}
