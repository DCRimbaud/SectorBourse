/*
 * 职责：接收结构化 Campaign 离散回调，把有价值的公开事实写入当前会话的 Rust committed 事件存储。
 * 输入/输出：输入为游戏公开 MarketAPI、PlayerMarketTransaction、BattleAPI 和声望回调；
 * 输出只包含 GamePublicEventObservation，不修改市场、舰队、经济或玩家状态。
 * 边界：开市/跳星系等噪声只诊断；玩家大额市场交易、玩家战斗和显著声望变化最多形成 attention-only。
 * 失败语义：journal 未绑定、对象为空或单个字段读取失败时丢弃该回调；不阻断游戏主线程。
 * 线程/生命周期：只允许 Campaign 主线程调用。journal 为 transient，读档后必须由注册 owner 重绑。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.adapters.starsector.observation;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.BaseCampaignEventListener;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.JumpPointAPI;
import com.fs.starfarer.api.campaign.PlayerMarketTransaction;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.StarsectorCampaignTime;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;

/** 只读采集并由 Rust 持久化的 Campaign listener 适配器。 */
public final class StarsectorCampaignEventJournalListenerV1 extends BaseCampaignEventListener {
  private static final Logger LOG =
      Global.getLogger(StarsectorCampaignEventJournalListenerV1.class);
  private static final float MATERIAL_TRADE_CREDITS = 10_000f;
  private static final float MATERIAL_TRADE_IMPACT = 0.1f;
  private static final float MATERIAL_REPUTATION_DELTA = 5f;

  private transient StarsectorCampaignEventJournalV1 journal;

  /** 创建但不自动注册的 listener；注册由显式 lifecycle owner 完成。 */
  public StarsectorCampaignEventJournalListenerV1() {
    super(false);
  }

  /** 由注册 owner 绑定当前战役 journal。 */
  void attach(StarsectorCampaignEventJournalV1 journal) {
    this.journal = Objects.requireNonNull(journal, "journal");
  }

  /** 清除 transient sink；读档和移除路径都使用同一语义。 */
  void detach() {
    journal = null;
  }

  /** 判断当前绑定，供 lifecycle 测试确认读档重绑结果。 */
  boolean isAttachedTo(StarsectorCampaignEventJournalV1 expected) {
    return journal == expected;
  }

  private Object readResolve() {
    journal = null;
    return this;
  }

  @Override
  public void reportPlayerOpenedMarket(MarketAPI market) {
    recordMarket("listener.player_market_opened", market, false, "open");
  }

  @Override
  public void reportPlayerOpenedMarketAndCargoUpdated(MarketAPI market) {
    recordMarket("listener.player_market_opened_cargo", market, false, "open_cargo");
  }

  @Override
  public void reportPlayerClosedMarket(MarketAPI market) {
    recordMarket("listener.player_market_closed", market, false, "close");
  }

  @Override
  public void reportPlayerMarketTransaction(PlayerMarketTransaction transaction) {
    if (journal == null || transaction == null) {
      return;
    }
    try {
      MarketAPI market = transaction.getMarket();
      if (market == null) {
        return;
      }
      ClockValue clock = currentClock();
      if (clock == null) {
        return;
      }
      float credits = finite(transaction.getCreditValue());
      float impact = finite(transaction.getBaseTradeValueImpact());
      String mode =
          transaction.getTradeMode() == null
              ? "unknown"
              : transaction.getTradeMode().name().toLowerCase(Locale.ROOT);
      boolean eligible =
          Math.abs(credits) >= MATERIAL_TRADE_CREDITS || Math.abs(impact) >= MATERIAL_TRADE_IMPACT;
      String marketId = optional(market.getId());
      String factionId = optional(market.getFactionId());
      String eventId =
          "listener.player_market_transaction:"
              + clock.timestamp
              + ":"
              + shortHash(
                  marketId,
                  factionId,
                  mode,
                  Integer.toHexString(Float.floatToIntBits(credits)),
                  Integer.toHexString(Float.floatToIntBits(impact)));
      record(
          clock.gameDay,
          eligible,
          new GamePublicEventObservation(
              "listener.player_market_transaction",
              eventId,
              eligible ? "signal_attention" : "diagnostic",
              marketId,
              factionId,
              Collections.<String>emptyList()));
    } catch (RuntimeException | LinkageError failure) {
      logFailure("player-market-transaction", failure);
    }
  }

