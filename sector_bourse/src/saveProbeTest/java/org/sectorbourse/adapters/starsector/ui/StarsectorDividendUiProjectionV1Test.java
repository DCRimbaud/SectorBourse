/*
 * 测试职责：验证分红 UI 状态机端口的 ABI80 请求、对象回映和严格解析。
 * 边界：使用纯值分红 UI DTO 和假原生响应，不加载 DLL、启动游戏或读取存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendActionStatusUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendActionUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendClaimUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendDirectionUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendPaymentItemUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendPaymentStatusUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendReceiptUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendUiViewV1;

class StarsectorDividendUiProjectionV1Test {
  @Test
  void serializesNoRuntimeAndMapsExplicitEmptyState() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorDividendUiProjectionV1 projection =
        new StarsectorDividendUiProjectionV1(
            request -> {
              captured.set(request);
              return projected("NO_RUNTIME", "[]", "[]", "[]", "[]");
            });

    DividendUiPresenterV1.ProjectionV1 result =
        projection.project(Optional.<DividendUiViewV1>empty(), null);

    assertEquals(DividendUiPresenterV1.StateV1.NO_RUNTIME, result.state());
    assertTrue(result.actions().isEmpty());
    assertEquals("{\"view\":null,\"selectedActionId\":null}", captured.get());
    assertEquals(80, SectorBourseNativeBridge.LIVE_OPERATION_PROJECT_DIVIDEND_UI);
  }

  @Test
  void forwardsViewAndMapsReturnedIdsAndPaymentItems() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorDividendUiProjectionV1 projection =
        new StarsectorDividendUiProjectionV1(
            request -> {
              captured.set(request);
              return projected(
                  "READY",
                  "[\"a\"]",
                  "[\"claim-a\"]",
                  "[\"claim-a\"]",
                  "[{\"claimId\":\"claim-a\",\"actionId\":\"a\","
                      + "\"canPay\":true,\"reasonCode\":\"PARTIAL_PAYMENT_REMAINS\"}]");
            });
    DividendActionUiV1 action = action();
    DividendClaimUiV1 claim = claim();
    DividendReceiptUiV1 receipt = receipt();
    DividendPaymentItemUiV1 item = item();
    DividendUiViewV1 view =
        new DividendUiViewV1(
            9L,
            5L,
            "scenario-a",
            Collections.singletonList(action),
            Collections.singletonList(claim),
            Collections.singletonList(receipt),
            Collections.singletonList(item));

    DividendUiPresenterV1.ProjectionV1 result = projection.project(Optional.of(view), "a");

    assertEquals(DividendUiPresenterV1.StateV1.READY, result.state());
    assertEquals(Optional.of(action).get(), result.actions().get(0));
    assertEquals(claim, result.claims().get(0));
    assertEquals(receipt, result.receipts().get(0));
    assertEquals(item, result.paymentItems().get(0).item());
    assertEquals(Optional.of(receipt), result.paymentItems().get(0).receipt());
    assertTrue(result.paymentItems().get(0).canPay());
    assertEquals("PARTIAL_PAYMENT_REMAINS", result.paymentItems().get(0).reasonCode());
    assertTrue(captured.get().contains("\"serviceDay\":5"));
    assertTrue(captured.get().contains("\"quoteAvailable\":true"));
    assertTrue(captured.get().contains("\"selectedActionId\":\"a\""));
  }

  @Test
  void rejectsUnknownReferencesAndMalformedResponses() {
    DividendUiViewV1 view =
        new DividendUiViewV1(
            1L,
            5L,
            null,
            Collections.singletonList(action()),
            Collections.singletonList(claim()),
            Collections.<DividendReceiptUiV1>emptyList(),
            Collections.singletonList(item()));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorDividendUiProjectionV1.parseResponse(
                projected("READY", "[\"missing\"]", "[\"claim-a\"]", "[]", "[]"),
                StarsectorDividendUiProjectionV1.Mapping.from(view)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorDividendUiProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"state\":null,"
                    + "\"actionIds\":[],\"claimIds\":[],\"receiptIds\":[],"
                    + "\"payments\":[],\"diagnosticCode\":\"SXB-DIVIDEND-UI-REQUEST\"}",
                StarsectorDividendUiProjectionV1.Mapping.from(null)));
  }

  private static String projected(
      String state, String actionIds, String claimIds, String receiptIds, String payments) {
    return "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"state\":\""
        + state
        + "\",\"actionIds\":"
        + actionIds
        + ",\"claimIds\":"
        + claimIds
        + ",\"receiptIds\":"
        + receiptIds
        + ",\"payments\":"
        + payments
        + ",\"diagnosticCode\":null}";
  }

  private static DividendActionUiV1 action() {
    return new DividendActionUiV1(
        "a", "company-a", "equity:a", 0L, 1L, 2L, 5L, 100L, DividendActionStatusUiV1.PAYABLE, true);
  }

  private static DividendClaimUiV1 claim() {
    return new DividendClaimUiV1(
        "claim-a", "a", "equity:a", 2L, DividendDirectionUiV1.RECEIVABLE, 200L, 1L);
  }

  private static DividendReceiptUiV1 receipt() {
    return new DividendReceiptUiV1(
        "claim-a", "a", DividendPaymentStatusUiV1.PARTIALLY_PAID, 0L, 100L, 100L, 100L, 5L);
  }

  private static DividendPaymentItemUiV1 item() {
    return new DividendPaymentItemUiV1(
        "claim-a", "a", "equity:a", DividendDirectionUiV1.RECEIVABLE, 200L, 100L, 100L);
  }
}
