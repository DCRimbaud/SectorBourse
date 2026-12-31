/*
 * 职责：为 Java2D 示意构建与运行时同构的 PriceChartContentV1 样本并绘制共享 PriceChartViewV1。
 * 输入/输出：示意图表边界和动画时间输出离屏像素；不读取游戏、运行时或正式存档。
 * 不变量：预览与运行时共享同一 retained 画布、轴、指标、覆盖层和命中结构，不保留第二套假画布。
 * 边界：只提供确定性样本数据；真实字体、GL 裁剪、DPI 和点击手感必须由玩家主动实机验证。
 * 失败语义：非法尺寸由共享视图拒绝，调用方不得吞掉异常生成伪通过图片。
 * 最近修改：2026-12-15。
 */
package org.sectorbourse.preview;

import java.awt.Graphics2D;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.Random;
import org.sectorbourse.adapters.starsector.ui.framework.PriceChartCanvasV1;
import org.sectorbourse.adapters.starsector.ui.framework.PriceChartContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.PriceChartTradeSummaryV1;
import org.sectorbourse.adapters.starsector.ui.framework.PriceChartViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiInputEventV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.ui.PlayerFactionColorPresetV1;
import org.sectorbourse.ui.PriceChartBarGeometryV1;
import org.sectorbourse.ui.PriceChartEventMarkerProjectionV1;
import org.sectorbourse.ui.PriceChartIndicatorV1;
import org.sectorbourse.ui.PriceChartOverlayProjectionV1;
import org.sectorbourse.ui.PriceChartProjectedSeriesV1;
import org.sectorbourse.ui.PriceChartRenderSeriesV1;
import org.sectorbourse.ui.PriceChartViewportV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;

/** Java2D 预览的 retained K 线样本与渲染入口。 */
final class PreviewPriceChartV1 {
  private static final long BASE_DAY = 121L;
  private static final int SAMPLE_COUNT = 120;
  private static final String INSTRUMENT_ID = "preview-equity";
  private static final PreviewCreditAmountFormatterV1 CREDIT_AMOUNT_FORMATTER =
      new PreviewCreditAmountFormatterV1(true);

  private PreviewPriceChartV1() {}

  static void draw(
      Graphics2D graphics, TradingWorkstationLayoutV1.Bounds bounds, long animationTimeNanos) {
    int width = Math.max(1, Math.round(bounds.width()));
    int height = Math.max(1, Math.round(bounds.height()));
    PriceChartViewV1 view = new PriceChartViewV1(width, height, sampleContent());
    UiRoot root = new UiRoot(view);
    Graphics2D clipped = (Graphics2D) graphics.create();
    try {
      clipped.translate(Math.round(bounds.x()), Math.round(bounds.y()));
      clipped.clipRect(0, 0, width, height);
      Java2DUiRenderContext context = new Java2DUiRenderContext(clipped, animationTimeNanos);
      root.layout(UiRect.viewport(width, height), context);
      if (Boolean.getBoolean("sxb.preview.chartHover")) {
        PriceChartCanvasV1 canvas = view.canvas();
        if (canvas != null && canvas.plotBounds().isPositive()) {
          List<PriceChartProjectedSeriesV1.CandleV1> visible = canvas.frame().visibleCandles();
          int hoverIndex = -1;
          for (int index = 0; index < visible.size(); index++) {
            if (visible.get(index).endDayId() == BASE_DAY + 106L) {
              hoverIndex = index;
              break;
            }
          }
          if (hoverIndex >= 0) {
            UiRect plot = canvas.plotBounds();
            float x =
                PriceChartBarGeometryV1.centerX(plot.x(), plot.width(), visible.size(), hoverIndex);
            root.dispatchInput(UiInputEventV1.pointerMove(x, plot.y() + plot.height() * 0.35f, 0));
          }
        }
      }
      root.paint(context);
    } finally {
      clipped.dispose();
    }
  }