  @Override
  public void reportBattleFinished(CampaignFleetAPI fleet, BattleAPI battle) {
    if (journal == null || battle == null) {
      return;
    }
    try {
      if (!battle.isPlayerInvolved()) {
        return;
      }
      ClockValue clock = currentClock();
      if (clock == null) {
        return;
      }
      Set<String> factions = nonPlayerFactions(battle);
      long battleSeed = battle.getSeed();
      for (String factionId : factions) {
        String eventId =
            "listener.player_battle_finished:"
                + clock.timestamp
                + ":"
                + Long.toHexString(battleSeed)
                + ":"
                + shortHash(factionId);
        record(
            clock.gameDay,
            true,
            new GamePublicEventObservation(
                "listener.player_battle_finished",
                eventId,
                "signal_attention",
                "",
                factionId,
                Collections.<String>emptyList()));
      }
    } catch (RuntimeException | LinkageError failure) {
      logFailure("player-battle-finished", failure);
    }
  }

  @Override
  public void reportPlayerReputationChange(String factionId, float delta) {
    if (journal == null) {
      return;
    }
    try {
      String normalizedFaction = optional(factionId);
      if (normalizedFaction.isEmpty() || !Float.isFinite(delta)) {
        return;
      }
      ClockValue clock = currentClock();
      if (clock == null) {
        return;
      }
      boolean eligible = Math.abs(delta) >= MATERIAL_REPUTATION_DELTA;
      String stage = delta >= 0f ? "reputation_increase" : "reputation_decrease";
      String eventId =
          "listener.player_reputation_change:"
              + clock.timestamp
              + ":"
              + shortHash(normalizedFaction, Integer.toHexString(Float.floatToIntBits(delta)));
      record(
          clock.gameDay,
          eligible,
          new GamePublicEventObservation(
              "listener.player_reputation_change",
              eventId,
              eligible ? stage : "diagnostic",
              "",
              normalizedFaction,
              Collections.<String>emptyList()));
    } catch (RuntimeException | LinkageError failure) {
      logFailure("player-reputation", failure);
    }
  }

  @Override
  public void reportFleetJumped(
      CampaignFleetAPI fleet,
      SectorEntityToken from,
      JumpPointAPI.JumpDestination jumpDestination) {
    recordPlayerFleet("listener.player_fleet_jumped", fleet, "jump");
  }

  @Override
  public void reportFleetReachedEntity(CampaignFleetAPI fleet, SectorEntityToken entity) {
    recordPlayerFleet("listener.player_fleet_reached", fleet, "reach");
  }

  private void recordMarket(
      String eventType, MarketAPI market, boolean signalEligible, String stage) {
    if (journal == null || market == null) {
      return;
    }
    try {
      ClockValue clock = currentClock();
      if (clock == null) {
        return;
      }
      String marketId = optional(market.getId());
      String factionId = optional(market.getFactionId());
      String eventId =
          eventType + ":" + clock.timestamp + ":" + shortHash(marketId, factionId, stage);
      record(
          clock.gameDay,
          signalEligible,
          new GamePublicEventObservation(
              eventType,
              eventId,
              signalEligible ? "signal_attention" : "diagnostic",
              marketId,
              factionId,
              Collections.<String>emptyList()));
    } catch (RuntimeException | LinkageError failure) {
      logFailure(eventType, failure);
    }
  }

