/*
 * 文件职责：为离线预览与测试提供与 ABI136 及 Rust 冻结向量一致的图表投影传输夹具。
 * 边界与不变量：只存在于 tools/ui_preview；严格读取 camelCase 请求并返回闭合响应，不接触
 * 游戏对象、存档、原生库或生产运行状态。
 * 失败语义：协议解析错误返回 REQUEST，领域校验按稳定诊断码返回 INVALID_INPUT 且不带部分结果。
 * 线程与生命周期：无静态业务状态；单次调用局部构造请求和结果。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.preview;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.sectorbourse.ui.PriceChartProjectionTransportV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.OperationResultHigh;
import sxb.protocol.OperationResultHighUnion;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp136CalculatePriceChartProjectionRequestV1T;
import sxb.protocol.SxbOp136CalculatePriceChartProjectionResultV1T;
import sxb.protocol.SxbOptionalLongV1T;
import sxb.protocol.SxbOptionalPriceChartProjectionsExtremumRequestV1T;
import sxb.protocol.SxbOptionalPriceChartProjectionsMarkerCandleRequestV1T;
import sxb.protocol.SxbOptionalPriceChartProjectionsMarkerInputRequestV1T;
import sxb.protocol.SxbOptionalPriceChartProjectionsOverlayInputRequestV1T;
import sxb.protocol.SxbOptionalPriceChartProjectionsRenderCandleRequestV1T;
import sxb.protocol.SxbOptionalPriceChartProjectionsSampleRequestV1T;
import sxb.protocol.SxbPriceChartProjectionsCandleViewV1T;
import sxb.protocol.SxbPriceChartProjectionsExtremumRequestV1T;
import sxb.protocol.SxbPriceChartProjectionsKdjViewV1T;
import sxb.protocol.SxbPriceChartProjectionsMacdViewV1T;
import sxb.protocol.SxbPriceChartProjectionsMarkerCandleRequestV1T;
import sxb.protocol.SxbPriceChartProjectionsMarkerInputRequestV1T;
import sxb.protocol.SxbPriceChartProjectionsMarkerViewV1T;
import sxb.protocol.SxbPriceChartProjectionsOverlayInputRequestV1T;
import sxb.protocol.SxbPriceChartProjectionsOverlayViewV1T;
import sxb.protocol.SxbPriceChartProjectionsRenderCandleRequestV1T;
import sxb.protocol.SxbPriceChartProjectionsRequestV1KindV1;
import sxb.protocol.SxbPriceChartProjectionsResultViewV1KindV1;
import sxb.protocol.SxbPriceChartProjectionsResultViewV1T;
import sxb.protocol.SxbPriceChartProjectionsSampleRequestV1T;

/**
 * 离线预览专用 ABI136 投影夹具。
 *
 * <p>公式与 Rust owner 保持一致，但仅用于 Java2D 预览和离线测试；生产调用仍由原生桥绑定。
 */
public final class PriceChartProjectionPreviewTransportV1 {
  private static final long PRICE_SCALE = 10_000L;
  private static final long MAX_PRICE_RAW = 1_000_000_000_000L;
  private static final int MIN_VISIBLE_POINTS = 20;
  private static final int DEFAULT_VISIBLE_POINTS = 120;
  private static final double VIEW_ZOOM_STEP_RATIO = 0.10d;
  private static final double PRICE_ZOOM_STEP = 1.15d;
  private static final double PRICE_MIN_ZOOM = 0.5d;
  private static final double PRICE_MAX_ZOOM = 8.0d;
  private static final double PRICE_MAX_CENTER_OFFSET = 4.0d;
  private static final String REQUEST_DIAGNOSTIC = "SXB-PRICE-CHART-PROJECTION-REQUEST";

  private static final Set<String> PROJECTED_FIELDS =
      fields("operation", "samples", "extremes", "period", "maximumPoints");
  private static final Set<String> SAMPLE_FIELDS =
      fields("dayId", "tick", "priceRaw", "marketActivityVolumeUnits");
  private static final Set<String> EXTREMUM_FIELDS = fields("dayId", "tick", "priceRaw");
  private static final Set<String> VIEWPORT_INITIAL_FIELDS = fields("operation", "totalPoints");
  private static final Set<String> VIEWPORT_CREATE_FIELDS =
      fields("operation", "totalPoints", "preferredVisiblePoints");
  private static final Set<String> VIEWPORT_STATE_FIELDS =
      fields("operation", "totalPoints", "configuredVisiblePoints", "endExclusive");
  private static final Set<String> VIEWPORT_WITH_TOTAL_FIELDS =
      fields(
          "operation", "totalPoints", "configuredVisiblePoints", "endExclusive", "nextTotalPoints");
  private static final Set<String> VIEWPORT_PAN_FIELDS =
      fields("operation", "totalPoints", "configuredVisiblePoints", "endExclusive", "points");
  private static final Set<String> VIEWPORT_ZOOM_AT_FIELDS =
      fields(
          "operation",
          "totalPoints",
          "configuredVisiblePoints",
          "endExclusive",
          "anchorRatioBits",
          "zoomIn");
  private static final Set<String> VIEWPORT_PRESET_FIELDS =
      fields("operation", "candleEndDays", "range");
  private static final Set<String> PRICE_VIEWPORT_INITIAL_FIELDS = fields("operation");
  private static final Set<String> PRICE_VIEWPORT_APPLY_FIELDS =
      fields("operation", "zoomBits", "centerOffsetBits", "baseMinimum", "baseMaximum");
  private static final Set<String> PRICE_VIEWPORT_ZOOM_FIELDS =
      fields(
          "operation",
          "zoomBits",
          "centerOffsetBits",
          "anchorRatioBits",
          "zoomIn",
          "baseMinimum",
          "baseMaximum");
  private static final Set<String> OVERLAY_FIELDS =
      fields("operation", "instrumentId", "currentDayId", "currentTick", "inputs");
  private static final Set<String> OVERLAY_INPUT_FIELDS =
      fields("instrumentId", "kind", "priceRaw", "dayId", "tick", "sourceId");
  private static final Set<String> MARKER_FIELDS = fields("operation", "candles", "inputs");
  private static final Set<String> MARKER_CANDLE_FIELDS = fields("startDayId", "endDayId");
  private static final Set<String> MARKER_INPUT_FIELDS =
      fields("sourceDay", "pressureDeltaBps", "sourceId");
  private static final Set<String> RENDER_BUILD_FIELDS =
      fields("operation", "candles", "indicator");
  private static final Set<String> RENDER_VISIBLE_FIELDS =
      fields("operation", "candles", "startInclusive", "endExclusive", "indicator");
  private static final Set<String> RENDER_CANDLE_FIELDS = fields("low", "high", "close");

  private PriceChartProjectionPreviewTransportV1() {}

  /** 把离线夹具注入 ABI136 的进程级传输端口。 */
  public static void bind() {
    PriceChartProjectionTransportV1.bind(PriceChartProjectionPreviewTransportV1::calculate);
  }

  public static ResponseEnvelopeV1T calculate(
      SxbOp136CalculatePriceChartProjectionRequestV1T request) {
    Objects.requireNonNull(request, "request");
    return toEnvelope(calculateJson(toJson(request)));
  }

  private static String toJson(SxbOp136CalculatePriceChartProjectionRequestV1T request) {
    int tag = request.getTag();
    StringBuilder output = new StringBuilder();
    output.append("{\"operation\":");
    appendJsonString(output, operationName(tag));
    switch (tag) {
      case SxbPriceChartProjectionsRequestV1KindV1.ProjectedSeries:
        output.append(",\"samples\":");
        appendSamplesRequest(output, request);
        output.append(",\"extremes\":");
        appendExtremesRequest(output, request);
        output.append(",\"period\":");
        appendNullableString(
            output,
            request.getHasPeriod() && !request.getPeriodIsNull() ? request.getPeriod() : null);
        output.append(",\"maximumPoints\":").append(request.getMaximumPoints());
        break;
      case SxbPriceChartProjectionsRequestV1KindV1.ViewportInitial:
        output.append(",\"totalPoints\":").append(request.getTotalPoints());
        break;
      case SxbPriceChartProjectionsRequestV1KindV1.ViewportCreate:
        output
            .append(",\"totalPoints\":")
            .append(request.getTotalPoints())
            .append(",\"preferredVisiblePoints\":")
            .append(request.getPreferredVisiblePoints());
        break;
      case SxbPriceChartProjectionsRequestV1KindV1.ViewportWithTotalPoints:
        appendViewportStateRequest(output, request);
        output.append(",\"nextTotalPoints\":").append(request.getNextTotalPoints());
        break;
      case SxbPriceChartProjectionsRequestV1KindV1.ViewportPanOlder:
      case SxbPriceChartProjectionsRequestV1KindV1.ViewportPanNewer:
        appendViewportStateRequest(output, request);
        output.append(",\"points\":").append(request.getPoints());
        break;
      case SxbPriceChartProjectionsRequestV1KindV1.ViewportZoomIn:
      case SxbPriceChartProjectionsRequestV1KindV1.ViewportZoomOut:
      case SxbPriceChartProjectionsRequestV1KindV1.ViewportFollowLatest:
        appendViewportStateRequest(output, request);
        break;
      case SxbPriceChartProjectionsRequestV1KindV1.ViewportZoomAt:
        appendViewportStateRequest(output, request);
        output
            .append(",\"anchorRatioBits\":")
            .append(request.getAnchorRatioBits())
            .append(",\"zoomIn\":")
            .append(request.getZoomIn());
        break;
      case SxbPriceChartProjectionsRequestV1KindV1.ViewportReset:
        output.append(",\"totalPoints\":").append(request.getTotalPoints());
        break;
      case SxbPriceChartProjectionsRequestV1KindV1.ViewportPreset:
        output.append(",\"candleEndDays\":");
        appendOptionalLongs(
            output,
            request.getHasCandleEndDays() && !request.getCandleEndDaysIsNull()
                ? request.getCandleEndDays()
                : null);
        output.append(",\"range\":");
        appendNullableString(
            output, request.getHasRange() && !request.getRangeIsNull() ? request.getRange() : null);
        break;
      case SxbPriceChartProjectionsRequestV1KindV1.PriceViewportInitial:
        break;
      case SxbPriceChartProjectionsRequestV1KindV1.PriceViewportZoomAt:
        output
            .append(",\"zoomBits\":")
            .append(request.getZoomBits())
            .append(",\"centerOffsetBits\":")
            .append(request.getCenterOffsetBits())
            .append(",\"anchorRatioBits\":")
            .append(request.getAnchorRatioBits())
            .append(",\"zoomIn\":")
            .append(request.getZoomIn())
            .append(",\"baseMinimum\":")
            .append(request.getBaseMinimum())
            .append(",\"baseMaximum\":")
            .append(request.getBaseMaximum());
        break;
      case SxbPriceChartProjectionsRequestV1KindV1.PriceViewportApply:
        output
            .append(",\"zoomBits\":")
            .append(request.getZoomBits())
            .append(",\"centerOffsetBits\":")
            .append(request.getCenterOffsetBits())
            .append(",\"baseMinimum\":")
            .append(request.getBaseMinimum())
            .append(",\"baseMaximum\":")
            .append(request.getBaseMaximum());
        break;
      case SxbPriceChartProjectionsRequestV1KindV1.OverlayProjection:
        output.append(",\"instrumentId\":");
        appendNullableString(
            output,
            request.getHasInstrumentId() && !request.getInstrumentIdIsNull()
                ? request.getInstrumentId()
                : null);
        output
            .append(",\"currentDayId\":")
            .append(request.getCurrentDayId())
            .append(",\"currentTick\":")
            .append(request.getCurrentTick())
            .append(",\"inputs\":");
        appendOverlayInputsRequest(
            output,
            request.getHasOverlayProjectionInputs() && !request.getOverlayProjectionInputsIsNull()
                ? request.getOverlayProjectionInputs()
                : null);
        break;
      case SxbPriceChartProjectionsRequestV1KindV1.EventMarkerProjection:
        output.append(",\"candles\":");
        appendMarkerCandlesRequest(
            output,
            request.getHasEventMarkerProjectionCandles()
                    && !request.getEventMarkerProjectionCandlesIsNull()
                ? request.getEventMarkerProjectionCandles()
                : null);
        output.append(",\"inputs\":");
        appendMarkerInputsRequest(
            output,
            request.getHasEventMarkerProjectionInputs()
                    && !request.getEventMarkerProjectionInputsIsNull()
                ? request.getEventMarkerProjectionInputs()
                : null);
        break;
      case SxbPriceChartProjectionsRequestV1KindV1.RenderSeriesBuild:
        output.append(",\"candles\":");
        appendRenderCandlesRequest(
            output,
            request.getHasRenderSeriesBuildCandles() && !request.getRenderSeriesBuildCandlesIsNull()
                ? request.getRenderSeriesBuildCandles()
                : null);
        output.append(",\"indicator\":");
        appendNullableString(
            output,
            request.getHasIndicator() && !request.getIndicatorIsNull()
                ? request.getIndicator()
                : null);
        break;
      case SxbPriceChartProjectionsRequestV1KindV1.RenderSeriesBuildVisible:
        output.append(",\"candles\":");
        appendRenderCandlesRequest(
            output,
            request.getHasRenderSeriesBuildVisibleCandles()
                    && !request.getRenderSeriesBuildVisibleCandlesIsNull()
                ? request.getRenderSeriesBuildVisibleCandles()
                : null);
        output
            .append(",\"startInclusive\":")
            .append(request.getStartInclusive())
            .append(",\"endExclusive\":")
            .append(request.getEndExclusive())
            .append(",\"indicator\":");
        appendNullableString(
            output,
            request.getHasIndicator() && !request.getIndicatorIsNull()
                ? request.getIndicator()
                : null);
        break;
      default:
        throw new IllegalArgumentException("unsupported chart projection tag: " + tag);
    }
    output.append('}');
    return output.toString();
  }

