/*
 * 测试职责：验证 Rust 市场时钟桥按真实单调时间节流轮询。
 * 边界：纯边界测试，不读取游戏时钟、不启动 Campaign、不修改运行时。
 */

package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.CashTradingObservationV1;
import sxb.protocol.SxbMarketAdvanceCompanyDayObservationDtoV1T;

class StarsectorMarketClockScriptTest {
  @Test
  void pollingUsesRealMonotonicIntervalsRatherThanAccumulatedFrameAmount() {
    assertTrue(StarsectorMarketClockScript.pollDue(true, false, 0L, 0L));
    assertFalse(
        StarsectorMarketClockScript.pollDue(
            false, false, StarsectorMarketClockScript.POLL_INTERVAL_NANOS - 1L, 0L));
    assertTrue(
        StarsectorMarketClockScript.pollDue(
            false, false, StarsectorMarketClockScript.POLL_INTERVAL_NANOS, 0L));
    assertFalse(
        StarsectorMarketClockScript.pollDue(
            false, true, StarsectorMarketClockScript.CATCH_UP_RETRY_NANOS - 1L, 0L));
    assertTrue(
        StarsectorMarketClockScript.pollDue(
            false, true, StarsectorMarketClockScript.CATCH_UP_RETRY_NANOS, 0L));
  }

  @Test
  void inactiveSessionCallbackReturnsBeforeClockOrAuthorityLookup() {
    AtomicInteger authorityLookups = new AtomicInteger();
    StarsectorMarketClockScript script =
        new StarsectorMarketClockScript(
            () -> {
              authorityLookups.incrementAndGet();
              return Optional.empty();
            },
            1,
            (closedDay, context) -> new SxbMarketAdvanceCompanyDayObservationDtoV1T(),
            () -> {},
            () -> false);

    script.advance(1f);

    assertEquals(0, authorityLookups.get());
  }

  @Test
  void hostGateBlocksClockAndAuthorityWorkDuringNewGameAdvance() {
    AtomicInteger authorityLookups = new AtomicInteger();
    StarsectorMarketClockScript script =
        new StarsectorMarketClockScript(
            () -> {
              authorityLookups.incrementAndGet();
              return Optional.empty();
            },
            1,
            (closedDay, context) -> new SxbMarketAdvanceCompanyDayObservationDtoV1T(),
            null,
            () -> {},
            () -> true,
            () -> false);

    // 新档预演会以 2.5 秒的 amount 推进 TITLE 时钟；门禁必须早于时钟和 authority 查询生效。
    script.advance(2.5f);

    assertEquals(0, authorityLookups.get());
  }

  @Test
  void clockBridgeDoesNotTickWhileCampaignPausedOrInCombat() {
    StarsectorMarketClockScript script =
        new StarsectorMarketClockScript(
            Optional::empty,
            1,
            (closedDay, context) -> new SxbMarketAdvanceCompanyDayObservationDtoV1T());

    // 进入战斗或暂停时 Campaign 不会调度 runWhilePaused=false 的脚本，市场时钟随宿主人为冻结。
    assertFalse(script.runWhilePaused());
  }

  @Test
  void catchUpDecisionDistinguishesDayAndTickWithoutAdvancingBackwards() {
    String hash = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    GenerationId generation = new GenerationId("0000000001");
    CashTradingObservationV1 dayTwoTickZero =
        new CashTradingObservationV1(generation, 4L, 2L, 0L, hash);
    assertTrue(StarsectorMarketClockScript.needsAdvance(dayTwoTickZero, 2L, 1));
    assertFalse(StarsectorMarketClockScript.needsAdvance(dayTwoTickZero, 2L, 0));
    assertFalse(StarsectorMarketClockScript.needsAdvance(dayTwoTickZero, 1L, 5));

    CashTradingObservationV1 dayOneTickThree =
        new CashTradingObservationV1(generation, 4L, 1L, 3L, hash);
    assertTrue(StarsectorMarketClockScript.needsAdvance(dayOneTickThree, 2L, 0));
    assertFalse(StarsectorMarketClockScript.needsAdvance(dayOneTickThree, 1L, 3));
  }
}