  static PriceChartContentV1 sampleContent() {
    List<PriceChartProjectedSeriesV1.SampleV1> samples =
        new ArrayList<PriceChartProjectedSeriesV1.SampleV1>(SAMPLE_COUNT);
    Random random = new Random(0x4B_4C_49_4EL);
    for (int index = 0; index < SAMPLE_COUNT; index++) {
      double wave = Math.sin(index * 0.23d) * 202.5d;
      double slow = Math.sin(index * 0.07d + 0.6d) * 67.5d;
      double noise = (random.nextDouble() - 0.5d) * 36.0d;
      double price = Math.max(840d, Math.min(1890d, 1372.5d + wave + slow + noise));
      long raw = Math.round(price * Price.SCALE);
      if (index == SAMPLE_COUNT - 2) {
        raw = PreviewCatalogSampleV1.DEFAULT_PRICE_RAW - 120_000L;
      } else if (index == SAMPLE_COUNT - 1) {
        raw = PreviewCatalogSampleV1.DEFAULT_PRICE_RAW;
      }
      long volume =
          Math.round(
              95d + 70d * (0.5d + 0.5d * Math.sin(index * 0.31d)) + random.nextDouble() * 35d);
      samples.add(
          new PriceChartProjectedSeriesV1.SampleV1(
              BASE_DAY + index, 0L, raw, Math.max(1L, volume)));
    }
    List<PriceChartProjectedSeriesV1.CandleV1> baseCandles =
        PriceChartProjectedSeriesV1.project(
            samples, org.sectorbourse.ui.PriceChartPeriodV1.DAY, SAMPLE_COUNT);
    long buyFillRaw = baseCandles.get(72).close() + 450_000L;
    long sellFillRaw = baseCandles.get(43).close() - 450_000L;
    long riskFillRaw = baseCandles.get(55).low() - 600_000L;
    List<PriceChartProjectedSeriesV1.ExtremumV1> fillExtremes =
        Arrays.asList(
            new PriceChartProjectedSeriesV1.ExtremumV1(
                baseCandles.get(72).endDayId(), 0L, buyFillRaw),
            new PriceChartProjectedSeriesV1.ExtremumV1(
                baseCandles.get(43).endDayId(), 0L, sellFillRaw),
            new PriceChartProjectedSeriesV1.ExtremumV1(
                baseCandles.get(55).endDayId(), 0L, riskFillRaw));
    List<PriceChartProjectedSeriesV1.CandleV1> candles =
        PriceChartProjectedSeriesV1.projectWithExtremes(
            samples, fillExtremes, org.sectorbourse.ui.PriceChartPeriodV1.DAY, SAMPLE_COUNT);
    long lastDay = BASE_DAY + SAMPLE_COUNT - 1L;
    PriceChartProjectedSeriesV1.CandleV1 last = candles.get(candles.size() - 1);
    long averageRaw = Math.round(1326.0d * Price.SCALE);
    long liquidationRaw = Math.round(996.0d * Price.SCALE);
    long stopRaw = Math.round(1230.0d * Price.SCALE);
    long buyLimitRaw = Math.round(1260.0d * Price.SCALE);
    long sellLimitRaw = Math.round(1522.5d * Price.SCALE);
    List<PriceChartOverlayProjectionV1.InputV1> overlayInputs =
        Arrays.asList(
            overlay(
                PriceChartOverlayProjectionV1.Kind.CURRENT_PRICE,
                last.close(),
                -1L,
                -1L,
                "current"),
            overlay(PriceChartOverlayProjectionV1.Kind.POSITION_COST, averageRaw, -1L, -1L, "cost"),
            overlay(
                PriceChartOverlayProjectionV1.Kind.LIQUIDATION,
                liquidationRaw,
                -1L,
                -1L,
                "liquidation"),
            overlay(PriceChartOverlayProjectionV1.Kind.STOP_TRIGGER, stopRaw, -1L, -1L, "stop"),
            overlay(
                PriceChartOverlayProjectionV1.Kind.LIMIT_BUY, buyLimitRaw, -1L, -1L, "buy-limit"),
            overlay(
                PriceChartOverlayProjectionV1.Kind.LIMIT_SELL,
                sellLimitRaw,
                -1L,
                -1L,
                "sell-limit"),
            overlay(
                PriceChartOverlayProjectionV1.Kind.BUY_FILL,
                buyFillRaw,
                candles.get(72).endDayId(),
                0L,
                "fill-buy"),
            overlay(
                PriceChartOverlayProjectionV1.Kind.SELL_FILL,
                sellFillRaw,
                candles.get(43).endDayId(),
                0L,
                "fill-sell"),
            overlay(
                PriceChartOverlayProjectionV1.Kind.RISK_FILL,
                riskFillRaw,
                candles.get(55).endDayId(),
                0L,
                "fill-risk"),
            overlay(
                PriceChartOverlayProjectionV1.Kind.DO_T,
                riskFillRaw,
                candles.get(61).endDayId(),
                0L,
                "fill-dot"));
    List<PriceChartOverlayProjectionV1.OverlayV1> overlays =
        PriceChartOverlayProjectionV1.project(INSTRUMENT_ID, lastDay, 0L, overlayInputs);
    List<PriceChartEventMarkerProjectionV1.InputV1> events =
        Arrays.asList(
            new PriceChartEventMarkerProjectionV1.InputV1(
                candles.get(12).endDayId(), 180L, "event-up"),
            new PriceChartEventMarkerProjectionV1.InputV1(
                candles.get(31).endDayId(), -140L, "event-down"),
            new PriceChartEventMarkerProjectionV1.InputV1(
                candles.get(52).endDayId(), 40L, "event-neutral"));
    long firstQuantity = 600L;
    long firstOpen = candles.get(64).close();
    long firstClose = candles.get(78).close();
    long secondQuantity = 900L;
    long secondOpen = candles.get(84).close();
    long secondClose = candles.get(94).close();
    long thirdQuantity = 1200L;
    long thirdOpen = candles.get(96).close();
    long thirdClose = candles.get(106).close();
    List<PriceChartTradeSummaryV1.SummaryV1> tradeSummaries =
        Arrays.asList(
            tradeSummary(
                INSTRUMENT_ID,
                "preview-fill-close-1",
                "preview-fill-open-1",
                firstQuantity,
                firstOpen,
                firstClose,
                candles.get(64).endDayId(),
                candles.get(78).endDayId()),
            tradeSummary(
                INSTRUMENT_ID,
                "preview-fill-close-2",
                "preview-fill-open-2",
                secondQuantity,
                secondOpen,
                secondClose,
                candles.get(84).endDayId(),
                candles.get(94).endDayId()),
            tradeSummary(
                INSTRUMENT_ID,
                "preview-fill-close-3",
                "preview-fill-open-3",
                thirdQuantity,
                thirdOpen,
                thirdClose,
                candles.get(96).endDayId(),
                candles.get(106).endDayId()));
    List<PriceChartContentV1.ActionV1> actions =
        Arrays.asList(
            action(
                "period-tick",
                "分时",
                true,
                false,
                PriceChartContentV1.ToneV1.MUTED,
                PriceChartContentV1.AlignmentV1.LEFT),
            action(
                "period-day",
                "日K",
                true,
                true,
                PriceChartContentV1.ToneV1.ACCENT,
                PriceChartContentV1.AlignmentV1.LEFT),
            action(
                "period-week",
                "周K",
                true,
                false,
                PriceChartContentV1.ToneV1.MUTED,
                PriceChartContentV1.AlignmentV1.LEFT),
            action(
                "period-month",
                "月K",
                true,
                false,
                PriceChartContentV1.ToneV1.MUTED,
                PriceChartContentV1.AlignmentV1.LEFT),
            action(
                "period-year",
                "年K",
                true,
                false,
                PriceChartContentV1.ToneV1.MUTED,
                PriceChartContentV1.AlignmentV1.LEFT),
            action(
                "mode",
                "K线",
                true,
                false,
                PriceChartContentV1.ToneV1.INFO,
                PriceChartContentV1.AlignmentV1.RIGHT),
            action(
                "follow",
                "最新",
                false,
                true,
                PriceChartContentV1.ToneV1.MUTED,
                PriceChartContentV1.AlignmentV1.RIGHT),
            action(
                "range-1m",
                "1月",
                true,
                false,
                PriceChartContentV1.ToneV1.MUTED,
                PriceChartContentV1.AlignmentV1.RIGHT),
            action(
                "range-3m",
                "3月",
                true,
                false,
                PriceChartContentV1.ToneV1.MUTED,
                PriceChartContentV1.AlignmentV1.RIGHT),
            action(
                "range-1y",
                "1年",
                true,
                false,
                PriceChartContentV1.ToneV1.MUTED,
                PriceChartContentV1.AlignmentV1.RIGHT),
            action(
                "range-all",
                "全部",
                true,
                false,
                PriceChartContentV1.ToneV1.MUTED,
                PriceChartContentV1.AlignmentV1.RIGHT),
            action(
                "reset",
                "复位",
                true,
                false,
                PriceChartContentV1.ToneV1.MUTED,
                PriceChartContentV1.AlignmentV1.RIGHT),
            action(
                "kdj",
                "KDJ",
                true,
                false,
                PriceChartContentV1.ToneV1.INFO,
                PriceChartContentV1.AlignmentV1.RIGHT),
            action(
                "macd",
                "MACD",
                true,
                true,
                PriceChartContentV1.ToneV1.ACCENT,
                PriceChartContentV1.AlignmentV1.RIGHT),
            action(
                "volume",
                "量",
                true,
                true,
                PriceChartContentV1.ToneV1.ACCENT,
                PriceChartContentV1.AlignmentV1.RIGHT));
    PriceChartContentV1.ActionV1 watchlist =
        action(
            "watchlist",
            "移除自选",
            true,
            false,
            PriceChartContentV1.ToneV1.INFO,
            PriceChartContentV1.AlignmentV1.RIGHT);
    return PriceChartContentV1.builder(new PreviewCopyV1())
        .mode(PriceChartContentV1.ModeV1.CANDLE)
        .indicator(PriceChartIndicatorV1.MACD)
        .volumeVisible(true)
        .candles(candles)
        .overlays(overlays)
        .eventInputs(events)
        .tradeSummaries(tradeSummaries)
        .actions(actions)
        .watchlistAction(watchlist)
        .leftToolbarCaption("K线周期")
        .rightToolbarCaption("指标 / 显示范围")
        .helpText("日K  |  Ctrl+滚轮 双轴 · Shift+滚轮 X轴 · 滚轮 Y轴 · 拖动")
        .flatHistoryMessage("当前价格区间较窄，K 线保持中性。")
        .initialViewport(PriceChartViewportV1.initial(candles.size()))
        .build();
  }

