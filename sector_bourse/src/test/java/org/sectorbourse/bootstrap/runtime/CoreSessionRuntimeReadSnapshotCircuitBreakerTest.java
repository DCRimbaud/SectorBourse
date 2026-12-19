/*
 * 职责：验证读快照的熔断证据旧构造器兼容、空覆盖和缺市场失败关闭。
 * 边界：使用最小不可变 runtime 身份和账户夹具，不启动游戏。
 */
package org.sectorbourse.bootstrap.runtime;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.account.CashAccountSnapshotV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.ledger.LedgerPartitionVersion;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.CircuitBreakerEvidenceV1;
import org.sectorbourse.contracts.risk.CircuitBreakerModeV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;

class CoreSessionRuntimeReadSnapshotCircuitBreakerTest {
  private static final String HASH =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

  @Test
  void legacyConstructorKeepsEmptyEvidenceAndNewConstructorAcceptsEmptyCoverage() {
    CoreSessionRuntimeReadSnapshotV1 legacy =
        new CoreSessionRuntimeReadSnapshotV1(
            identity(),
            account(),
            Collections.emptyList(),
            Collections.emptyList(),
            null,
            Collections.<String, FillStagedCommitMarketStateV1>emptyMap(),
            Collections.<String, Price>emptyMap(),
            null);
    assertTrue(legacy.circuitBreakerEvidence().isEmpty());

    CoreSessionRuntimeReadSnapshotV1 current =
        new CoreSessionRuntimeReadSnapshotV1(
            identity(),
            account(),
            Collections.emptyList(),
            Collections.emptyList(),
            Collections
                .<org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1>emptyList(),
            null,
            Collections.<String, FillStagedCommitMarketStateV1>emptyMap(),
            Collections.<String, Price>emptyMap(),
            null,
            Collections.<String, java.util.List<Price>>emptyMap(),
            Collections.<String, java.util.List<CommittedPriceSampleV1>>emptyMap(),
            Collections.<TradingFillViewV1>emptyList(),
            Collections.<CircuitBreakerEvidenceV1>emptyList());
    assertTrue(current.circuitBreakerEvidence().isEmpty());
  }

  @Test
  void evidenceWithoutMatchingCurrentMarketIsRejected() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new CoreSessionRuntimeReadSnapshotV1(
                identity(),
                account(),
                Collections.emptyList(),
                Collections.emptyList(),
                Collections
                    .<org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1>
                        emptyList(),
                null,
                Collections.<String, FillStagedCommitMarketStateV1>emptyMap(),
                Collections.<String, Price>emptyMap(),
                null,
                Collections.<String, java.util.List<Price>>emptyMap(),
                Collections.<String, java.util.List<CommittedPriceSampleV1>>emptyMap(),
                Collections.<TradingFillViewV1>emptyList(),
                Collections.singletonList(evidence())));
    assertThrows(
        NullPointerException.class,
        () ->
            new CoreSessionRuntimeReadSnapshotV1(
                identity(),
                account(),
                Collections.emptyList(),
                Collections.emptyList(),
                Collections
                    .<org.sectorbourse.contracts.execution.fill.FillStagedCommitRecordV1>
                        emptyList(),
                null,
                Collections.<String, FillStagedCommitMarketStateV1>emptyMap(),
                Collections.<String, Price>emptyMap(),
                null,
                Collections.<String, java.util.List<Price>>emptyMap(),
                Collections.<String, java.util.List<CommittedPriceSampleV1>>emptyMap(),
                Collections.<TradingFillViewV1>emptyList(),
                null));
  }

  private static CircuitBreakerEvidenceV1 evidence() {
    return new CircuitBreakerEvidenceV1(
        "equity:test",
        1L,
        0L,
        1,
        CircuitBreakerEvidenceV1.RETAIL_POLICY_ID,
        1,
        6_000_000L,
        3,
        20,
        3L,
        12_000_000L,
        25_000_000L,
        3L,
        0L,
        1L,
        0L,
        100_000L,
        99_000L,
        101_000L,
        100_000L,
        100_000L,
        0,
        0L,
        -1L,
        -1L,
        -1L,
        -1L,
        false,
        false,
        false,
        CircuitBreakerModeV1.NORMAL);
  }

  private static SessionRuntimeIdentityV1 identity() {
    Map<SessionRuntimeComponentV1, String> components =
        new EnumMap<SessionRuntimeComponentV1, String>(SessionRuntimeComponentV1.class);
    for (SessionRuntimeComponentV1 component : SessionRuntimeComponentV1.values()) {
      components.put(component, "component-" + component.name().toLowerCase(Locale.ROOT));
    }
    return new SessionRuntimeIdentityV1(
        "runtime-a", new GenerationId("0000000001"), components, HASH);
  }

  private static CashAccountSnapshotV1 account() {
    Money cash = Money.ofMinorUnits(1_000L);
    return new CashAccountSnapshotV1(
        "account-a",
        LedgerPartitionVersion.of(1L),
        HASH,
        cash,
        cash,
        Money.zero(),
        Money.zero(),
        cash);
  }
}