  private static String operationName(int tag) {
    String name = SxbPriceChartProjectionsRequestV1KindV1.name(tag);
    StringBuilder output = new StringBuilder();
    for (int index = 0; index < name.length(); index++) {
      char current = name.charAt(index);
      if (index > 0 && Character.isUpperCase(current)) {
        output.append('_');
      }
      output.append(Character.toUpperCase(current));
    }
    return output.toString();
  }

  private static void appendViewportStateRequest(
      StringBuilder output, SxbOp136CalculatePriceChartProjectionRequestV1T request) {
    output
        .append(",\"totalPoints\":")
        .append(request.getTotalPoints())
        .append(",\"configuredVisiblePoints\":")
        .append(request.getConfiguredVisiblePoints())
        .append(",\"endExclusive\":")
        .append(request.getEndExclusive());
  }

  private static void appendSamplesRequest(
      StringBuilder output, SxbOp136CalculatePriceChartProjectionRequestV1T request) {
    if (!request.getHasSamples() || request.getSamplesIsNull()) {
      output.append("null");
      return;
    }
    SxbOptionalPriceChartProjectionsSampleRequestV1T[] samples = request.getSamples();
    if (samples == null) {
      output.append("null");
      return;
    }
    output.append('[');
    for (int index = 0; index < samples.length; index++) {
      if (index > 0) {
        output.append(',');
      }
      SxbOptionalPriceChartProjectionsSampleRequestV1T wrapper = samples[index];
      if (wrapper == null || !wrapper.getHasValue()) {
        output.append("null");
        continue;
      }
      SxbPriceChartProjectionsSampleRequestV1T sample = wrapper.getValue();
      if (sample == null) {
        throw new IllegalArgumentException("sample wrapper is missing its value");
      }
      output
          .append("{\"dayId\":")
          .append(sample.getDayId())
          .append(",\"tick\":")
          .append(sample.getTick())
          .append(",\"priceRaw\":")
          .append(sample.getPriceRaw())
          .append(",\"marketActivityVolumeUnits\":")
          .append(sample.getMarketActivityVolumeUnits())
          .append('}');
    }
    output.append(']');
  }

  private static void appendExtremesRequest(
      StringBuilder output, SxbOp136CalculatePriceChartProjectionRequestV1T request) {
    if (!request.getHasExtremes() || request.getExtremesIsNull()) {
      output.append("null");
      return;
    }
    SxbOptionalPriceChartProjectionsExtremumRequestV1T[] extremes = request.getExtremes();
    if (extremes == null) {
      output.append("null");
      return;
    }
    output.append('[');
    for (int index = 0; index < extremes.length; index++) {
      if (index > 0) {
        output.append(',');
      }
      SxbOptionalPriceChartProjectionsExtremumRequestV1T wrapper = extremes[index];
      if (wrapper == null || !wrapper.getHasValue()) {
        output.append("null");
        continue;
      }
      SxbPriceChartProjectionsExtremumRequestV1T extreme = wrapper.getValue();
      if (extreme == null) {
        throw new IllegalArgumentException("extremum wrapper is missing its value");
      }
      output
          .append("{\"dayId\":")
          .append(extreme.getDayId())
          .append(",\"tick\":")
          .append(extreme.getTick())
          .append(",\"priceRaw\":")
          .append(extreme.getPriceRaw())
          .append('}');
    }
    output.append(']');
  }

  private static void appendOptionalLongs(StringBuilder output, SxbOptionalLongV1T[] values) {
    if (values == null) {
      output.append("null");
      return;
    }
    output.append('[');
    for (int index = 0; index < values.length; index++) {
      if (index > 0) {
        output.append(',');
      }
      SxbOptionalLongV1T value = values[index];
      if (value == null || !value.getHasValue()) {
        output.append("null");
      } else {
        output.append(value.getValue());
      }
    }
    output.append(']');
  }

  private static void appendOverlayInputsRequest(
      StringBuilder output, SxbOptionalPriceChartProjectionsOverlayInputRequestV1T[] inputs) {
    if (inputs == null) {
      output.append("null");
      return;
    }
    output.append('[');
    for (int index = 0; index < inputs.length; index++) {
      if (index > 0) {
        output.append(',');
      }
      SxbOptionalPriceChartProjectionsOverlayInputRequestV1T wrapper = inputs[index];
      if (wrapper == null || !wrapper.getHasValue()) {
        output.append("null");
        continue;
      }
      SxbPriceChartProjectionsOverlayInputRequestV1T input = wrapper.getValue();
      if (input == null) {
        throw new IllegalArgumentException("overlay input wrapper is missing its value");
      }
      output.append("{\"instrumentId\":");
      appendNullableString(
          output,
          input.getHasInstrumentId() && !input.getInstrumentIdIsNull()
              ? input.getInstrumentId()
              : null);
      output.append(",\"kind\":");
      appendNullableString(
          output, input.getHasKind() && !input.getKindIsNull() ? input.getKind() : null);
      output
          .append(",\"priceRaw\":")
          .append(input.getPriceRaw())
          .append(",\"dayId\":")
          .append(input.getDayId())
          .append(",\"tick\":")
          .append(input.getTick())
          .append(",\"sourceId\":");
      appendNullableString(
          output,
          input.getHasSourceId() && !input.getSourceIdIsNull() ? input.getSourceId() : null);
      output.append('}');
    }
    output.append(']');
  }

  private static void appendMarkerCandlesRequest(
      StringBuilder output, SxbOptionalPriceChartProjectionsMarkerCandleRequestV1T[] candles) {
    if (candles == null) {
      output.append("null");
      return;
    }
    output.append('[');
    for (int index = 0; index < candles.length; index++) {
      if (index > 0) {
        output.append(',');
      }
      SxbOptionalPriceChartProjectionsMarkerCandleRequestV1T wrapper = candles[index];
      if (wrapper == null || !wrapper.getHasValue()) {
        output.append("null");
        continue;
      }
      SxbPriceChartProjectionsMarkerCandleRequestV1T candle = wrapper.getValue();
      if (candle == null) {
        throw new IllegalArgumentException("marker candle wrapper is missing its value");
      }
      output
          .append("{\"startDayId\":")
          .append(candle.getStartDayId())
          .append(",\"endDayId\":")
          .append(candle.getEndDayId())
          .append('}');
    }
    output.append(']');
  }

  private static void appendMarkerInputsRequest(
      StringBuilder output, SxbOptionalPriceChartProjectionsMarkerInputRequestV1T[] inputs) {
    if (inputs == null) {
      output.append("null");
      return;
    }
    output.append('[');
    for (int index = 0; index < inputs.length; index++) {
      if (index > 0) {
        output.append(',');
      }
      SxbOptionalPriceChartProjectionsMarkerInputRequestV1T wrapper = inputs[index];
      if (wrapper == null || !wrapper.getHasValue()) {
        output.append("null");
        continue;
      }
      SxbPriceChartProjectionsMarkerInputRequestV1T input = wrapper.getValue();
      if (input == null) {
        throw new IllegalArgumentException("marker input wrapper is missing its value");
      }
      output
          .append("{\"sourceDay\":")
          .append(input.getSourceDay())
          .append(",\"pressureDeltaBps\":")
          .append(input.getPressureDeltaBps())
          .append(",\"sourceId\":");
      appendNullableString(
          output,
          input.getHasSourceId() && !input.getSourceIdIsNull() ? input.getSourceId() : null);
      output.append('}');
    }
    output.append(']');
  }

  private static void appendRenderCandlesRequest(
      StringBuilder output, SxbOptionalPriceChartProjectionsRenderCandleRequestV1T[] candles) {
    if (candles == null) {
      output.append("null");
      return;
    }
    output.append('[');
    for (int index = 0; index < candles.length; index++) {
      if (index > 0) {
        output.append(',');
      }
      SxbOptionalPriceChartProjectionsRenderCandleRequestV1T wrapper = candles[index];
      if (wrapper == null || !wrapper.getHasValue()) {
        output.append("null");
        continue;
      }
      SxbPriceChartProjectionsRenderCandleRequestV1T candle = wrapper.getValue();
      if (candle == null) {
        throw new IllegalArgumentException("render candle wrapper is missing its value");
      }
      output
          .append("{\"low\":")
          .append(candle.getLow())
          .append(",\"high\":")
          .append(candle.getHigh())
          .append(",\"close\":")
          .append(candle.getClose())
          .append('}');
    }
    output.append(']');
  }

  private static void appendNullableString(StringBuilder output, String value) {
    if (value == null) {
      output.append("null");
    } else {
      appendJsonString(output, value);
    }
  }

  private static ResponseEnvelopeV1T toEnvelope(String responseJson) {
    Map<String, Object> root = StrictJson.parseObject(responseJson);
    ResponseEnvelopeV1T response = new ResponseEnvelopeV1T();
    response.setSchemaVersion(1L);
    response.setOperation(LiveOperation.CALCULATE_PRICE_CHART_PROJECTION);
    String status = nullableString(root.get("status"));
    if ("INVALID_INPUT".equals(status)) {
      response.setStatus(LiveStatus.INVALID_INPUT);
      response.setDiagnosticCode(nullableString(root.get("diagnosticCode")));
      return response;
    }
    if (!"CALCULATED".equals(status)) {
      throw new IllegalArgumentException("unexpected preview chart status: " + status);
    }
    response.setStatus(LiveStatus.CALCULATED);
    SxbOp136CalculatePriceChartProjectionResultV1T payload =
        new SxbOp136CalculatePriceChartProjectionResultV1T();
    payload.setOperation(nullableString(root.get("operation")));
    payload.setResult(resultView(requireMap(root.get("result"))));
    OperationResultHighUnion union = new OperationResultHighUnion();
    union.setType(OperationResultHigh.SxbOp136CalculatePriceChartProjectionResultV1);
    union.setValue(payload);
    response.setHighResult(union);
    return response;
  }

