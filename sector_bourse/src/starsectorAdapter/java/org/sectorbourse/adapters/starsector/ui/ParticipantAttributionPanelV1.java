/*
 * 职责：把已提交参与者归因诊断投影转换成共享只读页面的文字块。
 * 输入输出：输入本地化、只读经济快照和已提交市场状态，输出 ReadOnlyDataContentV1 文字块。
 * 边界：不计算价格、成交、预算或业务状态；只格式化 uiReadModel 和 committed context。
 * 失败语义：缺少 context 时显示明确空状态；缺少市场/商品显示名时省略内部 ID，不回退到 hash。
 * 线程/生命周期：仅在战役主线程绘制，不持有游戏活对象或跨对话框状态。
 */

package org.sectorbourse.adapters.starsector.ui;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.adapters.starsector.StarsectorCampaignTime;
import org.sectorbourse.adapters.starsector.observation.GameCommodityObservation;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.adapters.starsector.observation.GameMarketObservation;
import org.sectorbourse.adapters.starsector.observation.StarsectorStableIdentityV1;
import org.sectorbourse.adapters.starsector.ui.framework.ReadOnlyDataContentV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.participant.ParticipantTickObservationV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;

/** 交易终端中的 NPC 参与与公开来源归因组件。 */
final class ParticipantAttributionPanelV1 {
  private static final int DIAGNOSTIC_SOURCE_LIMIT = 16;

  private final Labels labels;
  private final Optional<GameEconomySnapshot> economySnapshot;
  private final StarsectorParticipantAttributionProjectionV1 projection;

  ParticipantAttributionPanelV1(
      TerminalLocalization localization, Optional<GameEconomySnapshot> economySnapshot) {
    this(new TerminalLabels(Objects.requireNonNull(localization, "localization")), economySnapshot);
  }

  ParticipantAttributionPanelV1(Labels labels, Optional<GameEconomySnapshot> economySnapshot) {
    this(labels, economySnapshot, StarsectorParticipantAttributionProjectionV1.INSTANCE);
  }

  ParticipantAttributionPanelV1(
      Labels labels,
      Optional<GameEconomySnapshot> economySnapshot,
      StarsectorParticipantAttributionProjectionV1 projection) {
    this.labels = Objects.requireNonNull(labels, "labels");
    this.economySnapshot = economySnapshot;
    this.projection = Objects.requireNonNull(projection, "projection");
  }

