/*
 * 职责：验证 Java live 客户端把生命周期原始事实送入 Rust 账户快照并严格解析返回值。
 * 边界：使用值型模拟传输，不加载 DLL、不访问游戏或正式存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyLifecycleTerminalStatusReadViewV1;

class LiveRuntimeClientV1LifecycleStatusTest {
  private static final String HASH =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

  @Test
  void sendsLifecycleFactsAndParsesRustTerminalStatuses() {
    LifecycleTransport transport = new LifecycleTransport(accountResponse(validStatus()));
    LiveRuntimeClientV1 client = LiveRuntimeClientV1.initialize(initializedResponse(), transport);
    CashTradingAccountReadViewV1.LifecycleMarketContextV1 context =
        new CashTradingAccountReadViewV1.LifecycleMarketContextV1(
            "equity:aaa",
            InstrumentStatus.ACTIVE,
            InstrumentAvailability.TRADABLE,
            InstrumentLifecycle.DELIST_PENDING,
            Boolean.TRUE);

    CashTradingAccountReadViewV1 account =
        client.accountSnapshot("acct-a", Collections.singletonList(context));

    assertTrue(transport.lastRequest.contains("\"lifecycleMarkets\":["));
    assertTrue(transport.lastRequest.contains("\"companyPresent\":true"));
    assertTrue(transport.lastRequest.contains("\"companyLifecycle\":\"DELIST_PENDING\""));
    assertTrue(transport.lastRequest.contains("\"companyListed\":true"));
    Map<String, CompanyLifecycleTerminalStatusReadViewV1> statuses =
        account.lifecycleTerminalStatuses();
    assertEquals(1, statuses.size());
    CompanyLifecycleTerminalStatusReadViewV1 status = statuses.get("equity:aaa");
    assertEquals(InstrumentStatus.DELIST_PENDING, status.instrumentStatus());
    assertEquals(InstrumentAvailability.TRADABLE, status.availability());
    assertEquals(3L, status.positionUnits().getAsLong());
    assertEquals(1L, status.activeOrderCount());
    assertTrue(status.hasResidualPosition());
    assertTrue(status.blockedByActiveOrders());
    assertEquals(0L, client.observation().sequence());
  }

  @Test
  void rejectsInconsistentOrUnsortedLifecycleStatuses() {
    String inconsistent =
        validStatus().replace("\"blockedByActiveOrders\":true", "\"blockedByActiveOrders\":false");
    LiveRuntimeClientV1 badFlags =
        LiveRuntimeClientV1.initialize(
            initializedResponse(), new LifecycleTransport(accountResponse(inconsistent)));
    assertThrows(LiveRuntimeClientException.class, () -> badFlags.accountSnapshot("acct-a"));

    String second =
        "{\"instrumentId\":\"equity:bbb\",\"instrumentStatus\":\"ACTIVE\","
            + "\"availability\":\"TRADABLE\",\"positionUnits\":0,"
            + "\"activeOrderCount\":0,\"normallyTradable\":true,"
            + "\"terminationPending\":false,\"hasResidualPosition\":false,"
            + "\"blockedByActiveOrders\":false,\"cashSettlementReady\":false,"
            + "\"noResidualPosition\":false,\"settled\":false}";
    String unsorted = accountResponse(second + "," + validStatus());
    LiveRuntimeClientV1 badOrder =
        LiveRuntimeClientV1.initialize(initializedResponse(), new LifecycleTransport(unsorted));
    assertThrows(LiveRuntimeClientException.class, () -> badOrder.accountSnapshot("acct-a"));
  }

  private static String validStatus() {
    return "{\"instrumentId\":\"equity:aaa\",\"instrumentStatus\":\"DELIST_PENDING\","
        + "\"availability\":\"TRADABLE\",\"positionUnits\":3,"
        + "\"activeOrderCount\":1,\"normallyTradable\":false,"
        + "\"terminationPending\":true,\"hasResidualPosition\":true,"
        + "\"blockedByActiveOrders\":true,\"cashSettlementReady\":false,"
        + "\"noResidualPosition\":false,\"settled\":false}";
  }

  private static String accountResponse(String lifecycleStatuses) {
    return "{\"status\":\"ACCOUNT_SNAPSHOT\",\"diagnosticCode\":null,\"diagnostic\":null,"
        + "\"handleId\":7,\"sequence\":0,\"generation\":\"0000000001\","
        + "\"dayId\":1,\"tick\":0,\"ledgerTick\":0,\"stateHash\":\""
        + HASH
        + "\",\"result\":{\"accountId\":\"acct-a\",\"cash\":{"
        + "\"freeMinorUnits\":0,\"reservedOrderMinorUnits\":0,"
        + "\"restrictedShortMinorUnits\":0,\"settlementHoldbackMinorUnits\":0,"
        + "\"payableReserveMinorUnits\":0,\"totalMinorUnits\":0,"
        + "\"ledgerVersion\":0,\"ledgerHash\":\""
        + HASH
        + "\"},\"positions\":[],\"openReservations\":[],\"recentFills\":[],"
        + "\"recentLedgerEvents\":[],\"realizedPnl\":{\"available\":false,"
        + "\"valueMinorUnits\":null,\"source\":\"TEST\","
        + "\"unavailableReason\":\"UNAVAILABLE\"},"
        + "\"unrealizedPnlSummary\":{\"positions\":[],"
        + "\"totalUnrealizedPnlMinorUnits\":null,"
        + "\"totalCostBasisMinorUnits\":null,\"direction\":\"UNAVAILABLE\","
        + "\"complete\":false,\"returnPercentText\":\"-\"},"
        + "\"lifecycleTerminalStatuses\":["
        + lifecycleStatuses
        + "],\"evidence\":{\"source\":\"COMMITTED_LIVE_RUNTIME_STATE_HASH\","
        + "\"snapshotStateHash\":\""
        + HASH
        + "\"}},\"snapshotJson\":null}";
  }

  private static String initializedResponse() {
    return "{\"status\":\"INITIALIZED\",\"diagnosticCode\":null,\"diagnostic\":null,"
        + "\"handleId\":7,\"sequence\":0,\"generation\":\"0000000001\","
        + "\"dayId\":1,\"tick\":0,\"ledgerTick\":0,\"stateHash\":\""
        + HASH
        + "\",\"result\":null,\"snapshotJson\":null}";
  }

  private static final class LifecycleTransport implements LiveRuntimeClientV1.Transport {
    private final String response;
    private String lastRequest = "";

    private LifecycleTransport(String response) {
      this.response = response;
    }

    @Override
    public String initialize(String requestJson) {
      return initializedResponse();
    }

    @Override
    public String restore(String requestJson) {
      throw new UnsupportedOperationException("restore is not used");
    }

    @Override
    public String preview(long handleId, String requestJson) {
      throw new UnsupportedOperationException("preview is not used");
    }

    @Override
    public String submit(long handleId, String requestJson) {
      throw new UnsupportedOperationException("submit is not used");
    }

    @Override
    public String cancel(long handleId, String requestJson) {
      throw new UnsupportedOperationException("cancel is not used");
    }

    @Override
    public String setQuotes(long handleId, String requestJson) {
      throw new UnsupportedOperationException("quotes are not used");
    }

    @Override
    public String advanceTick(long handleId, String requestJson) {
      throw new UnsupportedOperationException("tick is not used");
    }

    @Override
    public String readView(long handleId, String requestJson) {
      throw new UnsupportedOperationException("readView is not used");
    }

    @Override
    public String readRisk(long handleId, String requestJson) {
      throw new UnsupportedOperationException("readRisk is not used");
    }

    @Override
    public String readCompanyValuation(long handleId, String requestJson) {
      throw new UnsupportedOperationException("company valuation is not used");
    }

    @Override
    public String accountSnapshot(long handleId, String requestJson) {
      lastRequest = requestJson;
      return response;
    }

    @Override
    public String orderSnapshot(long handleId, String requestJson) {
      throw new UnsupportedOperationException("order snapshot is not used");
    }

    @Override
    public String snapshot(long handleId) {
      throw new UnsupportedOperationException("snapshot is not used");
    }

    @Override
    public String close(long handleId) {
      throw new UnsupportedOperationException("close is not used");
    }
  }
}
