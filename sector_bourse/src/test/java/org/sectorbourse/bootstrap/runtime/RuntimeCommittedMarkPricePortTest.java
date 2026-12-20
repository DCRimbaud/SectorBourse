/*
 * 测试职责：验证核心运行时的 clean-mark 端口只消费当前已提交市场状态。
 * 失败不变量：当前状态身份或对象哈希不一致时不得发布报价；缺失工具必须返回空。
 */
package org.sectorbourse.bootstrap.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.account.CommittedMarketClockV1;
import org.sectorbourse.contracts.account.MarkPriceQuoteV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.runtime.ReentrantMutationBarrierV1;
import org.sectorbourse.modules.execution.fill.FillStagedCommitTestFixture;

/** 当前 clean-mark 投影的窄化读取契约。 */
class RuntimeCommittedMarkPricePortTest {
  @Test
  void readsCurrentMapWithoutRebuildingPortfolioHistory() {
    FillStagedCommitMarketStateV1 state = FillStagedCommitTestFixture.validScenario().beforeMarket;
    AtomicInteger reads = new AtomicInteger();
    Map<String, FillStagedCommitMarketStateV1> current =
        Collections.singletonMap(FillStagedCommitTestFixture.INSTRUMENT_ID, state);
    RuntimeCommittedMarkPricePort marks =
        new RuntimeCommittedMarkPricePort(
            new ReentrantMutationBarrierV1(),
            () -> {
              reads.incrementAndGet();
              return current;
            });

    MarkPriceQuoteV1 quote = marks.mark(FillStagedCommitTestFixture.INSTRUMENT_ID).get();
    CommittedMarketClockV1 clock = marks.clock().get();

    assertEquals(state.snapshot().cleanMark(), quote.cleanMark());
    assertEquals(state.snapshot().tick(), quote.tick());
    assertEquals(state.snapshot().dayId(), quote.dayId());
    assertEquals(state.snapshot().snapshotHash(), quote.snapshotHash());
    assertEquals(state.dayState().liquidityDayStateHash(), quote.dayStateHash());
    assertEquals(state.impactState().impactStateHash(), quote.impactStateHash());
    assertEquals(1, clock.instrumentCount());
    assertFalse(marks.mark("equity:missing").isPresent());
    assertTrue(marks.supportsInstrument(FillStagedCommitTestFixture.INSTRUMENT_ID));
    assertTrue(reads.get() >= 4);
  }
}
