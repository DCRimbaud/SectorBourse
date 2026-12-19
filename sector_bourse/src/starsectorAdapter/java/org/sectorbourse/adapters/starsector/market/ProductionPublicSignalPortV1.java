/*
 * 文件职责：定义游戏经济观察向公司标的公开信号批次的只读映射边界。
 * 线程：由战役主线程调用，返回不可变批次映射。
 * 失败语义：实现必须跳过不可读来源并保持稳定排序，不得发布半对象。
 */
package org.sectorbourse.adapters.starsector.market;

import com.fs.starfarer.api.campaign.SectorAPI;
import java.util.Map;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;

/** 生产公开事实到公司标的市场信号的窄端口。 */
public interface ProductionPublicSignalPortV1 {
  /**
   * 返回按标的 ID 索引的不可变公开信号批次。
   *
   * @param economy 当前不可变经济快照
   * @param projections 当前公司投影
   * @param sector 当前战役入口，仅用于读取结构化公开事件
   * @param gameDay 当前非负游戏日
   * @return 只包含存在真实公开证据的标的
   */
  Map<String, PublicMarketSignalBatchV1> observe(
      SectorAPI sector,
      GameEconomySnapshot economy,
      EconomyCompanyProjectionBatchV1 projections,
      long gameDay);
}
