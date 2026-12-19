/*
 * 测试职责：验证市场日开盘源的压力扣除/限幅，以及缺失 economy selection 时不会误判退市。
 * 边界：只测试纯整数映射和状态映射，不读取游戏、不修改市场或公司生命周期。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.InstrumentStatus;

class StarsectorMarketDayOpenSourceTest {
  @Test
  void weightedPublicSignalPressureMovesTheOpenReference() {
    assertEquals(
        -19_500L, StarsectorMarketDayOpenSource.participantOpenPriceMoveRawBps(-19_500L, 0L));
    assertEquals(
        -25_200L, StarsectorMarketDayOpenSource.participantOpenPriceMoveRawBps(-25_200L, 0L));
  }

  @Test
  void warRiskAndDailyCapApplyAfterParticipantPressure() {
    assertEquals(
        -35_000L, StarsectorMarketDayOpenSource.participantOpenPriceMoveRawBps(-25_000L, 10_000L));
    assertEquals(
        5_000_000L, StarsectorMarketDayOpenSource.participantOpenPriceMoveRawBps(9_000_000L, 0L));
    assertEquals(
        -5_000_000L, StarsectorMarketDayOpenSource.participantOpenPriceMoveRawBps(-9_000_000L, 0L));
  }

  @Test
  void missingSelectionOnlySuspendsNonTerminalMarkets() {
    assertEquals(
        InstrumentStatus.SUSPENDED,
        StarsectorMarketDayOpenSource.frozenStatusFor(InstrumentStatus.ACTIVE));
    assertEquals(
        InstrumentStatus.SUSPENDED,
        StarsectorMarketDayOpenSource.frozenStatusFor(InstrumentStatus.SUSPENDED));
    assertEquals(
        InstrumentStatus.TERMINATION_PENDING,
        StarsectorMarketDayOpenSource.frozenStatusFor(InstrumentStatus.TERMINATION_PENDING));
  }

  @Test
  void explicitTerminalStatesRemainAuthoritative() {
    assertEquals(
        InstrumentStatus.DELIST_PENDING,
        StarsectorMarketDayOpenSource.frozenStatusFor(InstrumentStatus.DELIST_PENDING));
    assertEquals(
        InstrumentStatus.SETTLED,
        StarsectorMarketDayOpenSource.frozenStatusFor(InstrumentStatus.SETTLED));
  }
}
