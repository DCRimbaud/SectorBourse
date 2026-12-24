/*
 * 职责：把逐笔成交字段转发给无状态 Rust ABI82 typed 操作，并消费 FIFO 往返摘要。
 * 边界：只映射、校验生成结果和映射 DTO，不筛选、不排序、不配对、不加权价格或计算成本。
 * 失败语义：非法输入或畸形响应 fail-closed，禁止回退到 Java 往返交易算法。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.function.Function;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import org.sectorbourse.adapters.starsector.ui.framework.PriceChartTradeSummaryV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.runtime.FillPositionEffectV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbEnumPriceChartTradeSummaryProjectionEffectRequestV1;
import sxb.protocol.SxbOp082ProjectPriceChartTradeSummaryRequestV1T;
import sxb.protocol.SxbOp082ProjectPriceChartTradeSummaryResultV1T;
import sxb.protocol.SxbPriceChartTradeSummaryProjectionInputRequestV1T;
import sxb.protocol.SxbPriceChartTradeSummaryProjectionSummaryResultV1T;

/** K 线交易悬浮卡往返摘要的 Starsector Rust 端口。 */
final class StarsectorPriceChartTradeSummaryProjectionV1 {
  static final StarsectorPriceChartTradeSummaryProjectionV1 INSTANCE =
      new StarsectorPriceChartTradeSummaryProjectionV1(
          StarsectorPriceChartTradeSummaryProjectionV1::invokeTyped);

  private final Function<
          SxbOp082ProjectPriceChartTradeSummaryRequestV1T,
          SxbOp082ProjectPriceChartTradeSummaryResultV1T>
      nativeCall;

  StarsectorPriceChartTradeSummaryProjectionV1(
      Function<
              SxbOp082ProjectPriceChartTradeSummaryRequestV1T,
              SxbOp082ProjectPriceChartTradeSummaryResultV1T>
          nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  List<PriceChartTradeSummaryV1.SummaryV1> project(
      String instrumentId, List<PriceChartTradeSummaryV1.InputV1> inputs) {
    Objects.requireNonNull(inputs, "inputs");
    SxbOp082ProjectPriceChartTradeSummaryResultV1T response;
    try {
      response = nativeCall.apply(request(instrumentId, inputs));
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("price chart trade summary native call failed", failure);
    }
    return validate(response);
  }

  static SxbOp082ProjectPriceChartTradeSummaryRequestV1T request(
      String instrumentId, List<PriceChartTradeSummaryV1.InputV1> inputs) {
    Objects.requireNonNull(inputs, "inputs");
    SxbPriceChartTradeSummaryProjectionInputRequestV1T[] values =
        new SxbPriceChartTradeSummaryProjectionInputRequestV1T[inputs.size()];
    for (int index = 0; index < inputs.size(); index++) {
      PriceChartTradeSummaryV1.InputV1 input =
          Objects.requireNonNull(inputs.get(index), "tradeSummaryInput");
      SxbPriceChartTradeSummaryProjectionInputRequestV1T target =
          new SxbPriceChartTradeSummaryProjectionInputRequestV1T();
      target.setFillId(input.fillId());
      target.setInstrumentId(input.instrumentId());
      target.setSide(input.side() == OrderSide.BUY ? 0 : 1);
      target.setGameDay(input.gameDay());
      target.setTransactionTick(input.transactionTick());
      target.setQuantityUnits(input.quantityUnits());
      target.setFillPriceRaw(input.fillPriceRaw());
      OptionalLong realized = input.realizedPnlMinorUnits();
      target.setHasRealizedPnlMinorUnits(realized.isPresent());
      target.setRealizedPnlMinorUnits(realized.orElse(0L));
      target.setEffect(effect(input.effect()));
      values[index] = target;
    }
    SxbOp082ProjectPriceChartTradeSummaryRequestV1T request =
        new SxbOp082ProjectPriceChartTradeSummaryRequestV1T();
    request.setInstrumentId(instrumentId);
    request.setInputs(values);
    return request;
  }

  static List<PriceChartTradeSummaryV1.SummaryV1> validate(
      SxbOp082ProjectPriceChartTradeSummaryResultV1T response) {
    if (response == null) {
      throw new IllegalStateException("price chart trade summary typed result is null");
    }
    SxbPriceChartTradeSummaryProjectionSummaryResultV1T[] values = response.getSummaries();
    if (values == null) {
      throw new IllegalStateException("price chart trade summary list is missing");
    }
    List<PriceChartTradeSummaryV1.SummaryV1> parsed =
        new ArrayList<PriceChartTradeSummaryV1.SummaryV1>(values.length);
    for (SxbPriceChartTradeSummaryProjectionSummaryResultV1T summary : values) {
      if (summary == null) {
        throw new IllegalStateException("price chart trade summary entry is null");
      }
      String instrumentId = requireText(summary.getInstrumentId(), "instrumentId");
      String closeFillId = requireText(summary.getCloseFillId(), "closeFillId");
      String firstOpenFillId = requireText(summary.getFirstOpenFillId(), "firstOpenFillId");
      long quantityUnits = requireMinimum(summary.getQuantityUnits(), "quantityUnits", 1L);
      long openPriceRaw = requireMinimum(summary.getOpenPriceRaw(), "openPriceRaw", 1L);
      long closePriceRaw = requireMinimum(summary.getClosePriceRaw(), "closePriceRaw", 1L);
      long openDayId = requireMinimum(summary.getOpenDayId(), "openDayId", 0L);
      long openTick = requireMinimum(summary.getOpenTick(), "openTick", 0L);
      long closeDayId = requireMinimum(summary.getCloseDayId(), "closeDayId", 0L);
      long closeTick = requireMinimum(summary.getCloseTick(), "closeTick", 0L);
      OptionalLong costMinorUnits;
      if (!summary.getHasCostMinorUnits()) {
        costMinorUnits = OptionalLong.empty();
      } else if (summary.getCostMinorUnits() > 0L) {
        costMinorUnits = OptionalLong.of(summary.getCostMinorUnits());
      } else {
        throw new IllegalStateException("price chart trade summary cost is invalid");
      }
      parsed.add(
          new PriceChartTradeSummaryV1.SummaryV1(
              instrumentId,
              closeFillId,
              firstOpenFillId,
              summary.getShortPosition(),
              quantityUnits,
              openPriceRaw,
              closePriceRaw,
              openDayId,
              openTick,
              closeDayId,
              closeTick,
              summary.getRealizedPnlMinorUnits(),
              costMinorUnits));
    }
    return Collections.unmodifiableList(parsed);
  }

  private static String requireText(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw new IllegalStateException("price chart trade summary " + label + " is invalid");
    }
    return value;
  }

