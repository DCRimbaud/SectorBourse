/*
 * 测试职责：验证“全历史分时”通过排他游标跨页读取且不丢失旧样本。
 * 边界：只测试核心分页合并算法，不加载原生库、不启动游戏。
 */
package org.sectorbourse.bootstrap.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;

class TradingRuntimeIntradayHistoryPaginationTest {
  @Test
  void readsEveryPageAndRestoresOldestToNewestOrder() {
    List<CommittedPriceSampleV1> all = new ArrayList<CommittedPriceSampleV1>();
    for (long day = 1; day <= 501; day++) {
      for (long tick = 0; tick < 10; tick++) {
        all.add(new CommittedPriceSampleV1(day, tick, Price.ofRaw(1000L + day * 10L + tick)));
      }
    }

    List<CommittedPriceSampleV1> merged =
        TradingRuntimeSessionV1.readAllIntradayHistory(
            "equity:test",
            (id, limit, day, tick) -> {
              assertEquals("equity:test", id);
              assertEquals(TradingRuntimeSessionV1.MAX_PRICE_HISTORY_PAGE_SAMPLES, limit);
              List<CommittedPriceSampleV1> selected = new ArrayList<CommittedPriceSampleV1>();
              for (CommittedPriceSampleV1 sample : all) {
                boolean older =
                    day == null
                        || sample.dayId() < day.longValue()
                        || (sample.dayId() == day.longValue() && sample.tick() < tick.longValue());
                if (older) {
                  selected.add(sample);
                }
              }
              int from = Math.max(0, selected.size() - limit);
              return new ArrayList<CommittedPriceSampleV1>(selected.subList(from, selected.size()));
            });

    assertEquals(all, merged);
  }

  @Test
  void rejectsCursorThatDoesNotMoveStrictlyOlder() {
    CommittedPriceSampleV1 sample = new CommittedPriceSampleV1(2L, 3L, Price.ofRaw(1000L));
    assertThrows(
        IllegalStateException.class,
        () ->
            TradingRuntimeSessionV1.readAllIntradayHistory(
                "equity:test",
                (id, limit, day, tick) ->
                    Collections.nCopies(
                        TradingRuntimeSessionV1.MAX_PRICE_HISTORY_PAGE_SAMPLES, sample)));
  }
}