  private static SxbPriceChartProjectionsResultViewV1T resultView(Map<String, Object> result) {
    String kind = nullableString(result.get("kind"));
    if (kind == null) {
      throw new IllegalArgumentException("preview chart result kind is missing");
    }
    SxbPriceChartProjectionsResultViewV1T output = new SxbPriceChartProjectionsResultViewV1T();
    switch (kind) {
      case "PROJECTED_SERIES":
        output.setKind(SxbPriceChartProjectionsResultViewV1KindV1.ProjectedSeries);
        output.setCandles(projectedCandles(requireList(result.get("candles"))));
        return output;
      case "VIEWPORT":
        output.setKind(SxbPriceChartProjectionsResultViewV1KindV1.Viewport);
        output.setTotalPoints(requireInt(result.get("totalPoints")));
        output.setConfiguredVisiblePoints(requireInt(result.get("configuredVisiblePoints")));
        output.setVisiblePointCount(requireInt(result.get("visiblePointCount")));
        output.setStartIndex(requireInt(result.get("startIndex")));
        output.setEndExclusive(requireInt(result.get("endExclusive")));
        output.setAtLatest(requireBoolean(result.get("atLatest")));
        output.setCanPanOlder(requireBoolean(result.get("canPanOlder")));
        output.setCanPanNewer(requireBoolean(result.get("canPanNewer")));
        output.setCanZoomIn(requireBoolean(result.get("canZoomIn")));
        output.setCanZoomOut(requireBoolean(result.get("canZoomOut")));
        return output;
      case "PRICE_VIEWPORT":
        output.setKind(SxbPriceChartProjectionsResultViewV1KindV1.PriceViewport);
        output.setZoomBits(requireLong(result.get("zoomBits")));
        output.setCenterOffsetBits(requireLong(result.get("centerOffsetBits")));
        output.setAutomatic(requireBoolean(result.get("automatic")));
        return output;
      case "PRICE_RANGE":
        output.setKind(SxbPriceChartProjectionsResultViewV1KindV1.PriceRange);
        output.setMinimum(requireLong(result.get("minimum")));
        output.setMaximum(requireLong(result.get("maximum")));
        output.setSpan(requireLong(result.get("span")));
        return output;
      case "OVERLAY_PROJECTION":
        output.setKind(SxbPriceChartProjectionsResultViewV1KindV1.OverlayProjection);
        output.setOverlays(projectedOverlays(requireList(result.get("overlays"))));
        return output;
      case "EVENT_MARKERS":
        output.setKind(SxbPriceChartProjectionsResultViewV1KindV1.EventMarkers);
        output.setMarkers(projectedMarkers(requireList(result.get("markers"))));
        return output;
      case "RENDER_SERIES":
        output.setKind(SxbPriceChartProjectionsResultViewV1KindV1.RenderSeries);
        output.setCloses(numberArray(result.get("closes")));
        output.setMovingAverage5(optionalNumberArray(result.get("movingAverage5")));
        output.setMovingAverage10(optionalNumberArray(result.get("movingAverage10")));
        output.setMovingAverage20(optionalNumberArray(result.get("movingAverage20")));
        Object rawMacd = result.get("macd");
        if (rawMacd != null) {
          Map<String, Object> macd = requireMap(rawMacd);
          SxbPriceChartProjectionsMacdViewV1T view = new SxbPriceChartProjectionsMacdViewV1T();
          view.setDif(optionalNumberArray(macd.get("dif")));
          view.setDea(optionalNumberArray(macd.get("dea")));
          view.setHistogram(optionalNumberArray(macd.get("histogram")));
          output.setMacd(view);
        }
        Object rawKdj = result.get("kdj");
        if (rawKdj != null) {
          Map<String, Object> kdj = requireMap(rawKdj);
          SxbPriceChartProjectionsKdjViewV1T view = new SxbPriceChartProjectionsKdjViewV1T();
          view.setK(optionalNumberArray(kdj.get("k")));
          view.setD(optionalNumberArray(kdj.get("d")));
          view.setJ(optionalNumberArray(kdj.get("j")));
          output.setKdj(view);
        }
        output.setMinimumRaw(requireLong(result.get("minimumRaw")));
        output.setMaximumRaw(requireLong(result.get("maximumRaw")));
        output.setRenderMinimumRaw(requireLong(result.get("renderMinimumRaw")));
        output.setRenderMaximumRaw(requireLong(result.get("renderMaximumRaw")));
        output.setPriceSpanRaw(requireLong(result.get("priceSpanRaw")));
        return output;
      default:
        throw new IllegalArgumentException("unsupported preview chart result kind: " + kind);
    }
  }

  private static SxbPriceChartProjectionsCandleViewV1T[] projectedCandles(List<Object> rawCandles) {
    SxbPriceChartProjectionsCandleViewV1T[] output =
        new SxbPriceChartProjectionsCandleViewV1T[rawCandles.size()];
    for (int index = 0; index < output.length; index++) {
      Map<String, Object> candle = requireMap(rawCandles.get(index));
      SxbPriceChartProjectionsCandleViewV1T view = new SxbPriceChartProjectionsCandleViewV1T();
      view.setStartDayId(requireLong(candle.get("startDayId")));
      view.setStartTick(requireLong(candle.get("startTick")));
      view.setEndDayId(requireLong(candle.get("endDayId")));
      view.setEndTick(requireLong(candle.get("endTick")));
      view.setOpen(requireLong(candle.get("open")));
      view.setHigh(requireLong(candle.get("high")));
      view.setLow(requireLong(candle.get("low")));
      view.setClose(requireLong(candle.get("close")));
      view.setVolumeUnits(requireLong(candle.get("volumeUnits")));
      output[index] = view;
    }
    return output;
  }

  private static SxbPriceChartProjectionsOverlayViewV1T[] projectedOverlays(
      List<Object> rawOverlays) {
    SxbPriceChartProjectionsOverlayViewV1T[] output =
        new SxbPriceChartProjectionsOverlayViewV1T[rawOverlays.size()];
    for (int index = 0; index < output.length; index++) {
      Map<String, Object> overlay = requireMap(rawOverlays.get(index));
      SxbPriceChartProjectionsOverlayViewV1T view = new SxbPriceChartProjectionsOverlayViewV1T();
      view.setKind(requireString(overlay.get("kind")));
      view.setPriceRaw(requireLong(overlay.get("priceRaw")));
      view.setDayId(requireLong(overlay.get("dayId")));
      view.setTick(requireLong(overlay.get("tick")));
      view.setSourceId(requireString(overlay.get("sourceId")));
      Object age = overlay.get("ageTicks");
      if (age != null) {
        view.setHasAgeTicks(true);
        view.setAgeTicks(requireLong(age));
      }
      output[index] = view;
    }
    return output;
  }

  private static SxbPriceChartProjectionsMarkerViewV1T[] projectedMarkers(List<Object> rawMarkers) {
    SxbPriceChartProjectionsMarkerViewV1T[] output =
        new SxbPriceChartProjectionsMarkerViewV1T[rawMarkers.size()];
    for (int index = 0; index < output.length; index++) {
      Map<String, Object> marker = requireMap(rawMarkers.get(index));
      SxbPriceChartProjectionsMarkerViewV1T view = new SxbPriceChartProjectionsMarkerViewV1T();
      view.setCandleIndex(requireInt(marker.get("candleIndex")));
      view.setSourceDay(requireLong(marker.get("sourceDay")));
      view.setCount(requireInt(marker.get("count")));
      view.setNetPressureBps(requireLong(marker.get("netPressureBps")));
      view.setSourceId(requireString(marker.get("sourceId")));
      output[index] = view;
    }
    return output;
  }

  private static long[] numberArray(Object raw) {
    List<Object> values = requireList(raw);
    long[] output = new long[values.size()];
    for (int index = 0; index < output.length; index++) {
      output[index] = requireLong(values.get(index));
    }
    return output;
  }

  private static SxbOptionalLongV1T[] optionalNumberArray(Object raw) {
    List<Object> values = requireList(raw);
    SxbOptionalLongV1T[] output = new SxbOptionalLongV1T[values.size()];
    for (int index = 0; index < output.length; index++) {
      SxbOptionalLongV1T encoded = new SxbOptionalLongV1T();
      Object value = values.get(index);
      if (value != null) {
        encoded.setHasValue(true);
        encoded.setValue(requireLong(value));
      }
      output[index] = encoded;
    }
    return output;
  }

  private static String requireString(Object raw) {
    if (!(raw instanceof String)) {
      throw new IllegalArgumentException("expected string");
    }
    return (String) raw;
  }

  /** 按 ABI136 严格请求协议计算一次离线响应。 */
  public static String calculateJson(String requestJson) {
    Map<String, Object> request;
    try {
      request = StrictJson.parseObject(Objects.requireNonNull(requestJson, "requestJson"));
    } catch (RuntimeException failure) {
      return invalid(null, REQUEST_DIAGNOSTIC);
    }
    Object rawOperation = request.get("operation");
    if (!(rawOperation instanceof String)) {
      return invalid(null, REQUEST_DIAGNOSTIC);
    }
    String operation = (String) rawOperation;
    try {
      switch (operation) {
        case "PROJECTED_SERIES":
          return handleProjectedSeries(request);
        case "VIEWPORT_INITIAL":
          requireExactFields(request, VIEWPORT_INITIAL_FIELDS);
          return viewportOutcome(
              operation, viewportInitial(requireInt(request.get("totalPoints"))));
        case "VIEWPORT_CREATE":
          requireExactFields(request, VIEWPORT_CREATE_FIELDS);
          return viewportOutcome(
              operation,
              viewportCreate(
                  requireInt(request.get("totalPoints")),
                  requireInt(request.get("preferredVisiblePoints"))));
        case "VIEWPORT_WITH_TOTAL_POINTS":
          requireExactFields(request, VIEWPORT_WITH_TOTAL_FIELDS);
          return viewportOutcome(
              operation,
              viewportWithTotalPoints(
                  requireInt(request.get("totalPoints")),
                  requireInt(request.get("configuredVisiblePoints")),
                  requireInt(request.get("endExclusive")),
                  requireInt(request.get("nextTotalPoints"))));
        case "VIEWPORT_PAN_OLDER":
          requireExactFields(request, VIEWPORT_PAN_FIELDS);
          return viewportOutcome(
              operation,
              viewportPanOlder(
                  requireInt(request.get("totalPoints")),
                  requireInt(request.get("configuredVisiblePoints")),
                  requireInt(request.get("endExclusive")),
                  requireInt(request.get("points"))));
        case "VIEWPORT_PAN_NEWER":
          requireExactFields(request, VIEWPORT_PAN_FIELDS);
          return viewportOutcome(
              operation,
              viewportPanNewer(
                  requireInt(request.get("totalPoints")),
                  requireInt(request.get("configuredVisiblePoints")),
                  requireInt(request.get("endExclusive")),
                  requireInt(request.get("points"))));
        case "VIEWPORT_ZOOM_IN":
          requireExactFields(request, VIEWPORT_STATE_FIELDS);
          return viewportOutcome(
              operation,
              viewportZoomAt(
                  requireInt(request.get("totalPoints")),
                  requireInt(request.get("configuredVisiblePoints")),
                  requireInt(request.get("endExclusive")),
                  0.5f,
                  true));
        case "VIEWPORT_ZOOM_OUT":
          requireExactFields(request, VIEWPORT_STATE_FIELDS);
          return viewportOutcome(
              operation,
              viewportZoomAt(
                  requireInt(request.get("totalPoints")),
                  requireInt(request.get("configuredVisiblePoints")),
                  requireInt(request.get("endExclusive")),
                  0.5f,
                  false));
        case "VIEWPORT_ZOOM_AT":
          requireExactFields(request, VIEWPORT_ZOOM_AT_FIELDS);
          return viewportOutcome(
              operation,
              viewportZoomAt(
                  requireInt(request.get("totalPoints")),
                  requireInt(request.get("configuredVisiblePoints")),
                  requireInt(request.get("endExclusive")),
                  Float.intBitsToFloat(requireInt(request.get("anchorRatioBits"))),
                  requireBoolean(request.get("zoomIn"))));
        case "VIEWPORT_FOLLOW_LATEST":
          requireExactFields(request, VIEWPORT_STATE_FIELDS);
          return viewportOutcome(
              operation,
              viewportFollowLatest(
                  requireInt(request.get("totalPoints")),
                  requireInt(request.get("configuredVisiblePoints")),
                  requireInt(request.get("endExclusive"))));
        case "VIEWPORT_RESET":
          requireExactFields(request, VIEWPORT_INITIAL_FIELDS);
          return viewportOutcome(operation, viewportReset(requireInt(request.get("totalPoints"))));
        case "VIEWPORT_PRESET":
          return handleViewportPreset(request);
        case "PRICE_VIEWPORT_INITIAL":
          requireExactFields(request, PRICE_VIEWPORT_INITIAL_FIELDS);
          return success(operation, priceViewportJson(priceViewportInitial()));
        case "PRICE_VIEWPORT_ZOOM_AT":
          return handlePriceViewportZoom(request);
        case "PRICE_VIEWPORT_APPLY":
          return handlePriceViewportApply(request);
        case "OVERLAY_PROJECTION":
          return handleOverlayProjection(request);
        case "EVENT_MARKER_PROJECTION":
          return handleEventMarkers(request);
        case "RENDER_SERIES_BUILD":
          return handleRenderSeriesBuild(request, false);
        case "RENDER_SERIES_BUILD_VISIBLE":
          return handleRenderSeriesBuild(request, true);
        default:
          return invalid(null, REQUEST_DIAGNOSTIC);
      }
    } catch (InvalidRequest failure) {
      return invalid(null, REQUEST_DIAGNOSTIC);
    }
  }

  private static String handleProjectedSeries(Map<String, Object> request) {
    String operation = "PROJECTED_SERIES";
    requireExactFields(request, PROJECTED_FIELDS);
    List<Sample> samples = nullableSamples(request.get("samples"));
    List<Extremum> extremes = nullableExtremes(request.get("extremes"));
    String periodName = nullableString(request.get("period"));
    int maximumPoints = requireInt(request.get("maximumPoints"));
    if (samples == null) {
      return invalid(operation, "SXB-PRICE-CHART-PROJECTION-SAMPLES-NULL");
    }
    if (extremes == null) {
      return invalid(operation, "SXB-PRICE-CHART-PROJECTION-EXTREMES-NULL");
    }
    if (periodName == null) {
      return invalid(operation, "SXB-PRICE-CHART-PROJECTION-PERIOD-NULL");
    }
    Period period = Period.fromName(periodName);
    if (period == null) {
      return invalid(operation, REQUEST_DIAGNOSTIC);
    }
    try {
      List<Candle> candles = projectSeries(samples, extremes, period, maximumPoints);
      return success(operation, projectedSeriesJson(candles));
    } catch (DomainFailure failure) {
      return invalid(operation, failure.diagnostic);
    }
  }