  private void recordPlayerFleet(String eventType, CampaignFleetAPI fleet, String stage) {
    if (journal == null || fleet == null) {
      return;
    }
    try {
      if (!fleet.isPlayerFleet()) {
        return;
      }
      ClockValue clock = currentClock();
      if (clock == null) {
        return;
      }
      String factionId = fleet.getFaction() == null ? "" : optional(fleet.getFaction().getId());
      String eventId =
          eventType
              + ":"
              + clock.timestamp
              + ":"
              + shortHash(optional(fleet.getId()), factionId, stage);
      record(
          clock.gameDay,
          false,
          new GamePublicEventObservation(
              eventType, eventId, "diagnostic", "", factionId, Collections.<String>emptyList()));
    } catch (RuntimeException | LinkageError failure) {
      logFailure(eventType, failure);
    }
  }

  private void record(
      long gameDay, boolean signalEligible, GamePublicEventObservation observation) {
    if (journal == null || !journal.record(gameDay, signalEligible, observation)) {
      return;
    }
    SectorBourseDiagnosticLog.developer(
        LOG,
        "SXB-CAMPAIGN-LISTENER",
        "e="
            + observation.eventType()
            + ";d="
            + gameDay
            + ";s="
            + (signalEligible ? '1' : '0')
            + ";m="
            + compactIdentity(observation.marketId())
            + ";f="
            + compactIdentity(observation.factionId()));
  }

  private static Set<String> nonPlayerFactions(BattleAPI battle) {
    Set<String> result = new TreeSet<String>();
    List<CampaignFleetAPI> snapshots = battle.getSnapshotBothSides();
    if (snapshots != null) {
      for (CampaignFleetAPI fleet : snapshots) {
        addNonPlayerFaction(result, fleet);
      }
    }
    if (result.isEmpty()) {
      List<CampaignFleetAPI> live = battle.getBothSides();
      if (live != null) {
        for (CampaignFleetAPI fleet : live) {
          addNonPlayerFaction(result, fleet);
        }
      }
    }
    return result;
  }

  private static void addNonPlayerFaction(Set<String> result, CampaignFleetAPI fleet) {
    if (fleet == null || fleet.isPlayerFleet() || fleet.getFaction() == null) {
      return;
    }
    String factionId = optional(fleet.getFaction().getId());
    if (!factionId.isEmpty()) {
      result.add(factionId);
    }
  }

  private static ClockValue currentClock() {
    try {
      if (Global.getSector() == null || Global.getSector().getClock() == null) {
        return null;
      }
      CampaignClockAPI clock = Global.getSector().getClock();
      return new ClockValue(StarsectorCampaignTime.gameDay(clock), clock.getTimestamp());
    } catch (RuntimeException | LinkageError failure) {
      return null;
    }
  }

  private static float finite(float value) {
    return Float.isFinite(value) ? value : 0f;
  }

  private static String optional(String value) {
    return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
  }

  private static String compactIdentity(String value) {
    return value == null || value.isEmpty() ? "-" : shortHash(value);
  }

  private static String shortHash(String... values) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      update(digest, "SXB_CAMPAIGN_LISTENER_EVENT_V1");
      for (String value : values) {
        update(digest, value == null ? "" : value);
      }
      byte[] encoded = digest.digest();
      StringBuilder result = new StringBuilder(16);
      final char[] hex = "0123456789abcdef".toCharArray();
      for (int index = 0; index < 8; index++) {
        int value = encoded[index] & 0xff;
        result.append(hex[value >>> 4]).append(hex[value & 0x0f]);
      }
      return result.toString();
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }

  private static void update(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }

  private static void logFailure(String context, Throwable failure) {
    SectorBourseDiagnosticLog.warn(LOG, "SXB-CAMPAIGN-LISTENER-FAIL", context, failure);
  }

  private static final class ClockValue {
    private final long gameDay;
    private final long timestamp;

    private ClockValue(long gameDay, long timestamp) {
      this.gameDay = gameDay;
      this.timestamp = timestamp;
    }
  }
}
