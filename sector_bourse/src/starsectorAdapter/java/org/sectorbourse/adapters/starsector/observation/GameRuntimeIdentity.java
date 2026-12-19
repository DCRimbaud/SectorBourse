/*
 * 职责：保存一次战役观察所需的游戏版本、日期、玩家、阵营、种子和难度身份。
 * 边界：所有文本必须非空；只用于来源和快照身份，不提供替代游戏状态的第二权威。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.util.Objects;

/**
 * 从 Starsector 公共 API 捕获的不可变战役身份。
 *
 * <p>只保留用于来源诊断和快照身份的文本，不持有游戏对象。所有文本必须在观察阶段可读取；字段为空即视为 API 边界损坏，不推测替代值。
 */
public final class GameRuntimeIdentity {
  /** 当前游戏版本字符串。 */
  private final String gameVersion;

  /** 当前战役日期展示文本。 */
  private final String gameDate;

  /** 玩家名称。 */
  private final String playerName;

  /** 玩家阵营标识。 */
  private final String playerFaction;

  /** 战役种子文本。 */
  private final String campaignSeed;

  /** 当前难度标识。 */
  private final String difficulty;

  /** 当前战役是否启用铁人模式。 */
  private final boolean ironMode;

  /** 所有文本字段均要求非空；ironMode 保留游戏当前铁人模式标志。 */
  public GameRuntimeIdentity(
      String gameVersion,
      String gameDate,
      String playerName,
      String playerFaction,
      String campaignSeed,
      String difficulty,
      boolean ironMode) {
    this.gameVersion = Objects.requireNonNull(gameVersion, "gameVersion");
    this.gameDate = Objects.requireNonNull(gameDate, "gameDate");
    this.playerName = Objects.requireNonNull(playerName, "playerName");
    this.playerFaction = Objects.requireNonNull(playerFaction, "playerFaction");
    this.campaignSeed = Objects.requireNonNull(campaignSeed, "campaignSeed");
    this.difficulty = Objects.requireNonNull(difficulty, "difficulty");
    this.ironMode = ironMode;
  }

  public String gameVersion() {
    return gameVersion;
  }

  public String gameDate() {
    return gameDate;
  }

  public String playerName() {
    return playerName;
  }

  public String playerFaction() {
    return playerFaction;
  }

  public String campaignSeed() {
    return campaignSeed;
  }

  public String difficulty() {
    return difficulty;
  }

  public boolean ironMode() {
    return ironMode;
  }
}