  private static String handleViewportPreset(Map<String, Object> request) {
    String operation = "VIEWPORT_PRESET";
    requireExactFields(request, VIEWPORT_PRESET_FIELDS);
    List<Long> candleEndDays = nullableLongList(request.get("candleEndDays"));
    String rangeName = nullableString(request.get("range"));
    if (candleEndDays == null) {
      return invalid(operation, "SXB-PRICE-CHART-PROJECTION-PRESET-CANDLES-NULL");
    }
    if (rangeName == null) {
      return invalid(operation, "SXB-PRICE-CHART-PROJECTION-PRESET-RANGE-NULL");
    }
    ViewportRange range = ViewportRange.fromName(rangeName);
    if (range == null) {
      return invalid(operation, REQUEST_DIAGNOSTIC);
    }
    return viewportOutcome(operation, viewportPreset(candleEndDays, range));
  }

  private static String handlePriceViewportZoom(Map<String, Object> request) {
    String operation = "PRICE_VIEWPORT_ZOOM_AT";
    requireExactFields(request, PRICE_VIEWPORT_ZOOM_FIELDS);
    PriceViewportState state =
        priceViewportFromBits(
            requireLong(request.get("zoomBits")), requireLong(request.get("centerOffsetBits")));
    float anchor = Float.intBitsToFloat(requireInt(request.get("anchorRatioBits")));
    boolean zoomIn = requireBoolean(request.get("zoomIn"));
    long baseMinimum = requireLong(request.get("baseMinimum"));
    long baseMaximum = requireLong(request.get("baseMaximum"));
    PriceViewportState next = priceViewportZoomAt(state, anchor, zoomIn, baseMinimum, baseMaximum);
    return success(operation, priceViewportJson(next));
  }

  private static String handlePriceViewportApply(Map<String, Object> request) {
    String operation = "PRICE_VIEWPORT_APPLY";
    requireExactFields(request, PRICE_VIEWPORT_APPLY_FIELDS);
    PriceViewportState state =
        priceViewportFromBits(
            requireLong(request.get("zoomBits")), requireLong(request.get("centerOffsetBits")));
    long baseMinimum = requireLong(request.get("baseMinimum"));
    long baseMaximum = requireLong(request.get("baseMaximum"));
    PriceRange range = priceViewportApply(state, baseMinimum, baseMaximum);
    return success(operation, priceRangeJson(range));
  }

  private static String handleOverlayProjection(Map<String, Object> request) {
    String operation = "OVERLAY_PROJECTION";
    requireExactFields(request, OVERLAY_FIELDS);
    String instrument = nullableString(request.get("instrumentId"));
    long currentDay = requireLong(request.get("currentDayId"));
    long currentTick = requireLong(request.get("currentTick"));
    List<OverlayInput> inputs = nullableOverlayInputs(request.get("inputs"));
    List<OverlayInput> normalized = null;
    if (inputs != null) {
      normalized = new ArrayList<OverlayInput>(inputs.size());
      for (OverlayInput input : inputs) {
        if (input == null) {
          normalized.add(null);
          continue;
        }
        OverlayKind kind = null;
        if (input.kind != null) {
          kind = OverlayKind.fromName(input.kind);
          if (kind == null) {
            return invalid(operation, REQUEST_DIAGNOSTIC);
          }
        }
        normalized.add(
            new OverlayInput(
                input.instrumentId,
                kind == null ? null : kind.name,
                input.priceRaw,
                input.dayId,
                input.tick,
                input.sourceId));
      }
    }
    try {
      List<Overlay> overlays = projectOverlays(instrument, currentDay, currentTick, normalized);
      return success(operation, overlaysJson(overlays));
    } catch (DomainFailure failure) {
      return invalid(operation, failure.diagnostic);
    }
  }

  private static String handleEventMarkers(Map<String, Object> request) {
    String operation = "EVENT_MARKER_PROJECTION";
    requireExactFields(request, MARKER_FIELDS);
    List<MarkerCandle> candles = nullableMarkerCandles(request.get("candles"));
    List<MarkerInput> inputs = nullableMarkerInputs(request.get("inputs"));
    try {
      List<Marker> markers = projectMarkers(candles, inputs);
      return success(operation, markersJson(markers));
    } catch (DomainFailure failure) {
      return invalid(operation, failure.diagnostic);
    }
  }

  private static String handleRenderSeriesBuild(Map<String, Object> request, boolean visible) {
    String operation = visible ? "RENDER_SERIES_BUILD_VISIBLE" : "RENDER_SERIES_BUILD";
    if (visible) {
      requireExactFields(request, RENDER_VISIBLE_FIELDS);
    } else {
      requireExactFields(request, RENDER_BUILD_FIELDS);
    }
    List<RenderCandle> candles = nullableRenderCandles(request.get("candles"));
    int startInclusive = visible ? requireInt(request.get("startInclusive")) : 0;
    int endExclusive = visible ? requireInt(request.get("endExclusive")) : 0;
    String indicatorName = nullableString(request.get("indicator"));
    Indicator indicator = null;
    if (indicatorName != null) {
      indicator = Indicator.fromName(indicatorName);
      if (indicator == null) {
        return invalid(operation, REQUEST_DIAGNOSTIC);
      }
    }
    try {
      RenderSeries series =
          visible
              ? buildVisibleRenderSeries(candles, startInclusive, endExclusive, indicator)
              : buildRenderSeries(candles, indicator);
      return success(operation, renderSeriesJson(series));
    } catch (DomainFailure failure) {
      return invalid(operation, failure.diagnostic);
    }
  }

  private static Outcome<Viewport> viewportInitial(int totalPoints) {
    return viewportCreate(totalPoints, DEFAULT_VISIBLE_POINTS);
  }

  private static Outcome<Viewport> viewportCreate(int totalPoints, int preferredVisiblePoints) {
    if (totalPoints < 0) {
      return Outcome.error("SXB-PRICE-CHART-PROJECTION-VIEWPORT-TOTAL");
    }
    if (preferredVisiblePoints <= 0) {
      return Outcome.error("SXB-PRICE-CHART-PROJECTION-VIEWPORT-PREFERRED");
    }
    int visible = Math.max(MIN_VISIBLE_POINTS, preferredVisiblePoints);
    return Outcome.ok(canonicalViewport(totalPoints, visible, totalPoints));
  }

  private static Outcome<Viewport> viewportWithTotalPoints(
      int totalPoints, int configuredVisiblePoints, int endExclusive, int nextTotalPoints) {
    if (nextTotalPoints < 0) {
      return Outcome.error("SXB-PRICE-CHART-PROJECTION-VIEWPORT-NEXT-TOTAL");
    }
    ViewportCore core = validateViewportCore(totalPoints, configuredVisiblePoints, endExclusive);
    if (core == null) {
      return Outcome.error("SXB-PRICE-CHART-PROJECTION-VIEWPORT-STATE");
    }
    if (nextTotalPoints == totalPoints) {
      return Outcome.ok(canonicalViewport(totalPoints, configuredVisiblePoints, endExclusive));
    }
    int nextEnd = core.followsLatest() ? nextTotalPoints : Math.min(endExclusive, nextTotalPoints);
    nextEnd = Math.max(nextEnd, Math.min(configuredVisiblePoints, nextTotalPoints));
    return Outcome.ok(canonicalViewport(nextTotalPoints, configuredVisiblePoints, nextEnd));
  }

  private static Outcome<Viewport> viewportPanOlder(
      int totalPoints, int configuredVisiblePoints, int endExclusive, int points) {
    ViewportCore core = validateViewportCore(totalPoints, configuredVisiblePoints, endExclusive);
    if (core == null) {
      return Outcome.error("SXB-PRICE-CHART-PROJECTION-VIEWPORT-STATE");
    }
    if (points <= 0 || core.startIndex() <= 0) {
      return Outcome.ok(core.intoView());
    }
    long nextEnd = Math.max((long) endExclusive - (long) points, (long) core.visibleCount());
    int end = nextEnd > Integer.MAX_VALUE ? totalPoints : (int) nextEnd;
    return Outcome.ok(canonicalViewport(totalPoints, configuredVisiblePoints, end));
  }

  private static Outcome<Viewport> viewportPanNewer(
      int totalPoints, int configuredVisiblePoints, int endExclusive, int points) {
    ViewportCore core = validateViewportCore(totalPoints, configuredVisiblePoints, endExclusive);
    if (core == null) {
      return Outcome.error("SXB-PRICE-CHART-PROJECTION-VIEWPORT-STATE");
    }
    if (points <= 0 || endExclusive >= totalPoints) {
      return Outcome.ok(core.intoView());
    }
    long nextEnd = Math.min((long) endExclusive + (long) points, (long) totalPoints);
    return Outcome.ok(canonicalViewport(totalPoints, configuredVisiblePoints, (int) nextEnd));
  }

  private static Outcome<Viewport> viewportZoomAt(
      int totalPoints,
      int configuredVisiblePoints,
      int endExclusive,
      float anchorRatio,
      boolean zoomIn) {
    if (!Float.isFinite(anchorRatio)) {
      return Outcome.error("SXB-PRICE-CHART-PROJECTION-VIEWPORT-ANCHOR");
    }
    ViewportCore core = validateViewportCore(totalPoints, configuredVisiblePoints, endExclusive);
    if (core == null) {
      return Outcome.error("SXB-PRICE-CHART-PROJECTION-VIEWPORT-STATE");
    }
    float anchor = Math.max(0.0f, Math.min(1.0f, anchorRatio));
    int currentVisible = core.visibleCount();
    long roundedStep = Math.round((double) currentVisible * VIEW_ZOOM_STEP_RATIO);
    int step = (int) Math.max(1L, Math.min((long) Integer.MAX_VALUE, roundedStep));
    int nextVisible =
        zoomIn
            ? Math.max(MIN_VISIBLE_POINTS, currentVisible - step)
            : Math.min(totalPoints, currentVisible + step);
    return Outcome.ok(withVisiblePoints(core, nextVisible, anchor));
  }

  private static Outcome<Viewport> viewportFollowLatest(
      int totalPoints, int configuredVisiblePoints, int endExclusive) {
    ViewportCore core = validateViewportCore(totalPoints, configuredVisiblePoints, endExclusive);
    if (core == null) {
      return Outcome.error("SXB-PRICE-CHART-PROJECTION-VIEWPORT-STATE");
    }
    if (endExclusive == totalPoints) {
      return Outcome.ok(core.intoView());
    }
    return Outcome.ok(canonicalViewport(totalPoints, configuredVisiblePoints, totalPoints));
  }

  private static Outcome<Viewport> viewportReset(int totalPoints) {
    return viewportCreate(totalPoints, DEFAULT_VISIBLE_POINTS);
  }

  private static Outcome<Viewport> viewportPreset(List<Long> candleEndDays, ViewportRange range) {
    int total = candleEndDays.size();
    if (total == 0) {
      return viewportInitial(0);
    }
    if (range == ViewportRange.ALL) {
      return viewportCreate(total, total);
    }
    Long latestDay = candleEndDays.get(total - 1);
    if (latestDay == null) {
      return Outcome.error("SXB-PRICE-CHART-PROJECTION-PRESET-CANDLE");
    }
    if (latestDay.longValue() < 0L) {
      return Outcome.error("SXB-PRICE-CHART-PROJECTION-PRESET-DAY");
    }
    long cutoff = Math.max(0L, latestDay.longValue() - range.days + 1L);
    int start = 0;
    while (start < total) {
      Long endDay = candleEndDays.get(start);
      if (endDay == null) {
        return Outcome.error("SXB-PRICE-CHART-PROJECTION-PRESET-CANDLE");
      }
      if (endDay.longValue() >= cutoff) {
        break;
      }
      start++;
    }
    int visible = Math.max(1, total - start);
    return viewportCreate(total, visible);
  }

  private static ViewportCore validateViewportCore(
      int totalPoints, int configuredVisiblePoints, int endExclusive) {
    if (totalPoints < 0
        || configuredVisiblePoints < 0
        || endExclusive < 0
        || endExclusive > totalPoints) {
      return null;
    }
    int visible = Math.min(configuredVisiblePoints, totalPoints);
    if (endExclusive < visible) {
      return null;
    }
    return new ViewportCore(totalPoints, configuredVisiblePoints, endExclusive, visible);
  }