  private static long requireMinimum(long value, String label, long minimum) {
    if (value < minimum) {
      throw new IllegalStateException("price chart trade summary " + label + " is invalid");
    }
    return value;
  }

  private static int effect(FillPositionEffectV1 effect) {
    switch (effect) {
      case OPEN_LONG:
        return SxbEnumPriceChartTradeSummaryProjectionEffectRequestV1.OpenLong;
      case CLOSE_LONG:
        return SxbEnumPriceChartTradeSummaryProjectionEffectRequestV1.CloseLong;
      case OPEN_SHORT:
        return SxbEnumPriceChartTradeSummaryProjectionEffectRequestV1.OpenShort;
      case CLOSE_SHORT:
        return SxbEnumPriceChartTradeSummaryProjectionEffectRequestV1.CloseShort;
      case UNKNOWN:
        return SxbEnumPriceChartTradeSummaryProjectionEffectRequestV1.Unknown;
      default:
        throw new IllegalArgumentException("unsupported fill position effect");
    }
  }

  private static SxbOp082ProjectPriceChartTradeSummaryResultV1T invokeTyped(
      SxbOp082ProjectPriceChartTradeSummaryRequestV1T request) {
    ResponseEnvelopeV1T response =
        LiveRuntimeTypedInvocationV1.invoke(
            LiveOperation.PROJECT_PRICE_CHART_TRADE_SUMMARY,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "price-chart-trade-summary:"
                + Objects.toString(request.getInstrumentId(), "")
                + ":"
                + request.getInputs().length);
    LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.PROJECTED);
    return GeneratedLiveOperationBindingsV1.requireResultOp082(response);
  }
}