  /** 在诊断页把 context 和当前公开来源投影为共享只读文字块。 */
  void appendDiagnosticsBlocks(
      List<ReadOnlyDataContentV1.BlockV1> blocks, FillStagedCommitMarketStateV1 market) {
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            productLabel(
                    "sxb.ui.attribution.diagnostics.title",
                    "NPC ATTRIBUTION DIAGNOSTICS",
                    "NPC 归因诊断")
                .toUpperCase(Locale.ROOT)));
    if (!market.participantContext().isPresent()) {
      blocks.add(
          ReadOnlyDataContentV1.text(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              productLabel(
                  "sxb.ui.attribution.diagnostics.legacy",
                  "No participant context is stored for this market; legacy fallback is active.",
                  "当前市场没有参与者 context，正在使用旧档回退路径。")));
      return;
    }
    StarsectorParticipantAttributionProjectionV1.ViewV1 model =
        projection.project(market.participantContext().get(), market.snapshot().dayId());
    appendDiagnosticContextBlock(blocks, model);
    appendDerivedTickBlocks(blocks, market);
    appendDiagnosticSourceBlocks(blocks, model);
  }

  void appendDiagnosticContextBlock(
      List<ReadOnlyDataContentV1.BlockV1> blocks,
      StarsectorParticipantAttributionProjectionV1.ViewV1 model) {
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.INFO,
            productLabel("sxb.ui.attribution.diagnostics.context", "CONTEXT", "上下文")
                + "  "
                + productLabel("sxb.ui.attribution.diagnostics.day", "DAY", "日")
                + " "
                + StarsectorCampaignTime.gameDate(model.gameDay())
                + "  "
                + productLabel("sxb.ui.attribution.diagnostics.active", "ACTIVE", "活动")
                + " "
                + model.activeSourceCount()
                + "  "
                + productLabel("sxb.ui.attribution.diagnostics.shown", "SHOWN", "已显示")
                + " "
                + model.sources().size()));
  }

  void appendDiagnosticSourceBlocks(
      List<ReadOnlyDataContentV1.BlockV1> blocks,
      StarsectorParticipantAttributionProjectionV1.ViewV1 model) {
    List<StarsectorParticipantAttributionProjectionV1.SourceV1> sources =
        limited(model.sources(), DIAGNOSTIC_SOURCE_LIMIT);
    if (sources.isEmpty()) {
      blocks.add(
          ReadOnlyDataContentV1.text(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              productLabel(
                  "sxb.ui.attribution.diagnostics.no_sources",
                  "No active public source is present in the committed context.",
                  "已提交 context 中没有活动的公开来源。")));
      return;
    }
    for (StarsectorParticipantAttributionProjectionV1.SourceV1 source : sources) {
      blocks.add(
          ReadOnlyDataContentV1.text(
              ReadOnlyDataContentV1.TextRoleV1.CAPTION,
              source.effectivePressureDeltaBps() < 0L
                  ? ReadOnlyDataContentV1.ToneV1.NEGATIVE
                  : ReadOnlyDataContentV1.ToneV1.POSITIVE,
              sourceDiagnosticLine(source)));
    }
    if (model.activeSourceCount() > sources.size()) {
      blocks.add(
          ReadOnlyDataContentV1.text(
              ReadOnlyDataContentV1.TextRoleV1.CAPTION,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              productLabel(
                      "sxb.ui.attribution.diagnostics.truncated",
                      "Additional active sources are omitted from this bounded diagnostic view.",
                      "更多活动来源未在此有界诊断视图中展开。")
                  + "  "
                  + productLabel("sxb.ui.risk.more", "More", "另有")
                  + ": "
                  + (model.activeSourceCount() - sources.size())));
    }
  }

  /** 显示一轮明确标注为非权威的模型时点投影；不把它伪装成已持久化成交量。 */
  private void appendDerivedTickBlocks(
      List<ReadOnlyDataContentV1.BlockV1> blocks, FillStagedCommitMarketStateV1 market) {
    Optional<StarsectorParticipantDerivedTickProjectionV1.ResultV1> derived =
        StarsectorParticipantDerivedTickProjectionV1.project(market);
    if (!derived.isPresent()) {
      blocks.add(
          ReadOnlyDataContentV1.text(
              ReadOnlyDataContentV1.TextRoleV1.CAPTION,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              productLabel(
                  "sxb.ui.attribution.model_tick_unavailable",
                  "MODEL TICK  unavailable for the current committed context",
                  "模型时点  当前上下文不可用")));
      return;
    }
    StarsectorParticipantDerivedTickProjectionV1.ResultV1 result = derived.get();
    ParticipantTickObservationV1 observation = result.projection().observation();
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.INFO,
            productLabel("sxb.ui.attribution.model_tick", "MODEL TICK", "模型时点")
                + "  "
                + productLabel("sxb.ui.attribution.retail", "RETAIL", "散户")
                + " "
                + signedPpmPercent(observation.retailFlowPpm().ppm())
                + "  "
                + productLabel("sxb.ui.attribution.institution", "INSTITUTION", "机构")
                + " "
                + signedPpmPercent(observation.institutionFlowPpm().ppm())
                + "  "
                + productLabel("sxb.ui.attribution.faction", "FACTION", "势力")
                + " "
                + signedPpmPercent(observation.factionFlowPpm().ppm())
                + "  "
                + productLabel("sxb.ui.attribution.diagnostics.active", "SOURCES", "来源")
                + " "
                + result.activeSourceCount()
                + "  "
                + productLabel("sxb.ui.attribution.liquidity_stress", "STRESS", "压力")
                + " "
                + ppmPercent(observation.liquidityStressPpm().ppm())));
  }

  private String sourceLine(StarsectorParticipantAttributionProjectionV1.SourceV1 source) {
    return productLabel("sxb.ui.attribution.driver", "DRIVER", "驱动")
        + "  "
        + signalKindText(source.kind())
        + sourceLocation(source)
        + "  "
        + productLabel("sxb.ui.attribution.day", "DAY", "日")
        + " "
        + source.sourceDay()
        + "  "
        + productLabel("sxb.ui.attribution.source_pressure", "PRESSURE", "来源压力")
        + " "
        + signedBpsPercent(source.effectivePressureDeltaBps());
  }

  private String sourceDiagnosticLine(
      StarsectorParticipantAttributionProjectionV1.SourceV1 source) {
    return sourceLine(source)
        + "  "
        + productLabel("sxb.ui.attribution.raw_pressure", "RAW", "原值")
        + " "
        + signedBpsPercent(source.pressureDeltaBps())
        + "  "
        + productLabel("sxb.ui.attribution.source_weight", "W", "权重")
        + " "
        + BigDecimal.valueOf(source.sourceWeightPpm(), 6).stripTrailingZeros().toPlainString()
        + "x";
  }

  private String sourceLocation(StarsectorParticipantAttributionProjectionV1.SourceV1 source) {
    String marketName = marketDisplayName(source.marketId());
    String commodityName = commodityDisplayName(source.marketId(), source.relatedCommodityId());
    StringBuilder result = new StringBuilder();
    if (!marketName.isEmpty()) {
      result.append("  ").append(marketName);
    }
    if (!commodityName.isEmpty()) {
      result.append(" / ").append(commodityName);
    }
    return result.toString();
  }

  private String marketDisplayName(String marketId) {
    if (!economySnapshot.isPresent()) {
      return "";
    }
    for (GameMarketObservation market : economySnapshot.get().markets()) {
      if (marketIdentityMatches(market.marketId(), marketId)) {
        return market.name();
      }
    }
    return "";
  }

  private String commodityDisplayName(String marketId, String relatedCommodityId) {
    if (relatedCommodityId.isEmpty() || !economySnapshot.isPresent()) {
      return "";
    }
    for (GameMarketObservation market : economySnapshot.get().markets()) {
      if (!marketIdentityMatches(market.marketId(), marketId)) {
        continue;
      }
      for (GameCommodityObservation commodity : market.commodities()) {
        String namespaced =
            commodity.sourceModId() == null
                    || commodity.sourceModId().trim().isEmpty()
                    || "unknown".equalsIgnoreCase(commodity.sourceModId())
                ? commodity.id()
                : commodity.sourceModId() + ":" + commodity.id();
        if (namespaced.equalsIgnoreCase(relatedCommodityId)) {
          return commodity.displayName();
        }
      }
    }
    return "";
  }

  /** 比较原始游戏市场 ID 与公开信号稳定键，避免非 ASCII 市场名因编码不同而丢失。 */
  static boolean marketIdentityMatches(String observedMarketId, String canonicalMarketId) {
    if (observedMarketId == null || canonicalMarketId == null) {
      return false;
    }
    String observedCanonical = StarsectorStableIdentityV1.marketId(observedMarketId);
    return observedCanonical != null && observedCanonical.equals(canonicalMarketId);
  }

  private String signalKindText(PublicMarketSignalKindV1 kind) {
    // 每个公开信号分支都直接引用 en-US / zh-Hans 的稳定键，避免切换语言时退回本地硬编码文案。
    switch (kind) {
      case MARKET_STRESS:
        return productLabel("sxb.ui.attribution.kind.market_stress", "Market stress", "市场压力");
      case MARKET_RECOVERY:
        return productLabel("sxb.ui.attribution.kind.market_recovery", "Market recovery", "市场恢复");
      case INDUSTRY_DISRUPTION:
        return productLabel(
            "sxb.ui.attribution.kind.industry_disruption", "Industry disruption", "工业中断");
      case INDUSTRY_ONLINE:
        return productLabel("sxb.ui.attribution.kind.industry_online", "Industry online", "工业投产");
      case INDUSTRY_UPGRADED:
        return productLabel(
            "sxb.ui.attribution.kind.industry_upgraded", "Industry upgraded", "工业升级");
      case INDUSTRY_OFFLINE:
        return productLabel("sxb.ui.attribution.kind.industry_offline", "Industry offline", "工业停产");
      case COMMODITY_DEFICIT:
        return productLabel(
            "sxb.ui.attribution.kind.commodity_deficit", "Commodity deficit", "商品缺口");
      case COMMODITY_EXCESS:
        return productLabel("sxb.ui.attribution.kind.commodity_excess", "Commodity excess", "商品过剩");
      case CAMPAIGN_EVENT:
        return productLabel("sxb.ui.attribution.kind.campaign_event", "Campaign event", "战役事件");
      case FACTION_HOSTILITY:
        return productLabel(
            "sxb.ui.attribution.kind.faction_hostility", "Faction hostility", "势力敌对");
      case COLONY_ESTABLISHED:
        return productLabel(
            "sxb.ui.attribution.kind.colony_established", "Colony established", "殖民地建立");
      case COLONY_LOST:
        return productLabel("sxb.ui.attribution.kind.colony_lost", "Colony lost", "殖民地失去");
      case MARKET_UPGRADED:
        return productLabel("sxb.ui.attribution.kind.market_upgraded", "Market upgraded", "市场升级");
      case MARKET_DOWNGRADED:
        return productLabel(
            "sxb.ui.attribution.kind.market_downgraded", "Market downgraded", "市场降级");
      case STATION_ADDED:
        return productLabel("sxb.ui.attribution.kind.station_added", "Station added", "空间站启用");
      case STATION_REMOVED:
        return productLabel("sxb.ui.attribution.kind.station_removed", "Station removed", "空间站失效");
      case GATEWAY_OPENED:
        return productLabel("sxb.ui.attribution.kind.gateway_opened", "Gateway opened", "星门启用");
      case TERRAFORMING_COMPLETED:
        // 资源键必须保持 terraforming_completed 的规范拼写，防止双语静态审计或资源查找失配。
        return productLabel(
            "sxb.ui.attribution.kind.terraforming_completed", "Terraforming completed", "地貌改造完成");
      default:
        return productLabel("sxb.ui.attribution.kind.other", "Public event", "公开事件");
    }
  }

  private String productLabel(String key, String englishFallback, String chineseFallback) {
    // 回退仅在资源加载失败时使用；正常语言包命中仍由统一本地化入口解析，不从业务代码判断资源内容。
    String fallback =
        labels.requestedLocale().toLowerCase(Locale.ROOT).startsWith("zh")
            ? chineseFallback
            : englishFallback;
    return labels.text(key, fallback);
  }

  private static List<StarsectorParticipantAttributionProjectionV1.SourceV1> limited(
      List<StarsectorParticipantAttributionProjectionV1.SourceV1> values, int maximum) {
    if (values.size() <= maximum) {
      return values;
    }
    return new ArrayList<StarsectorParticipantAttributionProjectionV1.SourceV1>(
        values.subList(0, maximum));
  }

  private static String ppmPercent(long ppm) {
    return BigDecimal.valueOf(ppm, 4).stripTrailingZeros().toPlainString() + "%";
  }

  private static String signedPpmPercent(long ppm) {
    return (ppm > 0L ? "+" : "") + ppmPercent(ppm);
  }

  private static String bpsPercent(long bpsMinorUnits) {
    return BigDecimal.valueOf(bpsMinorUnits, 6).stripTrailingZeros().toPlainString() + "%";
  }

  private static String signedBpsPercent(long bpsMinorUnits) {
    return (bpsMinorUnits > 0L ? "+" : "") + bpsPercent(bpsMinorUnits);
  }

  /** 组件渲染所需的最小本地化端口。 */
  interface Labels {
    String requestedLocale();

    String text(String key, String fallback);
  }

  private static final class TerminalLabels implements Labels {
    private final TerminalLocalization localization;

    private TerminalLabels(TerminalLocalization localization) {
      this.localization = localization;
    }

    @Override
    public String requestedLocale() {
      return localization.requestedLocale();
    }

    @Override
    public String text(String key, String fallback) {
      return localization.text(key, fallback);
    }
  }
}
