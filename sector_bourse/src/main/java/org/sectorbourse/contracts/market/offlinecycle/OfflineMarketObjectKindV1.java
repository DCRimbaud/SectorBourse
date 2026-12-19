// 离线市场对象种类的稳定机器可读枚举，覆盖 Stage 2A 基础对象与 Stage 2B 离线日循环对象。
// 枚举值用于哈希验证结果与诊断中的对象种类标识，名称即 ABI，不得重命名或重排语义。

package org.sectorbourse.contracts.market.offlinecycle;

/** 用于离线市场合约与诊断的稳定、机器可读的种类。 */
public enum OfflineMarketObjectKindV1 {
  /** 金融工具规格对象。 */
  INSTRUMENT_SPEC,

  /** 市场基础快照对象。 */
  MARKET_BASE_SNAPSHOT,

  /** 参与者开盘输入对象。 */
  PARTICIPANT_OPEN_INPUT,

  /** 参与者流动性输入对象。 */
  PARTICIPANT_LIQUIDITY_INPUT,

  /** 冲击状态对象。 */
  IMPACT_STATE,

  /** 流动性快照对象。 */
  LIQUIDITY_SNAPSHOT,

  /** 流动性日状态对象。 */
  LIQUIDITY_DAY_STATE,

  /** 离线测试夹具来源对象。 */
  OFFLINE_FIXTURE_PROVENANCE,

  /** 发行人、上市与金融工具身份投影对象。 */
  ISSUER_INSTRUMENT_IDENTITY_PROJECTION,

  /** 离线 tick 策略对象。 */
  OFFLINE_TICK_POLICY,

  /** 离线市场日开盘输入对象。 */
  OFFLINE_MARKET_DAY_OPEN_INPUT,

  /** 离线市场 tick 输入对象。 */
  OFFLINE_MARKET_TICK_INPUT,

  /** 离线市场日收盘输入对象。 */
  OFFLINE_MARKET_DAY_CLOSE_INPUT,

  /** 离线市场日开盘命令对象。 */
  OFFLINE_MARKET_DAY_OPEN_COMMAND,

  /** 离线市场 tick 命令对象。 */
  OFFLINE_MARKET_TICK_COMMAND,

  /** 离线市场日收盘命令对象。 */
  OFFLINE_MARKET_DAY_CLOSE_COMMAND,

  /** 离线市场开盘上下文对象。 */
  OFFLINE_MARKET_OPEN_CONTEXT,

  /** 离线市场日汇总对象。 */
  OFFLINE_MARKET_DAY_SUMMARY,

  /** 离线市场提交头对象。 */
  OFFLINE_MARKET_COMMIT_HEADER,

  /** 离线市场命令回执对象。 */
  OFFLINE_MARKET_COMMAND_RECEIPT,

  /** 离线市场幂等条目对象。 */
  OFFLINE_MARKET_IDEMPOTENCY_ENTRY,

  /** 离线市场幂等索引对象。 */
  OFFLINE_MARKET_IDEMPOTENCY_INDEX,

  /** 离线市场根对象。 */
  OFFLINE_MARKET_ROOT,

  /** 离线市场候选对象。 */
  OFFLINE_MARKET_CANDIDATE,

  /** 离线市场根发布请求对象。 */
  OFFLINE_MARKET_ROOT_PUBLISH_REQUEST
}
