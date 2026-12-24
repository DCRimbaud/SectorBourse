/*
 * 职责：验证基本面价格锚端口只转发生成 typed 请求并校验具名数值响应。
 * 边界：使用内存 typed 调用替身，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.Price;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp058ConvergeFundamentalPriceRequestV1T;
import sxb.protocol.SxbOp058ConvergeFundamentalPriceResultV1T;

class StarsectorFundamentalPriceAnchorPortV1Test {
  @Test
  void defaultPathOmitsCustomRateAndParsesGeneratedResult() {
    AtomicReference<SxbOp058ConvergeFundamentalPriceRequestV1T> request =
        new AtomicReference<SxbOp058ConvergeFundamentalPriceRequestV1T>();
    StarsectorFundamentalPriceAnchorPortV1 port =
        new StarsectorFundamentalPriceAnchorPortV1(
            source -> {
              request.set(source);
              return success(105L, 50_000L);
            });

    Price result = port.convergeTowardAnchor(Price.ofRaw(100L), Price.ofRaw(200L));

    assertEquals(105L, result.raw());
    assertEquals(100L, request.get().getObservedPriceRaw());
    assertEquals(200L, request.get().getFundamentalPriceRaw());
    assertFalse(request.get().getHasConvergencePpm());
    assertEquals(58, LiveOperation.CONVERGE_FUNDAMENTAL_PRICE);
  }

  @Test
  void customRateIsForwardedAndTypedDiagnosticMapsToIllegalArgument() {
    AtomicReference<SxbOp058ConvergeFundamentalPriceRequestV1T> request =
        new AtomicReference<SxbOp058ConvergeFundamentalPriceRequestV1T>();
    StarsectorFundamentalPriceAnchorPortV1 port =
        new StarsectorFundamentalPriceAnchorPortV1(
            source -> {
              request.set(source);
              ResponseEnvelopeV1T response =
                  GeneratedLiveOperationBindingsV1.response(
                      LiveOperation.CONVERGE_FUNDAMENTAL_PRICE,
                      LiveStatus.INVALID_INPUT,
                      null,
                      new SxbOp058ConvergeFundamentalPriceResultV1T());
              response.setDiagnosticCode("SXB-ANCHOR-CONVERGENCE");
              return response;
            });

    IllegalArgumentException failure =
        assertThrows(
            IllegalArgumentException.class,
            () -> port.converge(Price.ofRaw(100L), Price.ofRaw(200L), 0L));

    assertEquals("SXB-ANCHOR-CONVERGENCE", failure.getMessage());
    assertTrue(request.get().getHasConvergencePpm());
    assertEquals(0L, request.get().getConvergencePpm());
  }

  @Test
  void malformedOrUnknownSuccessPayloadFailsClosed() {
    StarsectorFundamentalPriceAnchorPortV1 missing =
        new StarsectorFundamentalPriceAnchorPortV1(
            source ->
                GeneratedLiveOperationBindingsV1.response(
                    LiveOperation.CONVERGE_FUNDAMENTAL_PRICE,
                    LiveStatus.CONVERGED,
                    null,
                    new SxbOp058ConvergeFundamentalPriceResultV1T()));
    assertThrows(
        IllegalStateException.class,
        () -> missing.convergeTowardAnchor(Price.ofRaw(100L), Price.ofRaw(200L)));

    StarsectorFundamentalPriceAnchorPortV1 wrongRate =
        new StarsectorFundamentalPriceAnchorPortV1(source -> success(105L, 0L));
    assertThrows(
        IllegalStateException.class,
        () -> wrongRate.convergeTowardAnchor(Price.ofRaw(100L), Price.ofRaw(200L)));
  }

  private static ResponseEnvelopeV1T success(long priceRaw, long convergencePpm) {
    SxbOp058ConvergeFundamentalPriceResultV1T result =
        new SxbOp058ConvergeFundamentalPriceResultV1T();
    result.setHasPriceRaw(true);
    result.setPriceRaw(priceRaw);
    result.setHasAppliedConvergencePpm(true);
    result.setAppliedConvergencePpm(convergencePpm);
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.CONVERGE_FUNDAMENTAL_PRICE, LiveStatus.CONVERGED, null, result);
  }
}