  private static Viewport canonicalViewport(
      int totalPoints, int configuredVisiblePoints, int endExclusive) {
    int visible = Math.min(configuredVisiblePoints, totalPoints);
    int start = Math.max(0, endExclusive - visible);
    return new Viewport(
        totalPoints,
        configuredVisiblePoints,
        visible,
        start,
        endExclusive,
        endExclusive == totalPoints,
        start > 0,
        endExclusive < totalPoints,
        visible > MIN_VISIBLE_POINTS,
        visible < totalPoints);
  }

  private static Viewport withVisiblePoints(ViewportCore core, int requested, float anchor) {
    int clamped = clampVisible(core.totalPoints, requested);
    if (clamped == core.configuredVisiblePoints) {
      return core.intoView();
    }
    float currentStart = (float) core.startIndex();
    float currentSpan = (float) Math.max(0, core.visibleCount() - 1);
    float anchorIndex = currentStart + currentSpan * anchor;
    float nextSpan = (float) Math.max(0, clamped - 1);
    int rounded = Math.round(anchorIndex - nextSpan * anchor);
    int maxStart = core.totalPoints - clamped;
    int nextStart = Math.max(0, Math.min(maxStart, rounded));
    int nextEnd = nextStart + clamped;
    if (core.followsLatest() && anchor >= 0.95f) {
      nextEnd = core.totalPoints;
    }
    return canonicalViewport(core.totalPoints, clamped, nextEnd);
  }

  private static int clampVisible(int totalPoints, int requested) {
    if (totalPoints == 0) {
      return 0;
    }
    int minimum = Math.min(MIN_VISIBLE_POINTS, totalPoints);
    return Math.max(minimum, Math.min(totalPoints, requested));
  }

  private static PriceViewportState priceViewportInitial() {
    return new PriceViewportState(1.0d, 0.0d);
  }

  private static PriceViewportState priceViewportFromBits(long zoomBits, long centerOffsetBits) {
    return new PriceViewportState(
        Double.longBitsToDouble(zoomBits), Double.longBitsToDouble(centerOffsetBits));
  }

  private static PriceViewportState priceViewportZoomAt(
      PriceViewportState viewport,
      float anchorRatio,
      boolean zoomIn,
      long baseMinimum,
      long baseMaximum) {
    Range base = normalizeRange(baseMinimum, baseMaximum);
    PriceRange current = priceViewportApply(viewport, base.minimum, base.maximum);
    float anchor = Math.max(0.0f, Math.min(1.0f, anchorRatio));
    double nextZoom =
        zoomIn
            ? Math.min(PRICE_MAX_ZOOM, viewport.zoom * PRICE_ZOOM_STEP)
            : Math.max(PRICE_MIN_ZOOM, viewport.zoom / PRICE_ZOOM_STEP);
    if (Math.abs(nextZoom - viewport.zoom) < 1.0e-9d) {
      return viewport;
    }
    double anchorDouble = (double) anchor;
    double anchorPrice = (double) current.minimum + (double) current.span * anchorDouble;
    double nextSpan = (double) base.span / nextZoom;
    double nextCenter = anchorPrice + (0.5d - anchorDouble) * nextSpan;
    double baseCenter = (double) base.minimum + (double) base.span * 0.5d;
    return new PriceViewportState(nextZoom, (nextCenter - baseCenter) / (double) base.span);
  }

  private static PriceRange priceViewportApply(
      PriceViewportState viewport, long baseMinimum, long baseMaximum) {
    Range base = normalizeRange(baseMinimum, baseMaximum);
    double targetSpan = (double) base.span / viewport.zoom;
    double baseCenter = (double) base.minimum + (double) base.span * 0.5d;
    double center = baseCenter + viewport.centerOffsetRatio * (double) base.span;
    double requestedMinimum = center - targetSpan * 0.5d;
    double requestedMaximum = requestedMinimum + targetSpan;
    long minimum = Math.max(1L, Math.min(MAX_PRICE_RAW - 1L, Math.round(requestedMinimum)));
    long maximum = Math.max(minimum + 1L, Math.min(MAX_PRICE_RAW, Math.round(requestedMaximum)));
    if (maximum - minimum < 1L) {
      maximum = Math.min(MAX_PRICE_RAW, minimum + 1L);
      minimum = Math.max(1L, maximum - 1L);
    }
    return new PriceRange(minimum, maximum, maximum - minimum);
  }

  private static Range normalizeRange(long minimum, long maximum) {
    long checkedMinimum = Math.max(1L, Math.min(MAX_PRICE_RAW - 1L, minimum));
    long checkedMaximum = Math.max(checkedMinimum + 1L, Math.min(MAX_PRICE_RAW, maximum));
    return new Range(checkedMinimum, checkedMaximum, checkedMaximum - checkedMinimum);
  }

  private static List<Candle> projectSeries(
      List<Sample> maybeSamples, List<Extremum> maybeExtremes, Period period, int maximumPoints) {
    if (maximumPoints <= 0) {
      throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-MAXIMUM-POINTS");
    }
    if (maybeSamples.isEmpty()) {
      return Collections.emptyList();
    }
    Map<Long, long[]> extremeRanges = new HashMap<Long, long[]>();
    for (Extremum extreme : maybeExtremes) {
      if (extreme == null) {
        throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-EXTREMUM-NULL");
      }
      if (extreme.dayId < 0L || extreme.tick < 0L || extreme.priceRaw <= 0L) {
        throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-EXTREMUM");
      }
      long bucket = periodBucket(extreme.dayId, extreme.tick, period);
      long[] range = extremeRanges.get(Long.valueOf(bucket));
      if (range == null) {
        extremeRanges.put(Long.valueOf(bucket), new long[] {extreme.priceRaw, extreme.priceRaw});
      } else {
        range[0] = Math.max(range[0], extreme.priceRaw);
        range[1] = Math.min(range[1], extreme.priceRaw);
      }
    }

    List<Candle> result = new ArrayList<Candle>();
    Sample first = null;
    Sample previous = null;
    long previousBucket = Long.MIN_VALUE;
    long open = 0L;
    long high = 0L;
    long low = 0L;
    long close = 0L;
    long volume = 0L;
    for (Sample sample : maybeSamples) {
      if (sample == null) {
        throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-SAMPLE-NULL");
      }
      if (sample.dayId < 0L || sample.tick < 0L || sample.priceRaw <= 0L) {
        throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-SAMPLE");
      }
      if (sample.volumeUnits < 0L) {
        throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-VOLUME");
      }
      if (previous != null
          && (sample.dayId < previous.dayId
              || sample.dayId == previous.dayId && sample.tick < previous.tick)) {
        throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-ORDER");
      }
      long bucket = periodBucket(sample.dayId, sample.tick, period);
      if (first == null || bucket != previousBucket) {
        if (first != null) {
          long[] bounded = applyExtremes(extremeRanges, previousBucket, high, low);
          result.add(
              new Candle(
                  first.dayId,
                  first.tick,
                  previous.dayId,
                  previous.tick,
                  open,
                  bounded[0],
                  bounded[1],
                  close,
                  volume));
        }
        first = sample;
        open = previous == null ? sample.priceRaw : previous.priceRaw;
        high = Math.max(open, sample.priceRaw);
        low = Math.min(open, sample.priceRaw);
        previousBucket = bucket;
        volume = sample.volumeUnits;
      } else {
        volume = saturatingAdd(volume, sample.volumeUnits);
      }
      high = Math.max(high, sample.priceRaw);
      low = Math.min(low, sample.priceRaw);
      close = sample.priceRaw;
      previous = sample;
    }
    long[] bounded = applyExtremes(extremeRanges, previousBucket, high, low);
    result.add(
        new Candle(
            first.dayId,
            first.tick,
            previous.dayId,
            previous.tick,
            open,
            bounded[0],
            bounded[1],
            close,
            volume));
    int from = Math.max(0, result.size() - maximumPoints);
    return new ArrayList<Candle>(result.subList(from, result.size()));
  }

  private static long periodBucket(long dayId, long tick, Period period) {
    switch (period) {
      case TICK:
        return dayId * 4_096L + tick;
      case FIVE_DAY:
        return Math.floorDiv(dayId, 5L);
      case DAY:
        return dayId;
      case WEEK:
        return Math.floorDiv(dayId, 7L);
      case MONTH:
        return Math.floorDiv(dayId, 30L);
      case QUARTER:
        return Math.floorDiv(dayId, 90L);
      case HALF_YEAR:
        return Math.floorDiv(dayId, 180L);
      case YEAR:
        return Math.floorDiv(dayId, 360L);
      default:
        throw new AssertionError("unexpected period");
    }
  }

  private static long[] applyExtremes(Map<Long, long[]> ranges, long bucket, long high, long low) {
    long[] range = ranges.get(Long.valueOf(bucket));
    if (range == null) {
      return new long[] {high, low};
    }
    return new long[] {Math.max(high, range[0]), Math.min(low, range[1])};
  }

  private static List<Overlay> projectOverlays(
      String rawInstrument, long currentDayId, long currentTick, List<OverlayInput> inputs) {
    if (rawInstrument == null) {
      throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-OVERLAY-INSTRUMENT-NULL");
    }
    if (rawInstrument.trim().isEmpty()) {
      throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-OVERLAY-INSTRUMENT");
    }
    if (inputs == null) {
      throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-OVERLAY-INPUTS-NULL");
    }
    if (currentDayId < 0L || currentTick < 0L) {
      throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-OVERLAY-TIME");
    }
    List<Overlay> result = new ArrayList<Overlay>();
    for (OverlayInput input : inputs) {
      if (input == null) {
        throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-OVERLAY-INPUT-NULL");
      }
      if (input.instrumentId == null) {
        throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-OVERLAY-INPUT-INSTRUMENT-NULL");
      }
      String inputInstrument = input.instrumentId.trim();
      if (inputInstrument.isEmpty()) {
        throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-OVERLAY-INPUT-INSTRUMENT");
      }
      if (input.kind == null) {
        throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-OVERLAY-KIND-NULL");
      }
      OverlayKind kind = OverlayKind.fromName(input.kind);
      if (kind == null) {
        throw new DomainFailure(REQUEST_DIAGNOSTIC);
      }
      if (input.priceRaw <= 0L) {
        throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-OVERLAY-PRICE");
      }
      if (input.dayId < -1L || input.tick < -1L) {
        throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-OVERLAY-INPUT-TIME");
      }
      if (kind.marker) {
        if (input.dayId < 0L || input.tick < 0L) {
          throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-OVERLAY-MARKER-TIME");
        }
      } else if (input.dayId != -1L || input.tick != -1L) {
        throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-OVERLAY-LINE-TIME");
      }
      if (input.sourceId == null) {
        throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-OVERLAY-SOURCE-NULL");
      }
      String sourceId = input.sourceId.trim();
      if (sourceId.isEmpty()) {
        throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-OVERLAY-SOURCE");
      }
      if (!rawInstrument.equals(inputInstrument)) {
        continue;
      }
      if (kind.marker
          && (input.dayId > currentDayId
              || input.dayId == currentDayId && input.tick > currentTick)) {
        continue;
      }
      Long ageTicks = kind.marker ? Long.valueOf(currentTick - input.tick) : null;
      result.add(new Overlay(kind, input.priceRaw, input.dayId, input.tick, sourceId, ageTicks));
    }
    Collections.sort(
        result,
        new Comparator<Overlay>() {
          @Override
          public int compare(Overlay left, Overlay right) {
            int kind = Integer.compare(left.kind.ordinal, right.kind.ordinal);
            if (kind != 0) {
              return kind;
            }
            long leftDay = left.kind.marker ? left.dayId : Long.MAX_VALUE;
            long rightDay = right.kind.marker ? right.dayId : Long.MAX_VALUE;
            int day = Long.compare(leftDay, rightDay);
            if (day != 0) {
              return day;
            }
            long leftTick = left.kind.marker ? left.tick : Long.MAX_VALUE;
            long rightTick = right.kind.marker ? right.tick : Long.MAX_VALUE;
            int tick = Long.compare(leftTick, rightTick);
            if (tick != 0) {
              return tick;
            }
            int price = Long.compare(left.priceRaw, right.priceRaw);
            if (price != 0) {
              return price;
            }
            return left.sourceId.compareTo(right.sourceId);
          }
        });
    return result;
  }