  private static PriceChartOverlayProjectionV1.InputV1 overlay(
      PriceChartOverlayProjectionV1.Kind kind,
      long priceRaw,
      long dayId,
      long tick,
      String sourceId) {
    return new PriceChartOverlayProjectionV1.InputV1(
        INSTRUMENT_ID, kind, priceRaw, dayId, tick, sourceId);
  }

  private static PriceChartContentV1.ActionV1 action(
      String id,
      String label,
      boolean enabled,
      boolean selected,
      PriceChartContentV1.ToneV1 tone,
      PriceChartContentV1.AlignmentV1 alignment) {
    return new PriceChartContentV1.ActionV1(
        id,
        label,
        enabled,
        selected,
        tone,
        alignment,
        new Runnable() {
          @Override
          public void run() {
            return;
          }
        });
  }

  private static PriceChartTradeSummaryV1.SummaryV1 tradeSummary(
      String instrumentId,
      String closeFillId,
      String openFillId,
      long quantityUnits,
      long openPriceRaw,
      long closePriceRaw,
      long openDayId,
      long closeDayId) {
    return new PriceChartTradeSummaryV1.SummaryV1(
        instrumentId,
        closeFillId,
        openFillId,
        false,
        quantityUnits,
        openPriceRaw,
        closePriceRaw,
        openDayId,
        0L,
        closeDayId,
        0L,
        Math.multiplyExact(closePriceRaw - openPriceRaw, quantityUnits),
        OptionalLong.of(Math.multiplyExact(openPriceRaw, quantityUnits)));
  }

