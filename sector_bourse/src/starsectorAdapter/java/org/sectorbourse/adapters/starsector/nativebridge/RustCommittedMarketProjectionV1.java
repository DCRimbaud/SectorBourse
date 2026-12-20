/*
 * 职责：从同一 Rust live handle 的 canonical committed snapshot 与 ABI115 host view 解码市场、
 * 公司生命周期、产业停产基线及历史新闻只读投影，并维护仅供 UI 使用的有界显示历史。
 * 边界：不持有 CoreSessionRuntime 或 Java 权威状态，历史缓存不参与定价、成交或账本。
 * 失败语义：缺失、过期、跨 observation、fence 或 side domain 不一致时 fail closed。
 * 线程/生命周期：读取必须由 owner 线程执行；关闭由所属现金会话统一负责。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimeReadSnapshotV1;
import org.sectorbourse.bootstrap.runtime.SessionRuntimeIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.runtime.CashTradingObservationV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;

final class RustCommittedMarketProjectionV1 implements RustMarketStateProjectionV1 {
  private static final int MAX_CLEAN_MARKS =
      CoreSessionRuntimeReadSnapshotV1.MAX_RECENT_CLEAN_MARKS;
  private static final int MAX_SAMPLES = CoreSessionRuntimeReadSnapshotV1.MAX_RECENT_PRICE_SAMPLES;

  private final RustAuthoritativeCashSessionV1 cashSession;
  private final String accountId;
  private final SessionRuntimeIdentityV1 identity;
  private final Map<String, Deque<CommittedPriceSampleV1>> histories =
      new TreeMap<String, Deque<CommittedPriceSampleV1>>();
  private String cachedObservationKey;
  private RustHostRuntimeCoreViewV1.SnapshotV1 cachedHostSnapshot;
  private ViewV1 cachedView;

  RustCommittedMarketProjectionV1(
      RustAuthoritativeCashSessionV1 cashSession,
      String accountId,
      SessionRuntimeIdentityV1 identity) {
    this.cashSession = Objects.requireNonNull(cashSession, "cashSession");
    this.accountId = requireText(accountId, "accountId");
    this.identity = Objects.requireNonNull(identity, "identity");
  }

  @Override
  public SessionRuntimeIdentityV1 identity() {
    return identity;
  }

  @Override
  public ViewV1 readMarketView() {
    readHostSnapshot();
    return cachedView;
  }

  /** 返回与当前观察绑定的完整 ABI115 host snapshot，重复观察复用同一不可变结果。 */
  RustHostRuntimeCoreViewV1.SnapshotV1 readHostSnapshot() {
    CashTradingObservationV1 observation = cashSession.observation();
    String observationKey = observationKey(observation);
    if (cachedHostSnapshot != null && observationKey.equals(cachedObservationKey)) {
      return cachedHostSnapshot;
    }
    RustHostRuntimeCoreViewV1.SnapshotV1 host =
        RustHostRuntimeCoreViewV1.read(cashSession, accountId, identity);
    if (!observation.equals(host.observation())) {
      throw new IllegalStateException("committed host view crossed the current observation fence");
    }
    RustMarketStateDecoderV1.DecodedMarketStateV1 decoded = host.marketState();
    TreeMap<String, Price> previous = new TreeMap<String, Price>();
    TreeMap<String, java.util.List<Price>> recent = new TreeMap<String, java.util.List<Price>>();
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : decoded.markets.entrySet()) {
      String instrumentId = entry.getKey();
      Deque<CommittedPriceSampleV1> history =
          histories.computeIfAbsent(
              instrumentId, ignored -> new ArrayDeque<CommittedPriceSampleV1>());
      appendSample(history, CommittedPriceSampleV1.fromMarketState(entry.getValue()));
      ArrayList<Price> marks = new ArrayList<Price>(history.size());
      for (CommittedPriceSampleV1 sample : history) {
        marks.add(sample.price());
      }
      int from = Math.max(0, marks.size() - MAX_CLEAN_MARKS);
      java.util.List<Price> visible = marks.subList(from, marks.size());
      if (visible.size() >= 2) {
        previous.put(instrumentId, visible.get(visible.size() - 2));
      }
      recent.put(instrumentId, Collections.unmodifiableList(new ArrayList<Price>(visible)));
    }
    String primaryId =
        host.committedSnapshot()
            .primaryInstrumentId()
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "committed snapshot does not bind primaryInstrumentId"));
    FillStagedCommitMarketStateV1 primary = decoded.markets.get(primaryId);
    if (primary == null) {
      throw new IllegalStateException("committed primary instrument is absent from market lanes");
    }
    cachedView =
        new ViewV1(
            primary,
            new TreeMap<String, FillStagedCommitMarketStateV1>(decoded.markets),
            previous,
            recent,
            host.revisionKey());
    cachedHostSnapshot = host;
    cachedObservationKey = observationKey;
    return host;
  }

  private static void appendSample(
      Deque<CommittedPriceSampleV1> history, CommittedPriceSampleV1 sample) {
    while (!history.isEmpty() && history.peekLast().compareTo(sample) > 0) {
      history.removeLast();
    }
    if (!history.isEmpty() && history.peekLast().compareTo(sample) == 0) {
      history.removeLast();
    }
    history.addLast(sample);
    while (history.size() > MAX_SAMPLES) {
      history.removeFirst();
    }
  }

  @Override
  public java.util.List<CommittedPriceSampleV1> readPriceHistory(
      String instrumentId, int maximumSamples) {
    if (maximumSamples < 1 || maximumSamples > MAX_SAMPLES) {
      throw new IllegalArgumentException("maximumSamples is outside the supported range");
    }
    readMarketView();
    Deque<CommittedPriceSampleV1> history = histories.get(instrumentId);
    if (history == null) {
      return Collections.emptyList();
    }
    ArrayList<CommittedPriceSampleV1> values = new ArrayList<CommittedPriceSampleV1>(history);
    int from = Math.max(0, values.size() - maximumSamples);
    return Collections.unmodifiableList(
        new ArrayList<CommittedPriceSampleV1>(values.subList(from, values.size())));
  }

  @Override
  public Optional<CompanyLifecycleStateV1> companyForInstrument(String instrumentId) {
    return readHostSnapshot().companyForInstrument(instrumentId);
  }

  @Override
  public Optional<CompanyNewsArchiveSnapshotV1> companyNewsArchive() {
    return readHostSnapshot().companyNewsArchive();
  }

  @Override
  public Optional<IndustryDisruptionLedgerSnapshotV1> industryDisruptionLedger() {
    return readHostSnapshot().industryDisruptionLedger();
  }

  private static String observationKey(CashTradingObservationV1 observation) {
    return observation.generationId().value()
        + ":"
        + observation.sequence()
        + ":"
        + observation.dayId()
        + ":"
        + observation.tick()
        + ":"
        + observation.ledgerTick()
        + ":"
        + observation.stateHash();
  }

  private static String requireText(String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be empty");
    }
    return value;
  }
}
