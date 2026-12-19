/*
 * 测试职责：验证市场时钟到基金绝对 tick 的映射、冻结 NAV 截止点、货币基金版本化估值，
 * 以及综合指数缺失时的失败关闭语义。
 * 边界：使用内存 Transport 和 NAV 端口，不加载 DLL、不访问游戏、不写正式存档。
 * 最近修改：2026-12-09 19:30:00 +08:00。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.RustTradingAuthorityV1.CompositeNavSourceV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustTradingAuthorityV1.FundNavPortV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustTradingAuthorityV1.FundNavSchedulerV1;

/** 保护基金 NAV 生产调度的时钟、来源和幂等边界。 */
class RustTradingAuthorityFundNavScheduleTest {
  private static final String HASH =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

  @Test
  void mapsMarketTicksToMonotonicAbsoluteFundTicks() {
    assertEquals(10L, RustTradingAuthorityV1.fundServiceTick(5L, 0L, 2L));
    assertEquals(11L, RustTradingAuthorityV1.fundServiceTick(5L, 1L, 2L));

    assertEquals(10L, RustTradingAuthorityV1.fundServiceTick(5L, 0L, 4L));
    assertEquals(10L, RustTradingAuthorityV1.fundServiceTick(5L, 1L, 4L));
    assertEquals(11L, RustTradingAuthorityV1.fundServiceTick(5L, 2L, 4L));
    assertEquals(11L, RustTradingAuthorityV1.fundServiceTick(5L, 3L, 4L));

    assertEquals(10L, RustTradingAuthorityV1.fundServiceTick(5L, 0L, 1L));
    assertEquals(12L, RustTradingAuthorityV1.fundServiceTick(6L, 0L, 1L));
    assertThrows(
        IllegalArgumentException.class, () -> RustTradingAuthorityV1.fundServiceTick(0L, 2L, 2L));
    assertThrows(
        IllegalArgumentException.class, () -> RustTradingAuthorityV1.fundServiceTick(0L, 0L, 0L));
  }

  @Test
  void recognizesOnlyFrozenWeeklyCutoffTicks() {
    assertFalse(RustTradingAuthorityV1.isFundNavCutoffTick(9L));
    assertTrue(RustTradingAuthorityV1.isFundNavCutoffTick(10L));
    assertFalse(RustTradingAuthorityV1.isFundNavCutoffTick(11L));
    assertTrue(RustTradingAuthorityV1.isFundNavCutoffTick(24L));
    assertTrue(RustTradingAuthorityV1.isFundNavCutoffTick(38L));
  }

  @Test
  void moneyMarketV1UsesDocumentedSimpleAnnualAccrual() {
    assertEquals(10_000L, RustTradingAuthorityV1.moneyMarketNavRaw(0L));
    assertEquals(10_002L, RustTradingAuthorityV1.moneyMarketNavRaw(5L));
    assertEquals(10_006L, RustTradingAuthorityV1.moneyMarketNavRaw(12L));
    assertEquals(10_200L, RustTradingAuthorityV1.moneyMarketNavRaw(365L));
    assertThrows(
        IllegalArgumentException.class, () -> RustTradingAuthorityV1.moneyMarketNavRaw(-1L));
  }

  @Test
  void schedulerPublishesBothFundsOnlyAtCutoffAndReplaysLocally() {
    FundNavSchedulerV1 scheduler = new FundNavSchedulerV1();
    FakeFundNavPort port = new FakeFundNavPort();
    port.compositeStatus = LiveRuntimeClientV1.MutationStatusV1.UNCHANGED;

    assertFalse(scheduler.publishIfDue(port, 9L, 4L));
    assertEquals(0, port.compositePublishCount);
    assertEquals(0, port.moneyMarketPublishCount);

    assertTrue(scheduler.publishIfDue(port, 10L, 5L));
    assertEquals(1, port.compositePublishCount);
    assertEquals(1, port.moneyMarketPublishCount);
    assertEquals(10L, port.compositePublishedTick);
    assertEquals(10L, port.moneyMarketPublishedTick);
    assertEquals(123_456L, port.compositeNavRaw);
    assertEquals(10_002L, port.moneyMarketNavRaw);

    assertFalse(scheduler.publishIfDue(port, 10L, 5L));
    assertEquals(1, port.compositePublishCount);
    assertEquals(1, port.moneyMarketPublishCount);

    assertFalse(scheduler.publishIfDue(port, 12L, 6L));
    assertFalse(scheduler.publishIfDue(port, 14L, 7L));
    assertEquals(1, port.compositePublishCount);
    assertEquals(1, port.moneyMarketPublishCount);

    assertTrue(scheduler.publishIfDue(port, 24L, 12L));
    assertEquals(2, port.compositePublishCount);
    assertEquals(2, port.moneyMarketPublishCount);
    assertEquals(10_006L, port.moneyMarketNavRaw);
  }

  @Test
  void compositeFailurePreventsBothPublishesAndCanRetry() {
    FundNavSchedulerV1 scheduler = new FundNavSchedulerV1();
    FakeFundNavPort port = new FakeFundNavPort();
    port.failCompositeLoad = true;

    assertThrows(IllegalStateException.class, () -> scheduler.publishIfDue(port, 10L, 5L));
    assertEquals(1, port.compositeLoadCount);
    assertEquals(0, port.compositePublishCount);
    assertEquals(0, port.moneyMarketPublishCount);

    port.failCompositeLoad = false;
    assertTrue(scheduler.publishIfDue(port, 10L, 5L));
    assertEquals(2, port.compositeLoadCount);
    assertEquals(1, port.compositePublishCount);
    assertEquals(1, port.moneyMarketPublishCount);
  }