  private static final class PreviewCopyV1 implements PriceChartContentV1.CopyV1 {
    @Override
    public String instrumentName() {
      return PreviewCatalogSampleV1.DEFAULT_COMPANY;
    }

    @Override
    public int instrumentNameColorArgb() {
      return PlayerFactionColorPresetV1.PURPLE.displayArgb();
    }

    @Override
    public String periodLabel() {
      return "日K";
    }

    @Override
    public String openLabel() {
      return "开";
    }

    @Override
    public String highLabel() {
      return "高";
    }

    @Override
    public String lowLabel() {
      return "低";
    }

    @Override
    public String closeLabel() {
      return "收";
    }

    @Override
    public String volumeLabel() {
      return "量";
    }

    @Override
    public String previousCloseLabel() {
      return english() ? "Prev" : "昨收";
    }

    @Override
    public String tradeProfitLabel() {
      return "盈亏";
    }

    @Override
    public String tradeHoldingLabel() {
      return "持仓";
    }

    @Override
    public String axisPercentLabel(long referenceRaw, long priceRaw) {
      return percentAxis(referenceRaw, priceRaw);
    }

    @Override
    public String tradePnlLabel(long realizedPnlMinorUnits) {
      String sign = realizedPnlMinorUnits > 0L ? "+" : "";
      return sign + CREDIT_AMOUNT_FORMATTER.compactCredits(realizedPnlMinorUnits);
    }

