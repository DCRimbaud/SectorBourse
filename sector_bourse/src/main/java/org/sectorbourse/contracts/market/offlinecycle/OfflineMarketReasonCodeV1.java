// 离线市场校验与命令结果的稳定机器可读原因码枚举，覆盖版本/字段/哈希不匹配、身份冲突、日与 tick 游标、幂等与根围栏、DAG 完整性等失败类别。
// 枚举名是跨进程诊断与持久化的 ABI，新增值只能追加，不得重命名或删除既有值。

package org.sectorbourse.contracts.market.offlinecycle;

/** 为离线市场校验和命令结果提供稳定的机器可读原因。 */
public enum OfflineMarketReasonCodeV1 {
  /** 不支持该模式版本。 */
  INVALID_SCHEMA_VERSION,

  /** 不支持该规范编码版本。 */
  INVALID_CANONICAL_ENCODING_VERSION,

  /** 必需字段或关系无效。 */
  INVALID_FIELD,

  /** 哈希引用格式错误或以其他方式无效。 */
  INVALID_HASH_REF,

  /** 存储对象的哈希与其规范重算结果不相等。 */
  HASH_MISMATCH,

  /** 根发布请求的哈希与其规范重算结果不相等。 */
  PUBLISH_REQUEST_HASH_MISMATCH,

  /** 测试数据未标记为非生产环境的离线数据。 */
  NON_PRODUCTION_FIXTURE_REQUIRED,

  /** 参与者数据质量不是受支持的枚举值。 */
  DATA_QUALITY_INVALID_ENUM,

  /** 工具、发行人、上市或证券标识不一致。 */
  INSTRUMENT_IDENTITY_MISMATCH,

  /** 上市标识绑定到相互冲突的工具。 */
  LISTING_IDENTITY_CONFLICT,

  /** 在新发行人下复用上市需要新的工具。 */
  ISSUER_REBIND_REQUIRES_NEW_INSTRUMENT,

  /** 某标识种类被用作不同范围的替代。 */
  IDENTITY_SCOPE_CONFLATION,

  /** 工具生命周期不处于活跃状态。 */
  INSTRUMENT_STATUS_NOT_ACTIVE,

  /** 该命令属于另一次离线运行。 */
  RUN_SCOPE_MISMATCH,

  /** 开盘上下文与保留的根上下文不同。 */
  OPEN_CONTEXT_MISMATCH,

  /** tick 策略与开盘上下文保留的策略不同。 */
  POLICY_CONTEXT_MISMATCH,

  /** 测试数据来源与保留的开盘上下文不同。 */
  FIXTURE_PROVENANCE_MISMATCH,

  /** 请求的策略无法解析。 */
  POLICY_NOT_FOUND,

  /** 请求的策略版本与解析出的策略不匹配。 */
  POLICY_VERSION_MISMATCH,

  /** 外部时钟日期与命令日期不同。 */
  CLOCK_DAY_MISMATCH,

  /** 外部时钟 tick 与预期游标不同。 */
  CLOCK_TICK_MISMATCH,

  /** 日开盘命令指向已开盘的日期。 */
  DAY_ALREADY_OPEN,

  /** tick 或收盘命令要求日期处于开盘状态。 */
  DAY_NOT_OPEN,

  /** 日期标识不是下一个连续的市场交易日。 */
  DAY_SEQUENCE_GAP,

  /** 当前日期的所有有序 tick 均已处理完毕。 */
  DAY_TICKS_EXHAUSTED,

  /** tick 命令未指向下一个游标。 */
  TICK_OUT_OF_ORDER,

  /** 日状态、收盘或事件游标与其预期值不匹配。 */
  CURSOR_MISMATCH,

  /** 在所有必需 tick 完成之前发出了日收盘命令。 */
  DAY_CLOSE_BEFORE_ALL_TICKS,

  /** 后续日期需要前一个已收盘日期的摘要。 */
  PREVIOUS_DAY_SUMMARY_REQUIRED,

  /** 前一个已收盘日期的摘要与预期历史不匹配。 */
  PREVIOUS_DAY_SUMMARY_MISMATCH,

  /** 市场基础快照未引用所需的前一个基础快照。 */
  PREVIOUS_BASE_HASH_MISMATCH,

  /** 参与者输入未引用所需的前一个流动性快照。 */
  PREVIOUS_LIQUIDITY_HASH_MISMATCH,

  /** tick 或上下文未使用已提交的开盘基础快照。 */
  OPEN_BASE_MISMATCH,

  /** 代、日期、tick 或工具范围字段不一致。 */
  GENERATION_DAY_MISMATCH,

  /** 日摘要字段未引用其预期的实际子对象。 */
  SUMMARY_REFERENCE_MISMATCH,

  /** 日摘要序列不连续。 */
  SUMMARY_SEQUENCE_MISMATCH,

  /** 零玩家 MVS 候选包含成交或压力证据。 */
  ZERO_PLAYER_FILL_VIOLATION,

  /** 业务输入键被复用且输入哈希不同。 */
  BUSINESS_INPUT_KEY_CONFLICT,

  /** 请求键被复用且载荷不同。 */
  REQUEST_KEY_PAYLOAD_CONFLICT,

  /** 固定容量的幂等索引已耗尽。 */
  IDEMPOTENCY_CAPACITY_EXHAUSTED,

  /** 幂等索引序列与根序列不匹配。 */
  IDEMPOTENCY_SEQUENCE_MISMATCH,

  /** 预期的根序列与仓库状态不匹配。 */
  EXPECTED_ROOT_SEQUENCE_CONFLICT,

  /** 命令指向的根序列不是当前序列。 */
  ROOT_SEQUENCE_CONFLICT,

  /** 非空仓库需要预期的根哈希。 */
  ROOT_HASH_REQUIRED,

  /** 预期的根哈希与当前根哈希不同。 */
  ROOT_HASH_CONFLICT,

  /** 提交标识被复用于不同的候选。 */
  COMMIT_ID_CONFLICT,

  /** 候选哈希与先前已提交的候选标识不同。 */
  CANDIDATE_HASH_CONFLICT,

  /** 发布预期与正在发布的候选不匹配。 */
  PUBLISH_EXPECTATION_MISMATCH,

  /** tick 策略超出每日支持的最大 tick 数。 */
  TICKS_PER_DAY_EXCEEDS_MAX,

  /** 固定大小数组超出其支持的最大长度。 */
  ARRAY_SIZE_EXCEEDED,

  /** 存在或必需的哈希使用了全零创世哨兵值。 */
  NON_GENESIS_HASH_REQUIRED,

  /** 被引用的子对象在候选图中不存在。 */
  DAG_CHILD_MISSING,

  /** 相同的对象种类和哈希解析为相互冲突的对象。 */
  DAG_DUPLICATE_OBJECT,

  /** 对象图中包含引用环。 */
  DAG_REFERENCE_CYCLE,

  /** 某引用解析为来自错误规范域的值。 */
  DAG_WRONG_DOMAIN,

  /** 已发布的根违反了精确根不变式。 */
  ROOT_INVARIANT_VIOLATION,

  /** 运行时协调器已进入故障状态，必须重新加载仓库。 */
  COORDINATOR_FAULTED_RELOAD_REQUIRED,

  /** 在预期业务校验之外发生了内部不变式失败。 */
  INTERNAL_INVARIANT_FAILURE
}
