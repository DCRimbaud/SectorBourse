/*
 * 文件职责：组合公开事件观察器与经济/公司信号适配器，形成生产只读信号端口。
 * 线程：所有调用在战役主线程完成；返回只包含不可变信号批次。
 * 失败语义：事件读取失败时适配器仍可使用经济事实，不阻断市场开盘。
 */
package org.sectorbourse.adapters.starsector.market;

import com.fs.starfarer.api.campaign.SectorAPI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.adapters.starsector.observation.GamePublicEventObservation;
import org.sectorbourse.adapters.starsector.observation.StarsectorCampaignEventJournalV1;
import org.sectorbourse.adapters.starsector.observation.StarsectorPublicMarketSignalAdapter;
import org.sectorbourse.adapters.starsector.observation.StarsectorPublicMarketSignalObserver;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;

/** 生产公开事件与经济事实的组合端口。 */
public final class StarsectorProductionPublicSignalPortV1 implements ProductionPublicSignalPortV1 {
  private static final Logger LOG = Logger.getLogger(StarsectorProductionPublicSignalPortV1.class);

  private final StarsectorPublicMarketSignalObserver eventObserver;
  private final StarsectorPublicMarketSignalAdapter signalAdapter;
  private final StarsectorCampaignEventJournalV1 campaignEventJournal;

  public StarsectorProductionPublicSignalPortV1() {
    this(
        new StarsectorPublicMarketSignalObserver(),
        new StarsectorPublicMarketSignalAdapter(),
        new StarsectorCampaignEventJournalV1());
  }

  /** 使用当前战役 Campaign listener journal 创建生产端口。 */
  public StarsectorProductionPublicSignalPortV1(
      StarsectorCampaignEventJournalV1 campaignEventJournal) {
    this(
        new StarsectorPublicMarketSignalObserver(),
        new StarsectorPublicMarketSignalAdapter(),
        campaignEventJournal);
  }

  StarsectorProductionPublicSignalPortV1(
      StarsectorPublicMarketSignalObserver eventObserver,
      StarsectorPublicMarketSignalAdapter signalAdapter,
      StarsectorCampaignEventJournalV1 campaignEventJournal) {
    this.eventObserver = Objects.requireNonNull(eventObserver, "eventObserver");
    this.signalAdapter = Objects.requireNonNull(signalAdapter, "signalAdapter");
    this.campaignEventJournal =
        Objects.requireNonNull(campaignEventJournal, "campaignEventJournal");
  }

  @Override
  public Map<String, PublicMarketSignalBatchV1> observe(
      SectorAPI sector,
      GameEconomySnapshot economy,
      EconomyCompanyProjectionBatchV1 projections,
      long gameDay) {
    List<GamePublicEventObservation> managedEvents =
        eventObserver.observe(Objects.requireNonNull(sector, "sector"));
    Map<String, GamePublicEventObservation> merged =
        new LinkedHashMap<String, GamePublicEventObservation>();
    for (GamePublicEventObservation event : managedEvents) {
      merged.put(event.sourceHash(), event);
    }
    try {
      for (GamePublicEventObservation event : campaignEventJournal.observationsForSignal(gameDay)) {
        merged.put(event.sourceHash(), event);
      }
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("Sector Bourse skipped persisted public events because the read failed.", failure);
    }
    return signalAdapter.adapt(economy, projections, gameDay, merged.values());
  }
}