    @Override
    public String tradeReturnLabel(long realizedPnlMinorUnits, long costMinorUnits) {
      if (costMinorUnits <= 0L) {
        return "-";
      }
      BigDecimal change =
          BigDecimal.valueOf(realizedPnlMinorUnits)
              .multiply(BigDecimal.valueOf(100L))
              .divide(BigDecimal.valueOf(costMinorUnits), 2, RoundingMode.HALF_UP);
      String sign = change.signum() > 0 ? "+" : "";
      return sign + change.stripTrailingZeros().toPlainString() + "%";
    }

    @Override
    public String tradeQuantityLabel(long quantityUnits) {
      return String.format(Locale.ROOT, "%,d 股", quantityUnits);
    }

    @Override
    public String tradeMoreLabel(int count) {
      return "+" + count + " 笔";
    }

    @Override
    public String tradeLaneLabel() {
      return english() ? "Trips" : "回合泳道";
    }

    @Override
    public String tradeLaneCountLabel(int count) {
      return english() ? Integer.toString(count) : count + " 笔";
    }

    @Override
    public String tradeLaneEmptyLabel() {
      return english() ? "No closed trades" : "当前区间暂无已平仓回合";
    }

    @Override
    public String volumeValueLabel(long volumeUnits) {
      return volumeUnits > 0L ? String.format(Locale.ROOT, "%,d", volumeUnits) : "-";
    }

    @Override
    public List<PriceChartContentV1.LabelPartV1> volumeLegendParts(
        PriceChartContentV1.FrameV1 frame) {
      if (frame == null) {
        return null;
      }
      List<PriceChartContentV1.LabelPartV1> parts =
          new ArrayList<PriceChartContentV1.LabelPartV1>();
      parts.add(new PriceChartContentV1.LabelPartV1("量 ", PriceChartContentV1.ToneV1.MUTED));
      parts.add(
          new PriceChartContentV1.LabelPartV1(
              volumeValueLabel(frame.headerCandle().volumeUnits()),
              PriceChartContentV1.ToneV1.TEXT));
      parts.add(new PriceChartContentV1.LabelPartV1("   MA5 ", PriceChartContentV1.ToneV1.MA5));
      parts.add(
          new PriceChartContentV1.LabelPartV1(
              optionalVolume(frame.volumeMovingAverage5Units()), PriceChartContentV1.ToneV1.MA5));
      parts.add(new PriceChartContentV1.LabelPartV1("   MA10 ", PriceChartContentV1.ToneV1.MA10));
      parts.add(
          new PriceChartContentV1.LabelPartV1(
              optionalVolume(frame.volumeMovingAverage10Units()), PriceChartContentV1.ToneV1.MA10));
      return parts;
    }

    @Override
    public String ohlcHeader(PriceChartContentV1.FrameV1 frame) {
      if (frame == null) {
        return "";
      }
      long open = frame.headerOpen();
      long close = frame.headerClose();
      return dateLabel(frame.headerCandle().endDayId(), frame.headerCandle().endTick())
          + "  开盘 "
          + priceLabel(open)
          + "  最高 "
          + priceLabel(frame.headerHigh())
          + "  最低 "
          + priceLabel(frame.headerLow())
          + "  最新 "
          + priceLabel(close)
          + "  "
          + percent(open, close);
    }

    @Override
    public String readout(PriceChartContentV1.FrameV1 frame) {
      PriceChartRenderSeriesV1 series = frame.renderSeries();
      return new StringBuilder("MA5 ")
          .append(last(series.movingAverage5(), true))
          .append("   MA10 ")
          .append(last(series.movingAverage10(), true))
          .append("   MA20 ")
          .append(last(series.movingAverage20(), true))
          .toString();
    }

    @Override
    public String indicatorLegend(PriceChartContentV1.FrameV1 frame) {
      if (frame.indicator() == PriceChartIndicatorV1.NONE) {
        return "";
      }
      PriceChartRenderSeriesV1 series = frame.renderSeries();
      if (frame.indicator() == PriceChartIndicatorV1.MACD && series.macd() != null) {
        return "MACD(12,26,9)  DIF "
            + last(series.macd().dif(), true)
            + "   DEA "
            + last(series.macd().dea(), true)
            + "   MACD "
            + last(series.macd().histogram(), true);
      }
      if (frame.indicator() == PriceChartIndicatorV1.KDJ && series.kdj() != null) {
        return "KDJ(9,3,3)  K "
            + last(series.kdj().k(), false)
            + "   D "
            + last(series.kdj().d(), false)
            + "   J "
            + last(series.kdj().j(), false);
      }
      return "";
    }

