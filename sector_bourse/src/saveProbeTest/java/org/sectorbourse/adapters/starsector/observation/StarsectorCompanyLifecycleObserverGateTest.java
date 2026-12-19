/*
 * 职责：验证旧档追赶市场日时不回写已领先的停产基线。
 * 边界：纯值测试，不访问游戏对象、正式存档或运行时。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;

class StarsectorCompanyLifecycleObserverGateTest {
  @Test
  void skipsStaleDisruptionObservationWhenPersistedLedgerIsAheadOfRuntimeDay() {
    IndustryDisruptionLedgerSnapshotV1 ledger =
        new IndustryDisruptionLedgerSnapshotV1(20L, Collections.emptyList());

    assertFalse(
        StarsectorCompanyLifecycleObserver.shouldObserveIndustryDisruption(
            19L, Optional.of(ledger)));
    assertTrue(
        StarsectorCompanyLifecycleObserver.shouldObserveIndustryDisruption(
            20L, Optional.of(ledger)));
    assertTrue(
        StarsectorCompanyLifecycleObserver.shouldObserveIndustryDisruption(21L, Optional.empty()));
  }
}