  private static List<Marker> projectMarkers(List<MarkerCandle> candles, List<MarkerInput> inputs) {
    if (candles == null) {
      throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-MARKER-CANDLES-NULL");
    }
    if (inputs == null) {
      throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-MARKER-INPUTS-NULL");
    }
    if (candles.isEmpty() || inputs.isEmpty()) {
      return Collections.emptyList();
    }
    MarkerAccumulator[] accumulators = new MarkerAccumulator[candles.size()];
    for (MarkerInput input : inputs) {
      if (input == null) {
        throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-MARKER-INPUT-NULL");
      }
      if (input.sourceDay < 0L) {
        throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-MARKER-DAY");
      }
      if (input.sourceId == null) {
        throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-MARKER-SOURCE-NULL");
      }
      String sourceId = input.sourceId.trim();
      if (sourceId.isEmpty()) {
        throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-MARKER-SOURCE");
      }
      int matched = -1;
      for (int index = 0; index < candles.size(); index++) {
        MarkerCandle candle = candles.get(index);
        if (candle == null) {
          throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-MARKER-CANDLE");
        }
        if (input.sourceDay >= candle.startDayId && input.sourceDay <= candle.endDayId) {
          matched = index;
          break;
        }
      }
      if (matched < 0) {
        continue;
      }
      MarkerAccumulator accumulator = accumulators[matched];
      if (accumulator == null) {
        accumulator = new MarkerAccumulator(input.sourceDay, sourceId);
        accumulators[matched] = accumulator;
      }
      accumulator.count =
          accumulator.count == Integer.MAX_VALUE ? accumulator.count : accumulator.count + 1;
      accumulator.netPressureBps =
          saturatingAdd(accumulator.netPressureBps, input.pressureDeltaBps);
    }
    List<Marker> result = new ArrayList<Marker>();
    for (int index = 0; index < accumulators.length; index++) {
      MarkerAccumulator accumulator = accumulators[index];
      if (accumulator != null) {
        result.add(
            new Marker(
                index,
                accumulator.sourceDay,
                accumulator.count,
                accumulator.netPressureBps,
                accumulator.sourceId));
      }
    }
    return result;
  }

  private static RenderSeries buildRenderSeries(List<RenderCandle> candles, Indicator indicator) {
    if (candles == null) {
      throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-RENDER-CANDLES-NULL");
    }
    if (indicator == null) {
      throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-RENDER-INDICATOR-NULL");
    }
    if (candles.isEmpty()) {
      throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-RENDER-CANDLES-EMPTY");
    }
    return buildValidatedRenderSeries(candles, indicator);
  }

  private static RenderSeries buildVisibleRenderSeries(
      List<RenderCandle> candles, int startInclusive, int endExclusive, Indicator indicator) {
    if (candles == null) {
      throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-RENDER-CANDLES-NULL");
    }
    if (candles.isEmpty()
        || startInclusive < 0
        || endExclusive > candles.size()
        || startInclusive >= endExclusive) {
      throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-RENDER-VISIBLE");
    }
    if (indicator == null) {
      throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-RENDER-INDICATOR-NULL");
    }
    RenderSeries full = buildValidatedRenderSeries(candles, indicator);
    if (startInclusive == 0 && endExclusive == candles.size()) {
      return full;
    }
    List<RenderCandle> visible = candles.subList(startInclusive, endExclusive);
    List<Long> closes = new ArrayList<Long>(visible.size());
    RenderCandle first = visible.get(0);
    if (first == null) {
      throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-RENDER-CANDLE-NULL");
    }
    long minimum = first.low;
    long maximum = first.high;
    for (RenderCandle candle : visible) {
      if (candle == null) {
        throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-RENDER-CANDLE-NULL");
      }
      closes.add(Long.valueOf(candle.close));
      minimum = Math.min(minimum, candle.low);
      maximum = Math.max(maximum, candle.high);
    }
    List<Long> ma5 = slice(full.movingAverage5, startInclusive, endExclusive);
    List<Long> ma10 = slice(full.movingAverage10, startInclusive, endExclusive);
    List<Long> ma20 = slice(full.movingAverage20, startInclusive, endExclusive);
    minimum = extendMinimum(minimum, ma5, ma10, ma20);
    maximum = extendMaximum(maximum, ma5, ma10, ma20);
    MacdSeries macd =
        full.macd == null
            ? null
            : new MacdSeries(
                slice(full.macd.dif, startInclusive, endExclusive),
                slice(full.macd.dea, startInclusive, endExclusive),
                slice(full.macd.histogram, startInclusive, endExclusive));
    KdjSeries kdj =
        full.kdj == null
            ? null
            : new KdjSeries(
                slice(full.kdj.k, startInclusive, endExclusive),
                slice(full.kdj.d, startInclusive, endExclusive),
                slice(full.kdj.j, startInclusive, endExclusive));
    RenderRange renderRange = renderRange(minimum, maximum);
    return new RenderSeries(
        closes,
        ma5,
        ma10,
        ma20,
        macd,
        kdj,
        minimum,
        maximum,
        renderRange.minimum,
        renderRange.maximum,
        renderRange.span);
  }

  private static RenderSeries buildValidatedRenderSeries(
      List<RenderCandle> candles, Indicator indicator) {
    List<Long> closes = new ArrayList<Long>(candles.size());
    RenderCandle first = candles.get(0);
    if (first == null) {
      throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-RENDER-CANDLE-NULL");
    }
    long minimum = first.low;
    long maximum = first.high;
    for (RenderCandle candle : candles) {
      if (candle == null) {
        throw new DomainFailure("SXB-PRICE-CHART-PROJECTION-RENDER-CANDLE-NULL");
      }
      closes.add(Long.valueOf(candle.close));
      minimum = Math.min(minimum, candle.low);
      maximum = Math.max(maximum, candle.high);
    }
    MacdSeries macd = indicator == Indicator.MACD ? calculateMacd(closes) : null;
    KdjSeries kdj = indicator == Indicator.KDJ ? calculateKdj(closes) : null;
    List<Long> ma5 = calculateMovingAverage(closes, 5);
    List<Long> ma10 = calculateMovingAverage(closes, 10);
    List<Long> ma20 = calculateMovingAverage(closes, 20);
    minimum = extendMinimum(minimum, ma5, ma10, ma20);
    maximum = extendMaximum(maximum, ma5, ma10, ma20);
    RenderRange renderRange = renderRange(minimum, maximum);
    return new RenderSeries(
        closes,
        ma5,
        ma10,
        ma20,
        macd,
        kdj,
        minimum,
        maximum,
        renderRange.minimum,
        renderRange.maximum,
        renderRange.span);
  }

  private static List<Long> calculateMovingAverage(List<Long> values, int period) {
    if (period <= 0) {
      throw new DomainFailure("SXB-PRICE-CHART-MA-PERIOD");
    }
    List<Long> result = new ArrayList<Long>(values.size());
    long sum = 0L;
    for (int index = 0; index < values.size(); index++) {
      Long value = values.get(index);
      if (value == null) {
        throw new DomainFailure("SXB-PRICE-CHART-MA-VALUE-NULL");
      }
      if (value.longValue() < 0L) {
        throw new DomainFailure("SXB-PRICE-CHART-MA-VALUE");
      }
      try {
        sum = Math.addExact(sum, value.longValue());
      } catch (ArithmeticException overflow) {
        throw new DomainFailure("SXB-PRICE-CHART-MA-OVERFLOW");
      }
      if (index >= period) {
        Long old = values.get(index - period);
        if (old == null) {
          throw new DomainFailure("SXB-PRICE-CHART-MA-VALUE-NULL");
        }
        try {
          sum = Math.subtractExact(sum, old.longValue());
        } catch (ArithmeticException overflow) {
          throw new DomainFailure("SXB-PRICE-CHART-MA-OVERFLOW");
        }
      }
      result.add(index + 1 >= period ? Long.valueOf(sum / (long) period) : null);
    }
    return result;
  }

  private static MacdSeries calculateMacd(List<Long> closes) {
    validateCloses(closes);
    List<Long> ema12 = ema(closes, 12);
    List<Long> ema26 = ema(closes, 26);
    List<Long> dif = new ArrayList<Long>(closes.size());
    for (int index = 0; index < closes.size(); index++) {
      dif.add(Long.valueOf(ema12.get(index).longValue() - ema26.get(index).longValue()));
    }
    List<Long> dea = ema(dif, 9);
    List<Long> difResult = new ArrayList<Long>(closes.size());
    List<Long> deaResult = new ArrayList<Long>(closes.size());
    List<Long> histogram = new ArrayList<Long>(closes.size());
    for (int index = 0; index < closes.size(); index++) {
      if (index < 25) {
        difResult.add(null);
        deaResult.add(null);
        histogram.add(null);
        continue;
      }
      long checkedDif = dif.get(index).longValue();
      long checkedDea = dea.get(index).longValue();
      try {
        histogram.add(Long.valueOf(Math.multiplyExact(2L, checkedDif - checkedDea)));
      } catch (ArithmeticException overflow) {
        throw new DomainFailure("SXB-PRICE-CHART-MACD-HISTOGRAM-OVERFLOW");
      }
      difResult.add(Long.valueOf(checkedDif));
      deaResult.add(Long.valueOf(checkedDea));
    }
    return new MacdSeries(difResult, deaResult, histogram);
  }

  private static KdjSeries calculateKdj(List<Long> closes) {
    validateCloses(closes);
    List<Long> kValues = new ArrayList<Long>(closes.size());
    List<Long> dValues = new ArrayList<Long>(closes.size());
    List<Long> jValues = new ArrayList<Long>(closes.size());
    long previousK = 5_000L;
    long previousD = 5_000L;
    for (int index = 0; index < closes.size(); index++) {
      if (index < 8) {
        kValues.add(null);
        dValues.add(null);
        jValues.add(null);
        continue;
      }
      long highest = closes.get(index).longValue();
      long lowest = closes.get(index).longValue();
      for (int window = index - 8; window <= index; window++) {
        long value = closes.get(window).longValue();
        highest = Math.max(highest, value);
        lowest = Math.min(lowest, value);
      }
      long spread = highest - lowest;
      long rsv =
          spread == 0L
              ? 5_000L
              : ((closes.get(index).longValue() - lowest) * 10_000L + spread / 2L) / spread;
      long k = (previousK * 2L + rsv) / 3L;
      long d = (previousD * 2L + k) / 3L;
      long j = 3L * k - 2L * d;
      kValues.add(Long.valueOf(k));
      dValues.add(Long.valueOf(d));
      jValues.add(Long.valueOf(j));
      previousK = k;
      previousD = d;
    }
    return new KdjSeries(kValues, dValues, jValues);
  }

  private static void validateCloses(List<Long> closes) {
    for (Long close : closes) {
      if (close == null) {
        throw new DomainFailure("SXB-PRICE-CHART-CLOSE-NULL");
      }
      if (close.longValue() <= 0L) {
        throw new DomainFailure("SXB-PRICE-CHART-CLOSE-RANGE");
      }
    }
  }

  private static List<Long> ema(List<Long> values, int period) {
    if (values.isEmpty()) {
      return Collections.emptyList();
    }
    List<Long> result = new ArrayList<Long>(values.size());
    long current = values.get(0).longValue();
    result.add(Long.valueOf(current));
    for (int index = 1; index < values.size(); index++) {
      current = (values.get(index).longValue() * 2L + current * (period - 1L)) / (period + 1L);
      result.add(Long.valueOf(current));
    }
    return result;
  }

  private static long extendMinimum(
      long minimum, List<Long> ma5, List<Long> ma10, List<Long> ma20) {
    long result = minimum;
    for (List<Long> series : Arrays.asList(ma5, ma10, ma20)) {
      for (Long value : series) {
        if (value != null) {
          result = Math.min(result, value.longValue());
        }
      }
    }
    return result;
  }

  private static long extendMaximum(
      long maximum, List<Long> ma5, List<Long> ma10, List<Long> ma20) {
    long result = maximum;
    for (List<Long> series : Arrays.asList(ma5, ma10, ma20)) {
      for (Long value : series) {
        if (value != null) {
          result = Math.max(result, value.longValue());
        }
      }
    }
    return result;
  }

  private static RenderRange renderRange(long minimumRaw, long maximumRaw) {
    long minimumRenderSpan = PRICE_SCALE / 100L;
    long actualSpan = maximumRaw >= minimumRaw ? maximumRaw - minimumRaw : minimumRenderSpan;
    long paddedSpan =
        actualSpan > Long.MAX_VALUE - actualSpan / 10L
            ? Long.MAX_VALUE
            : actualSpan + actualSpan / 10L;
    long renderSpan = Math.max(minimumRenderSpan, paddedSpan);
    long center = minimumRaw + actualSpan / 2L;
    long candidateMinimum = Math.max(1L, center - renderSpan / 2L);
    long candidateMaximum = Math.min(MAX_PRICE_RAW, candidateMinimum + renderSpan);
    if (candidateMaximum - candidateMinimum < renderSpan) {
      candidateMinimum = Math.max(1L, candidateMaximum - renderSpan);
    }
    long span = Math.max(1L, candidateMaximum - candidateMinimum);
    return new RenderRange(candidateMinimum, candidateMaximum, span);
  }

  private static List<Long> slice(List<Long> values, int start, int end) {
    return new ArrayList<Long>(values.subList(start, end));
  }