    @Override
    public List<PriceChartContentV1.LabelPartV1> ohlcHeaderParts(
        PriceChartContentV1.FrameV1 frame) {
      if (frame == null) {
        return null;
      }
      long open = frame.headerOpen();
      long close = frame.headerClose();
      PriceChartContentV1.ToneV1 tone = changeTone(close - open);
      List<PriceChartContentV1.LabelPartV1> parts =
          new ArrayList<PriceChartContentV1.LabelPartV1>();
      parts.add(
          new PriceChartContentV1.LabelPartV1(
              dateLabel(frame.headerCandle().endDayId(), frame.headerCandle().endTick()) + "  ",
              PriceChartContentV1.ToneV1.MUTED));
      parts.add(new PriceChartContentV1.LabelPartV1("开盘 ", PriceChartContentV1.ToneV1.MUTED));
      parts.add(new PriceChartContentV1.LabelPartV1(priceLabel(open) + "  ", tone));
      parts.add(new PriceChartContentV1.LabelPartV1("最高 ", PriceChartContentV1.ToneV1.MUTED));
      parts.add(new PriceChartContentV1.LabelPartV1(priceLabel(frame.headerHigh()) + "  ", tone));
      parts.add(new PriceChartContentV1.LabelPartV1("最低 ", PriceChartContentV1.ToneV1.MUTED));
      parts.add(new PriceChartContentV1.LabelPartV1(priceLabel(frame.headerLow()) + "  ", tone));
      parts.add(new PriceChartContentV1.LabelPartV1("最新 ", PriceChartContentV1.ToneV1.MUTED));
      parts.add(new PriceChartContentV1.LabelPartV1(priceLabel(close) + "  ", tone));
      parts.add(new PriceChartContentV1.LabelPartV1(percent(open, close), tone));
      return parts;
    }

    @Override
    public List<PriceChartContentV1.LabelPartV1> readoutParts(PriceChartContentV1.FrameV1 frame) {
      if (frame == null) {
        return null;
      }
      PriceChartRenderSeriesV1 series = frame.renderSeries();
      List<PriceChartContentV1.LabelPartV1> parts =
          new ArrayList<PriceChartContentV1.LabelPartV1>();
      parts.add(
          new PriceChartContentV1.LabelPartV1(
              "MA5 " + last(series.movingAverage5(), true), PriceChartContentV1.ToneV1.MA5));
      parts.add(
          new PriceChartContentV1.LabelPartV1(
              "   MA10 " + last(series.movingAverage10(), true), PriceChartContentV1.ToneV1.MA10));
      parts.add(
          new PriceChartContentV1.LabelPartV1(
              "   MA20 " + last(series.movingAverage20(), true), PriceChartContentV1.ToneV1.MA20));
      return parts;
    }

