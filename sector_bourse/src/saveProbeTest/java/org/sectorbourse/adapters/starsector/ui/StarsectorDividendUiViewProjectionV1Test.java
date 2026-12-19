/*
 * 测试职责：验证原始分红视图端口的 ABI81 请求、DTO 映射和严格响应解析。
 * 边界：使用最小原始视图 DTO 与假原生响应，不加载 DLL、启动游戏或读取存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendActionStatusUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendDirectionUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendPaymentStatusUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendUiViewV1;
import org.sectorbourse.adapters.starsector.ui.StarsectorDividendUiViewProjectionV1.SourceActionV1;
import org.sectorbourse.adapters.starsector.ui.StarsectorDividendUiViewProjectionV1.SourceClaimV1;
import org.sectorbourse.adapters.starsector.ui.StarsectorDividendUiViewProjectionV1.SourcePaymentItemV1;
import org.sectorbourse.adapters.starsector.ui.StarsectorDividendUiViewProjectionV1.SourceReceiptV1;
import org.sectorbourse.adapters.starsector.ui.StarsectorDividendUiViewProjectionV1.SourceViewV1;

class StarsectorDividendUiViewProjectionV1Test {
  @Test
  void serializesRawViewAndMapsRustFilteredResult() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorDividendUiViewProjectionV1 projection =
        new StarsectorDividendUiViewProjectionV1(
            request -> {
              captured.set(request);
              return projectedResponse();
            });
    SourceViewV1 source = source();

    DividendUiViewV1 view =
        projection.project(
            source, "account-a", new LinkedHashSet<String>(Arrays.asList("equity:a")));

    assertEquals(9L, view.authoritySequence());
    assertEquals(5L, view.serviceDay());
    assertEquals("scenario-a", view.activeScenario().get());
    assertEquals(1, view.actions().size());
    assertEquals("a", view.actions().get(0).actionId());
    assertTrue(view.actions().get(0).quoteAvailable());
    assertEquals(DividendActionStatusUiV1.PAYABLE, view.actions().get(0).status());
    assertEquals(1, view.claims().size());
    assertEquals(DividendDirectionUiV1.RECEIVABLE, view.claims().get(0).direction());
    assertEquals(1, view.receipts().size());
    assertEquals(DividendPaymentStatusUiV1.PARTIALLY_PAID, view.receipts().get(0).status());
    assertEquals(1, view.paymentItems().size());
    assertTrue(captured.get().contains("\"accountId\":\"account-a\""));
    assertTrue(captured.get().contains("\"quotedInstrumentIds\":[\"equity:a\"]"));
    assertTrue(captured.get().contains("\"authoritySequence\":9"));
    assertEquals(81, SectorBourseNativeBridge.LIVE_OPERATION_PROJECT_DIVIDEND_UI_VIEW);
  }

  @Test
  void rejectsMalformedFailureAndUnknownStatusResponses() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorDividendUiViewProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"authoritySequence\":null,\"serviceDay\":null,"
                    + "\"activeScenario\":null,\"actions\":[],\"claims\":[],"
                    + "\"receipts\":[],\"paymentItems\":[],"
                    + "\"diagnosticCode\":\"SXB-DIVIDEND-VIEW-REQUEST\"}"));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorDividendUiViewProjectionV1.parseResponse("{}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorDividendUiViewProjectionV1.parseResponse(
                projectedResponse().replace("\"PAYABLE\"", "\"UNKNOWN\"")));
  }

  private static SourceViewV1 source() {
    return new SourceViewV1(
        9L,
        5L,
        "scenario-a",
        Collections.singletonList(
            new SourceActionV1("a", "company-a", "equity:a", 0L, 1L, 2L, 5L, 100L, "PAYABLE")),
        Collections.singletonList(
            new SourceClaimV1("claim-a", "a", "account-a", "equity:a", 2L, "RECEIVABLE", 200L, 1L)),
        Collections.singletonList(
            new SourceReceiptV1("claim-a", "a", "PARTIALLY_PAID", 0L, 100L, 100L, 100L, 5L)),
        Collections.singletonList(
            new SourcePaymentItemV1(
                "claim-a", "a", "account-a", "equity:a", "RECEIVABLE", 200L, 100L, 100L)));
  }

  private static String projectedResponse() {
    return "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"authoritySequence\":9,"
        + "\"serviceDay\":5,\"activeScenario\":\"scenario-a\",\"actions\":["
        + "{\"actionId\":\"a\",\"companyId\":\"company-a\","
        + "\"instrumentId\":\"equity:a\",\"announceDay\":0,\"recordDay\":1,"
        + "\"exDay\":2,\"payDay\":5,\"amountPerShareMinorUnits\":100,"
        + "\"status\":\"PAYABLE\",\"quoteAvailable\":true}],\"claims\":["
        + "{\"claimId\":\"claim-a\",\"actionId\":\"a\",\"accountId\":\"account-a\","
        + "\"instrumentId\":\"equity:a\",\"quantityUnits\":2,"
        + "\"direction\":\"RECEIVABLE\",\"amountMinorUnits\":200,"
        + "\"recordDay\":1}],\"receipts\":["
        + "{\"claimId\":\"claim-a\",\"actionId\":\"a\",\"status\":\"PARTIALLY_PAID\","
        + "\"previousCumulativePaidMinorUnits\":0,\"paymentAmountMinorUnits\":100,"
        + "\"cumulativePaidMinorUnits\":100,\"remainingAmountMinorUnits\":100,"
        + "\"observedDay\":5}],\"paymentItems\":["
        + "{\"claimId\":\"claim-a\",\"actionId\":\"a\",\"accountId\":\"account-a\","
        + "\"instrumentId\":\"equity:a\",\"direction\":\"RECEIVABLE\","
        + "\"claimAmountMinorUnits\":200,\"cumulativePaidMinorUnits\":100,"
        + "\"remainingAmountMinorUnits\":100}],\"diagnosticCode\":null}";
  }
}