  @Test
  void selectsOnlyCompleteCommittedCompositeIndexLevel() {
    LiveRuntimeClientV1 client = indexClient("AVAILABLE", "12345", "[]");
    try {
      LiveRuntimeClientV1.ProductIndexLevelsViewV1 levels =
          client.readProductIndexLevels(0L).orElseThrow(AssertionError::new);
      CompositeNavSourceV1 source =
          RustTradingAuthorityV1.selectCompositeNavSource(levels, "0000000001", 5L, 0L, 10L);
      assertEquals(12_345L, source.navRaw());
      assertEquals("sxb-composite", source.sourceIndexId());
      assertTrue(source.certifiedSnapshotId().contains(HASH));
    } finally {
      client.close();
    }
  }

  @Test
  void rejectsUnavailableOrCrossFenceCompositeIndexLevel() {
    LiveRuntimeClientV1 unavailable = indexClient("UNAVAILABLE", "null", "[\"eq.missing\"]");
    try {
      LiveRuntimeClientV1.ProductIndexLevelsViewV1 levels =
          unavailable.readProductIndexLevels(0L).orElseThrow(AssertionError::new);
      assertThrows(
          IllegalStateException.class,
          () -> RustTradingAuthorityV1.selectCompositeNavSource(levels, "0000000001", 5L, 0L, 10L));
      assertThrows(
          IllegalStateException.class,
          () -> RustTradingAuthorityV1.selectCompositeNavSource(levels, "0000000001", 4L, 0L, 10L));
    } finally {
      unavailable.close();
    }
  }

  private static LiveRuntimeClientV1 indexClient(
      String status, String levelRaw, String missingComponentIds) {
    String initialized = envelope("INITIALIZED", null, 5L, 0L);
    String result =
        "{"
            + "\"catalogStateHash\":\""
            + HASH
            + "\","
            + "\"gameDay\":5,"
            + "\"indices\":[{"
            + "\"definitionHash\":\""
            + HASH
            + "\","
            + "\"indexId\":\"sxb-composite\","
            + "\"kind\":\"COMPOSITE\","
            + "\"levelRaw\":"
            + levelRaw
            + ","
            + "\"missingComponentIds\":"
            + missingComponentIds
            + ","
            + "\"status\":\""
            + status
            + "\""
            + "}]"
            + "}";
    String indexResponse = envelope("PRODUCT_INDEX_LEVELS", result, 5L, 0L);
    LiveRuntimeClientV1.Transport transport =
        (LiveRuntimeClientV1.Transport)
            Proxy.newProxyInstance(
                RustTradingAuthorityFundNavScheduleTest.class.getClassLoader(),
                new Class<?>[] {LiveRuntimeClientV1.Transport.class},
                (proxy, method, arguments) -> {
                  String name = method.getName();
                  if ("initialize".equals(name)) {
                    return initialized;
                  }
                  if ("readProductIndexLevels".equals(name)) {
                    return indexResponse;
                  }
                  if ("close".equals(name)) {
                    return envelope("CLOSED", null, 5L, 0L);
                  }
                  if ("toString".equals(name)) {
                    return "FundNavIndexTransport";
                  }
                  if ("hashCode".equals(name)) {
                    return Integer.valueOf(System.identityHashCode(proxy));
                  }
                  if ("equals".equals(name)) {
                    return Boolean.valueOf(proxy == arguments[0]);
                  }
                  throw new UnsupportedOperationException(name);
                });
    return LiveRuntimeClientV1.initialize("{}", transport);
  }

  private static String envelope(String status, String result, long dayId, long tick) {
    return "{"
        + "\"status\":\""
        + status
        + "\","
        + "\"diagnosticCode\":null,"
        + "\"diagnostic\":null,"
        + "\"handleId\":1,"
        + "\"sequence\":0,"
        + "\"generation\":\"0000000001\","
        + "\"dayId\":"
        + dayId
        + ","
        + "\"tick\":"
        + tick
        + ",\"ledgerTick\":"
        + tick
        + ","
        + "\"stateHash\":\""
        + HASH
        + "\","
        + "\"result\":"
        + result
        + ","
        + "\"snapshotJson\":null"
        + "}";
  }

  private static final class FakeFundNavPort implements FundNavPortV1 {
    private boolean failCompositeLoad;
    private int compositeLoadCount;
    private int compositePublishCount;
    private int moneyMarketPublishCount;
    private long compositePublishedTick = Long.MIN_VALUE;
    private long moneyMarketPublishedTick = Long.MIN_VALUE;
    private long compositeNavRaw;
    private long moneyMarketNavRaw;
    private LiveRuntimeClientV1.MutationStatusV1 compositeStatus =
        LiveRuntimeClientV1.MutationStatusV1.APPLIED;

    @Override
    public CompositeNavSourceV1 loadCompositeNav(long cutoffTick, long serviceDay) {
      compositeLoadCount++;
      if (failCompositeLoad) {
        throw new IllegalStateException("composite unavailable");
      }
      return new CompositeNavSourceV1(
          123_456L, "sxb-composite", "composite-close-" + serviceDay, "test-v1");
    }

    @Override
    public LiveRuntimeClientV1.MutationStatusV1 publishComposite(
        long cutoffTick, long publishedTick, CompositeNavSourceV1 source) {
      compositePublishCount++;
      compositePublishedTick = publishedTick;
      compositeNavRaw = source.navRaw();
      return compositeStatus;
    }

    @Override
    public LiveRuntimeClientV1.MutationStatusV1 publishMoneyMarket(
        long cutoffTick, long publishedTick, long serviceDay, long navRaw) {
      moneyMarketPublishCount++;
      moneyMarketPublishedTick = publishedTick;
      moneyMarketNavRaw = navRaw;
      return LiveRuntimeClientV1.MutationStatusV1.APPLIED;
    }
  }
}