    @Override
    public List<PriceChartContentV1.LabelPartV1> indicatorLegendParts(
        PriceChartContentV1.FrameV1 frame) {
      if (frame == null) {
        return null;
      }
      PriceChartRenderSeriesV1 series = frame.renderSeries();
      List<PriceChartContentV1.LabelPartV1> parts =
          new ArrayList<PriceChartContentV1.LabelPartV1>();
      if (frame.indicator() == PriceChartIndicatorV1.MACD && series.macd() != null) {
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                "MACD(12,26,9)  ", PriceChartContentV1.ToneV1.MUTED));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                "DIF " + last(series.macd().dif(), true) + "   ", PriceChartContentV1.ToneV1.MA5));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                "DEA " + last(series.macd().dea(), true) + "   ", PriceChartContentV1.ToneV1.MA10));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                "MACD " + last(series.macd().histogram(), true),
                changeTone(lastRaw(series.macd().histogram()))));
        return parts;
      }
      if (frame.indicator() == PriceChartIndicatorV1.KDJ && series.kdj() != null) {
        parts.add(
            new PriceChartContentV1.LabelPartV1("KDJ(9,3,3)  ", PriceChartContentV1.ToneV1.MUTED));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                "K " + last(series.kdj().k(), false) + "   ", PriceChartContentV1.ToneV1.MA5));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                "D " + last(series.kdj().d(), false) + "   ", PriceChartContentV1.ToneV1.MA10));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                "J " + last(series.kdj().j(), false), PriceChartContentV1.ToneV1.MA20));
        return parts;
      }
      return parts;
    }

    @Override
    public String volumeLegend(PriceChartContentV1.FrameV1 frame) {
      if (frame == null) {
        return "";
      }
      long volume = frame.headerCandle().volumeUnits();
      return volume > 0L ? "量 " + volume : "量 -";
    }

    @Override
    public String priceLabel(long raw) {
      BigDecimal value = BigDecimal.valueOf(raw, 4).stripTrailingZeros();
      return (value.scale() < 2 ? value.setScale(2) : value).toPlainString();
    }

    @Override
    public String dateLabel(long dayId, long tick) {
      LocalDate date = LocalDate.of(206, 3, 26).plusDays(dayId - 240L);
      return String.format(
          Locale.ROOT,
          "%04d-%02d-%02d",
          date.getYear(),
          date.getMonthValue(),
          date.getDayOfMonth());
    }

    @Override
    public String overlayLabel(PriceChartOverlayProjectionV1.Kind kind, long priceRaw) {
      String name;
      switch (kind) {
        case CURRENT_PRICE:
          name = "最新";
          break;
        case POSITION_COST:
          name = "持仓均价";
          break;
        case LIQUIDATION:
          name = "强平";
          break;
        case STOP_TRIGGER:
          name = "止损";
          break;
        case TAKE_PROFIT:
          name = "止盈";
          break;
        case LIMIT_BUY:
          name = "限价买";
          break;
        case LIMIT_SELL:
          name = "限价卖";
          break;
        default:
          return "";
      }
      return name + " " + priceLabel(priceRaw);
    }

    private static String percent(long previous, long current) {
      if (previous <= 0L) {
        return "-";
      }
      BigDecimal change =
          BigDecimal.valueOf(current - previous)
              .multiply(BigDecimal.valueOf(100L))
              .divide(BigDecimal.valueOf(previous), 2, RoundingMode.HALF_UP);
      return (change.signum() > 0 ? "+" : "") + change.stripTrailingZeros().toPlainString() + "%";
    }

    private static String percentAxis(long previous, long current) {
      if (previous <= 0L) {
        return "-";
      }
      BigDecimal change =
          BigDecimal.valueOf(current - previous)
              .multiply(BigDecimal.valueOf(100L))
              .divide(BigDecimal.valueOf(previous), 2, RoundingMode.HALF_UP);
      // 右轴空间有限：大波动用整数百分比，小波动保留一位，精确值仍在报价条和提示中展示。
      int scale = change.abs().compareTo(BigDecimal.TEN) >= 0 ? 0 : 1;
      change = change.setScale(scale, RoundingMode.HALF_UP).stripTrailingZeros();
      return (change.signum() > 0 ? "+" : "") + change.toPlainString() + "%";
    }

    private static boolean english() {
      return org.sectorbourse.preview.PreviewCopyV1.english();
    }

    private static String optionalVolume(OptionalLong value) {
      return value != null && value.isPresent()
          ? String.format(Locale.ROOT, "%,d", value.getAsLong())
          : "-";
    }

    private static String last(List<OptionalLong> values, boolean priceRaw) {
      for (int index = values.size() - 1; index >= 0; index--) {
        OptionalLong value = values.get(index);
        if (value.isPresent()) {
          return priceRaw
              ? BigDecimal.valueOf(value.getAsLong(), 4).stripTrailingZeros().toPlainString()
              : BigDecimal.valueOf(value.getAsLong(), 2).stripTrailingZeros().toPlainString();
        }
      }
      return "-";
    }

    private static long lastRaw(List<OptionalLong> values) {
      for (int index = values.size() - 1; index >= 0; index--) {
        OptionalLong value = values.get(index);
        if (value != null && value.isPresent()) {
          return value.getAsLong();
        }
      }
      return 0L;
    }

    private static PriceChartContentV1.ToneV1 changeTone(long change) {
      if (change > 0L) {
        return PriceChartContentV1.ToneV1.POSITIVE;
      }
      if (change < 0L) {
        return PriceChartContentV1.ToneV1.NEGATIVE;
      }
      return PriceChartContentV1.ToneV1.TEXT;
    }
  }
}