  private static long saturatingAdd(long left, long right) {
    if (right > 0L && left > Long.MAX_VALUE - right) {
      return Long.MAX_VALUE;
    }
    if (right < 0L && left < Long.MIN_VALUE - right) {
      return Long.MIN_VALUE;
    }
    return left + right;
  }

  private static String viewportOutcome(String operation, Outcome<Viewport> outcome) {
    if (outcome.value == null) {
      return invalid(operation, outcome.diagnostic);
    }
    return success(operation, viewportJson(outcome.value));
  }

  private static String projectedSeriesJson(List<Candle> candles) {
    StringBuilder json = new StringBuilder("{\"kind\":\"PROJECTED_SERIES\",\"candles\":[");
    for (int index = 0; index < candles.size(); index++) {
      if (index > 0) {
        json.append(',');
      }
      Candle candle = candles.get(index);
      json.append("{\"startDayId\":")
          .append(candle.startDayId)
          .append(",\"startTick\":")
          .append(candle.startTick)
          .append(",\"endDayId\":")
          .append(candle.endDayId)
          .append(",\"endTick\":")
          .append(candle.endTick)
          .append(",\"open\":")
          .append(candle.open)
          .append(",\"high\":")
          .append(candle.high)
          .append(",\"low\":")
          .append(candle.low)
          .append(",\"close\":")
          .append(candle.close)
          .append(",\"volumeUnits\":")
          .append(candle.volumeUnits)
          .append('}');
    }
    json.append("]}");
    return json.toString();
  }

  private static String viewportJson(Viewport viewport) {
    return "{\"kind\":\"VIEWPORT\",\"totalPoints\":"
        + viewport.totalPoints
        + ",\"configuredVisiblePoints\":"
        + viewport.configuredVisiblePoints
        + ",\"visiblePointCount\":"
        + viewport.visiblePointCount
        + ",\"startIndex\":"
        + viewport.startIndex
        + ",\"endExclusive\":"
        + viewport.endExclusive
        + ",\"atLatest\":"
        + viewport.atLatest
        + ",\"canPanOlder\":"
        + viewport.canPanOlder
        + ",\"canPanNewer\":"
        + viewport.canPanNewer
        + ",\"canZoomIn\":"
        + viewport.canZoomIn
        + ",\"canZoomOut\":"
        + viewport.canZoomOut
        + '}';
  }

  private static String priceViewportJson(PriceViewportState viewport) {
    return "{\"kind\":\"PRICE_VIEWPORT\",\"zoomBits\":"
        + Double.doubleToRawLongBits(viewport.zoom)
        + ",\"centerOffsetBits\":"
        + Double.doubleToRawLongBits(viewport.centerOffsetRatio)
        + ",\"automatic\":"
        + viewport.automatic
        + '}';
  }

  private static String priceRangeJson(PriceRange range) {
    return "{\"kind\":\"PRICE_RANGE\",\"minimum\":"
        + range.minimum
        + ",\"maximum\":"
        + range.maximum
        + ",\"span\":"
        + range.span
        + '}';
  }

  private static String overlaysJson(List<Overlay> overlays) {
    StringBuilder json = new StringBuilder("{\"kind\":\"OVERLAY_PROJECTION\",\"overlays\":[");
    for (int index = 0; index < overlays.size(); index++) {
      if (index > 0) {
        json.append(',');
      }
      Overlay overlay = overlays.get(index);
      json.append("{\"kind\":");
      appendJsonString(json, overlay.kind.name);
      json.append(",\"priceRaw\":")
          .append(overlay.priceRaw)
          .append(",\"dayId\":")
          .append(overlay.dayId)
          .append(",\"tick\":")
          .append(overlay.tick)
          .append(",\"sourceId\":");
      appendJsonString(json, overlay.sourceId);
      json.append(",\"ageTicks\":");
      if (overlay.ageTicks == null) {
        json.append("null");
      } else {
        json.append(overlay.ageTicks.longValue());
      }
      json.append('}');
    }
    json.append("]}");
    return json.toString();
  }

  private static String markersJson(List<Marker> markers) {
    StringBuilder json = new StringBuilder("{\"kind\":\"EVENT_MARKERS\",\"markers\":[");
    for (int index = 0; index < markers.size(); index++) {
      if (index > 0) {
        json.append(',');
      }
      Marker marker = markers.get(index);
      json.append("{\"candleIndex\":")
          .append(marker.candleIndex)
          .append(",\"sourceDay\":")
          .append(marker.sourceDay)
          .append(",\"count\":")
          .append(marker.count)
          .append(",\"netPressureBps\":")
          .append(marker.netPressureBps)
          .append(",\"sourceId\":");
      appendJsonString(json, marker.sourceId);
      json.append('}');
    }
    json.append("]}");
    return json.toString();
  }

  private static String renderSeriesJson(RenderSeries series) {
    StringBuilder json = new StringBuilder("{\"kind\":\"RENDER_SERIES\",\"closes\":");
    appendNumberArray(json, series.closes);
    json.append(",\"movingAverage5\":");
    appendNullableNumberArray(json, series.movingAverage5);
    json.append(",\"movingAverage10\":");
    appendNullableNumberArray(json, series.movingAverage10);
    json.append(",\"movingAverage20\":");
    appendNullableNumberArray(json, series.movingAverage20);
    json.append(",\"macd\":");
    if (series.macd == null) {
      json.append("null");
    } else {
      json.append("{\"dif\":");
      appendNullableNumberArray(json, series.macd.dif);
      json.append(",\"dea\":");
      appendNullableNumberArray(json, series.macd.dea);
      json.append(",\"histogram\":");
      appendNullableNumberArray(json, series.macd.histogram);
      json.append('}');
    }
    json.append(",\"kdj\":");
    if (series.kdj == null) {
      json.append("null");
    } else {
      json.append("{\"k\":");
      appendNullableNumberArray(json, series.kdj.k);
      json.append(",\"d\":");
      appendNullableNumberArray(json, series.kdj.d);
      json.append(",\"j\":");
      appendNullableNumberArray(json, series.kdj.j);
      json.append('}');
    }
    json.append(",\"minimumRaw\":")
        .append(series.minimumRaw)
        .append(",\"maximumRaw\":")
        .append(series.maximumRaw)
        .append(",\"renderMinimumRaw\":")
        .append(series.renderMinimumRaw)
        .append(",\"renderMaximumRaw\":")
        .append(series.renderMaximumRaw)
        .append(",\"priceSpanRaw\":")
        .append(series.priceSpanRaw)
        .append('}');
    return json.toString();
  }

  private static void appendNumberArray(StringBuilder output, List<Long> values) {
    output.append('[');
    for (int index = 0; index < values.size(); index++) {
      if (index > 0) {
        output.append(',');
      }
      output.append(values.get(index).longValue());
    }
    output.append(']');
  }

  private static void appendNullableNumberArray(StringBuilder output, List<Long> values) {
    output.append('[');
    for (int index = 0; index < values.size(); index++) {
      if (index > 0) {
        output.append(',');
      }
      Long value = values.get(index);
      if (value == null) {
        output.append("null");
      } else {
        output.append(value.longValue());
      }
    }
    output.append(']');
  }

  private static List<Sample> nullableSamples(Object raw) {
    if (raw == null) {
      return null;
    }
    List<Object> source = requireList(raw);
    List<Sample> result = new ArrayList<Sample>(source.size());
    for (Object element : source) {
      if (element == null) {
        result.add(null);
        continue;
      }
      Map<String, Object> map = requireMap(element);
      requireExactFields(map, SAMPLE_FIELDS);
      result.add(
          new Sample(
              requireLong(map.get("dayId")),
              requireLong(map.get("tick")),
              requireLong(map.get("priceRaw")),
              requireLong(map.get("marketActivityVolumeUnits"))));
    }
    return result;
  }

  private static List<Extremum> nullableExtremes(Object raw) {
    if (raw == null) {
      return null;
    }
    List<Object> source = requireList(raw);
    List<Extremum> result = new ArrayList<Extremum>(source.size());
    for (Object element : source) {
      if (element == null) {
        result.add(null);
        continue;
      }
      Map<String, Object> map = requireMap(element);
      requireExactFields(map, EXTREMUM_FIELDS);
      result.add(
          new Extremum(
              requireLong(map.get("dayId")),
              requireLong(map.get("tick")),
              requireLong(map.get("priceRaw"))));
    }
    return result;
  }

  private static List<Long> nullableLongList(Object raw) {
    if (raw == null) {
      return null;
    }
    List<Object> source = requireList(raw);
    List<Long> result = new ArrayList<Long>(source.size());
    for (Object element : source) {
      result.add(element == null ? null : Long.valueOf(requireLong(element)));
    }
    return result;
  }

  private static List<OverlayInput> nullableOverlayInputs(Object raw) {
    if (raw == null) {
      return null;
    }
    List<Object> source = requireList(raw);
    List<OverlayInput> result = new ArrayList<OverlayInput>(source.size());
    for (Object element : source) {
      if (element == null) {
        result.add(null);
        continue;
      }
      Map<String, Object> map = requireMap(element);
      requireExactFields(map, OVERLAY_INPUT_FIELDS);
      result.add(
          new OverlayInput(
              nullableString(map.get("instrumentId")),
              nullableString(map.get("kind")),
              requireLong(map.get("priceRaw")),
              requireLong(map.get("dayId")),
              requireLong(map.get("tick")),
              nullableString(map.get("sourceId"))));
    }
    return result;
  }

  private static List<MarkerCandle> nullableMarkerCandles(Object raw) {
    if (raw == null) {
      return null;
    }
    List<Object> source = requireList(raw);
    List<MarkerCandle> result = new ArrayList<MarkerCandle>(source.size());
    for (Object element : source) {
      if (element == null) {
        result.add(null);
        continue;
      }
      Map<String, Object> map = requireMap(element);
      requireExactFields(map, MARKER_CANDLE_FIELDS);
      result.add(
          new MarkerCandle(requireLong(map.get("startDayId")), requireLong(map.get("endDayId"))));
    }
    return result;
  }

  private static List<MarkerInput> nullableMarkerInputs(Object raw) {
    if (raw == null) {
      return null;
    }
    List<Object> source = requireList(raw);
    List<MarkerInput> result = new ArrayList<MarkerInput>(source.size());
    for (Object element : source) {
      if (element == null) {
        result.add(null);
        continue;
      }
      Map<String, Object> map = requireMap(element);
      requireExactFields(map, MARKER_INPUT_FIELDS);
      result.add(
          new MarkerInput(
              requireLong(map.get("sourceDay")),
              requireLong(map.get("pressureDeltaBps")),
              nullableString(map.get("sourceId"))));
    }
    return result;
  }

  private static List<RenderCandle> nullableRenderCandles(Object raw) {
    if (raw == null) {
      return null;
    }
    List<Object> source = requireList(raw);
    List<RenderCandle> result = new ArrayList<RenderCandle>(source.size());
    for (Object element : source) {
      if (element == null) {
        result.add(null);
        continue;
      }
      Map<String, Object> map = requireMap(element);
      requireExactFields(map, RENDER_CANDLE_FIELDS);
      result.add(
          new RenderCandle(
              requireLong(map.get("low")),
              requireLong(map.get("high")),
              requireLong(map.get("close"))));
    }
    return result;
  }

  private static String nullableString(Object raw) {
    if (raw == null) {
      return null;
    }
    if (!(raw instanceof String)) {
      throw new InvalidRequest();
    }
    return (String) raw;
  }

  private static Map<String, Object> requireMap(Object raw) {
    if (!(raw instanceof Map)) {
      throw new InvalidRequest();
    }
    @SuppressWarnings("unchecked")
    Map<String, Object> map = (Map<String, Object>) raw;
    for (Object key : map.keySet()) {
      if (!(key instanceof String)) {
        throw new InvalidRequest();
      }
    }
    return map;
  }

  private static List<Object> requireList(Object raw) {
    if (!(raw instanceof List)) {
      throw new InvalidRequest();
    }
    @SuppressWarnings("unchecked")
    List<Object> list = (List<Object>) raw;
    return list;
  }

  private static long requireLong(Object raw) {
    if (!(raw instanceof Long)) {
      throw new InvalidRequest();
    }
    return ((Long) raw).longValue();
  }

  private static int requireInt(Object raw) {
    long value = requireLong(raw);
    if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
      throw new InvalidRequest();
    }
    return (int) value;
  }

  private static boolean requireBoolean(Object raw) {
    if (!(raw instanceof Boolean)) {
      throw new InvalidRequest();
    }
    return ((Boolean) raw).booleanValue();
  }

  private static void requireExactFields(Map<String, Object> request, Set<String> expected) {
    if (!request.keySet().equals(expected)) {
      throw new InvalidRequest();
    }
  }

  private static void appendJsonString(StringBuilder output, String value) {
    output.append('"');
    for (int index = 0; index < value.length(); index++) {
      char current = value.charAt(index);
      switch (current) {
        case '"':
          output.append("\\\"");
          break;
        case '\\':
          output.append("\\\\");
          break;
        case '\b':
          output.append("\\b");
          break;
        case '\f':
          output.append("\\f");
          break;
        case '\n':
          output.append("\\n");
          break;
        case '\r':
          output.append("\\r");
          break;
        case '\t':
          output.append("\\t");
          break;
        default:
          if (current < 0x20) {
            output.append(String.format("\\u%04x", Integer.valueOf(current)));
          } else {
            output.append(current);
          }
      }
    }
    output.append('"');
  }

  private static String success(String operation, String resultJson) {
    return "{\"schemaVersion\":1,\"status\":\"CALCULATED\",\"operation\":\""
        + operation
        + "\",\"diagnosticCode\":null,\"result\":"
        + resultJson
        + '}';
  }

  private static String invalid(String operation, String diagnosticCode) {
    String encodedOperation = operation == null ? "null" : "\"" + operation + "\"";
    return "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"operation\":"
        + encodedOperation
        + ",\"diagnosticCode\":\""
        + diagnosticCode
        + "\",\"result\":null}";
  }

  private static Set<String> fields(String... names) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(names)));
  }

  private enum Period {
    TICK,
    FIVE_DAY,
    DAY,
    WEEK,
    MONTH,
    QUARTER,
    HALF_YEAR,
    YEAR;

    static Period fromName(String value) {
      for (Period candidate : values()) {
        if (candidate.name().equals(value)) {
          return candidate;
        }
      }
      return null;
    }
  }

  private enum ViewportRange {
    ONE_MONTH(30L),
    THREE_MONTHS(90L),
    ONE_YEAR(360L),
    ALL(0L);

    final long days;

    ViewportRange(long days) {
      this.days = days;
    }

    static ViewportRange fromName(String value) {
      for (ViewportRange candidate : values()) {
        if (candidate.name().equals(value)) {
          return candidate;
        }
      }
      return null;
    }
  }

  private enum Indicator {
    NONE,
    MACD,
    KDJ;

    static Indicator fromName(String value) {
      for (Indicator candidate : values()) {
        if (candidate.name().equals(value)) {
          return candidate;
        }
      }
      return null;
    }
  }

  private enum OverlayKind {
    CURRENT_PRICE(false, 0, "CURRENT_PRICE"),
    POSITION_COST(false, 1, "POSITION_COST"),
    LIQUIDATION(false, 2, "LIQUIDATION"),
    LIMIT_BUY(false, 3, "LIMIT_BUY"),
    LIMIT_SELL(false, 4, "LIMIT_SELL"),
    STOP_TRIGGER(false, 5, "STOP_TRIGGER"),
    TAKE_PROFIT(false, 6, "TAKE_PROFIT"),
    BUY_FILL(true, 7, "BUY_FILL"),
    SELL_FILL(true, 8, "SELL_FILL"),
    RISK_FILL(true, 9, "RISK_FILL"),
    DO_T(true, 10, "DO_T");

    final boolean marker;
    final int ordinal;
    final String name;

    OverlayKind(boolean marker, int ordinal, String name) {
      this.marker = marker;
      this.ordinal = ordinal;
      this.name = name;
    }

    static OverlayKind fromName(String value) {
      for (OverlayKind candidate : values()) {
        if (candidate.name.equals(value)) {
          return candidate;
        }
      }
      return null;
    }
  }

  private static final class Sample {
    final long dayId;
    final long tick;
    final long priceRaw;
    final long volumeUnits;

    Sample(long dayId, long tick, long priceRaw, long volumeUnits) {
      this.dayId = dayId;
      this.tick = tick;
      this.priceRaw = priceRaw;
      this.volumeUnits = volumeUnits;
    }
  }

  private static final class Extremum {
    final long dayId;
    final long tick;
    final long priceRaw;

    Extremum(long dayId, long tick, long priceRaw) {
      this.dayId = dayId;
      this.tick = tick;
      this.priceRaw = priceRaw;
    }
  }

  private static final class Candle {
    final long startDayId;
    final long startTick;
    final long endDayId;
    final long endTick;
    final long open;
    final long high;
    final long low;
    final long close;
    final long volumeUnits;

    Candle(
        long startDayId,
        long startTick,
        long endDayId,
        long endTick,
        long open,
        long high,
        long low,
        long close,
        long volumeUnits) {
      this.startDayId = startDayId;
      this.startTick = startTick;
      this.endDayId = endDayId;
      this.endTick = endTick;
      this.open = open;
      this.high = high;
      this.low = low;
      this.close = close;
      this.volumeUnits = volumeUnits;
    }
  }

  private static final class ViewportCore {
    final int totalPoints;
    final int configuredVisiblePoints;
    final int endExclusive;
    final int visibleCount;

    ViewportCore(int totalPoints, int configuredVisiblePoints, int endExclusive, int visibleCount) {
      this.totalPoints = totalPoints;
      this.configuredVisiblePoints = configuredVisiblePoints;
      this.endExclusive = endExclusive;
      this.visibleCount = visibleCount;
    }

    boolean followsLatest() {
      return endExclusive == totalPoints;
    }

    int startIndex() {
      return Math.max(0, endExclusive - visibleCount);
    }

    int visibleCount() {
      return visibleCount;
    }

    Viewport intoView() {
      return canonicalViewport(totalPoints, configuredVisiblePoints, endExclusive);
    }
  }

  private static final class Viewport {
    final int totalPoints;
    final int configuredVisiblePoints;
    final int visiblePointCount;
    final int startIndex;
    final int endExclusive;
    final boolean atLatest;
    final boolean canPanOlder;
    final boolean canPanNewer;
    final boolean canZoomIn;
    final boolean canZoomOut;

    Viewport(
        int totalPoints,
        int configuredVisiblePoints,
        int visiblePointCount,
        int startIndex,
        int endExclusive,
        boolean atLatest,
        boolean canPanOlder,
        boolean canPanNewer,
        boolean canZoomIn,
        boolean canZoomOut) {
      this.totalPoints = totalPoints;
      this.configuredVisiblePoints = configuredVisiblePoints;
      this.visiblePointCount = visiblePointCount;
      this.startIndex = startIndex;
      this.endExclusive = endExclusive;
      this.atLatest = atLatest;
      this.canPanOlder = canPanOlder;
      this.canPanNewer = canPanNewer;
      this.canZoomIn = canZoomIn;
      this.canZoomOut = canZoomOut;
    }
  }

  private static final class Range {
    final long minimum;
    final long maximum;
    final long span;

    Range(long minimum, long maximum, long span) {
      this.minimum = minimum;
      this.maximum = maximum;
      this.span = span;
    }
  }

  private static final class PriceViewportState {
    final double zoom;
    final double centerOffsetRatio;
    final boolean automatic;

    PriceViewportState(double zoom, double centerOffsetRatio) {
      this.zoom = Math.max(PRICE_MIN_ZOOM, Math.min(PRICE_MAX_ZOOM, zoom));
      this.centerOffsetRatio =
          Math.max(-PRICE_MAX_CENTER_OFFSET, Math.min(PRICE_MAX_CENTER_OFFSET, centerOffsetRatio));
      this.automatic =
          Math.abs(this.zoom - 1.0d) < 1.0e-9d && Math.abs(this.centerOffsetRatio) < 1.0e-9d;
    }
  }

  private static final class PriceRange {
    final long minimum;
    final long maximum;
    final long span;

    PriceRange(long minimum, long maximum, long span) {
      this.minimum = minimum;
      this.maximum = maximum;
      this.span = span;
    }
  }

  private static final class OverlayInput {
    final String instrumentId;
    final String kind;
    final long priceRaw;
    final long dayId;
    final long tick;
    final String sourceId;

    OverlayInput(
        String instrumentId, String kind, long priceRaw, long dayId, long tick, String sourceId) {
      this.instrumentId = instrumentId;
      this.kind = kind;
      this.priceRaw = priceRaw;
      this.dayId = dayId;
      this.tick = tick;
      this.sourceId = sourceId;
    }
  }

  private static final class Overlay {
    final OverlayKind kind;
    final long priceRaw;
    final long dayId;
    final long tick;
    final String sourceId;
    final Long ageTicks;

    Overlay(
        OverlayKind kind, long priceRaw, long dayId, long tick, String sourceId, Long ageTicks) {
      this.kind = kind;
      this.priceRaw = priceRaw;
      this.dayId = dayId;
      this.tick = tick;
      this.sourceId = sourceId;
      this.ageTicks = ageTicks;
    }
  }

  private static final class MarkerCandle {
    final long startDayId;
    final long endDayId;

    MarkerCandle(long startDayId, long endDayId) {
      this.startDayId = startDayId;
      this.endDayId = endDayId;
    }
  }

  private static final class MarkerInput {
    final long sourceDay;
    final long pressureDeltaBps;
    final String sourceId;

    MarkerInput(long sourceDay, long pressureDeltaBps, String sourceId) {
      this.sourceDay = sourceDay;
      this.pressureDeltaBps = pressureDeltaBps;
      this.sourceId = sourceId;
    }
  }

  private static final class MarkerAccumulator {
    final long sourceDay;
    final String sourceId;
    int count;
    long netPressureBps;

    MarkerAccumulator(long sourceDay, String sourceId) {
      this.sourceDay = sourceDay;
      this.sourceId = sourceId;
    }
  }

  private static final class Marker {
    final int candleIndex;
    final long sourceDay;
    final int count;
    final long netPressureBps;
    final String sourceId;

    Marker(int candleIndex, long sourceDay, int count, long netPressureBps, String sourceId) {
      this.candleIndex = candleIndex;
      this.sourceDay = sourceDay;
      this.count = count;
      this.netPressureBps = netPressureBps;
      this.sourceId = sourceId;
    }
  }

  private static final class RenderCandle {
    final long low;
    final long high;
    final long close;

    RenderCandle(long low, long high, long close) {
      this.low = low;
      this.high = high;
      this.close = close;
    }
  }

  private static final class MacdSeries {
    final List<Long> dif;
    final List<Long> dea;
    final List<Long> histogram;

    MacdSeries(List<Long> dif, List<Long> dea, List<Long> histogram) {
      this.dif = dif;
      this.dea = dea;
      this.histogram = histogram;
    }
  }

  private static final class KdjSeries {
    final List<Long> k;
    final List<Long> d;
    final List<Long> j;

    KdjSeries(List<Long> k, List<Long> d, List<Long> j) {
      this.k = k;
      this.d = d;
      this.j = j;
    }
  }

  private static final class RenderSeries {
    final List<Long> closes;
    final List<Long> movingAverage5;
    final List<Long> movingAverage10;
    final List<Long> movingAverage20;
    final MacdSeries macd;
    final KdjSeries kdj;
    final long minimumRaw;
    final long maximumRaw;
    final long renderMinimumRaw;
    final long renderMaximumRaw;
    final long priceSpanRaw;

    RenderSeries(
        List<Long> closes,
        List<Long> movingAverage5,
        List<Long> movingAverage10,
        List<Long> movingAverage20,
        MacdSeries macd,
        KdjSeries kdj,
        long minimumRaw,
        long maximumRaw,
        long renderMinimumRaw,
        long renderMaximumRaw,
        long priceSpanRaw) {
      this.closes = closes;
      this.movingAverage5 = movingAverage5;
      this.movingAverage10 = movingAverage10;
      this.movingAverage20 = movingAverage20;
      this.macd = macd;
      this.kdj = kdj;
      this.minimumRaw = minimumRaw;
      this.maximumRaw = maximumRaw;
      this.renderMinimumRaw = renderMinimumRaw;
      this.renderMaximumRaw = renderMaximumRaw;
      this.priceSpanRaw = priceSpanRaw;
    }
  }

  private static final class RenderRange {
    final long minimum;
    final long maximum;
    final long span;

    RenderRange(long minimum, long maximum, long span) {
      this.minimum = minimum;
      this.maximum = maximum;
      this.span = span;
    }
  }

  private static final class Outcome<T> {
    final T value;
    final String diagnostic;

    private Outcome(T value, String diagnostic) {
      this.value = value;
      this.diagnostic = diagnostic;
    }

    static <T> Outcome<T> ok(T value) {
      return new Outcome<T>(value, null);
    }

    static <T> Outcome<T> error(String diagnostic) {
      return new Outcome<T>(null, diagnostic);
    }
  }

  private static final class DomainFailure extends RuntimeException {
    private static final long serialVersionUID = 1L;
    final String diagnostic;

    DomainFailure(String diagnostic) {
      super(diagnostic, null, false, false);
      this.diagnostic = diagnostic;
    }
  }

  private static final class InvalidRequest extends RuntimeException {
    private static final long serialVersionUID = 1L;

    InvalidRequest() {
      super(null, null, false, false);
    }
  }
}
