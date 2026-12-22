/*
 * 文件职责：加载唯一 Rust DLL，在业务调用前完成 ABI 40 握手，并提供有界值型 live/shadow 入口。
 * 关键输入输出：DLL 绝对路径与 UTF-8 JSON/direct-buffer 输入；稳定 ProbeResult、响应长度和错误码。
 * 边界与线程：Java 对象不跨越原生边界，不长期持有 Rust 指针；live handle 仅接受 owner 线程调用。
 * ABI 边界：仅暴露仍由当前客户端使用的缓冲操作；ABI126 承载无状态 NPC equity bootstrap 计划与策略读取，
 * ABI127/128 承载钱包信用额度策略，ABI129 承载玩家运行时设置归一，ABI130 承载开局配置冻结与规范编解码，
 * ABI131 承载公开市场信号来源的无状态批次投影，ABI132/133 承载公开事件事实持久写入与窗口读取，
 * ABI134 承载现金订单票据到完整订单命令的无状态构造，ABI135 承载图表基础算法，
 * ABI136 承载图表周期、视口、覆盖层与渲染序列投影，ABI137 承载参与者市场日初 bootstrap 编排，
 * ABI138 承载经济分类流水线与公司日观察装配，ABI139 承载生产公开信号来源组合，
 * ABI140 承载玩家只读诊断命令解析、用法、报告与紧凑失败摘要渲染，ABI141 承载参与者派生 tick 投影，
 * ABI142 承载行情周期参数投影，ABI143 承载订单数量规则，ABI144-147 承载会话诊断句柄打开、故障捕获、
 * 显式恢复刷盘与关闭。
 * 失败语义：加载、符号或 ABI 不匹配时显式失败；缓冲不足只允许一次受控扩容重试。
 * 已知风险：真实 DLL/游戏进程行为仍由 native probe 和目标环境验证，Java 单测不能替代。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Optional;
import org.apache.log4j.Logger;
import org.sectorbourse.diagnostics.DiagnosticCommandV1;
import org.sectorbourse.modules.participant.ParticipantMarketBootstrapTransportV1;
import org.sectorbourse.ui.PriceChartCalculationTransportV1;
import org.sectorbourse.ui.PriceChartProjectionTransportV1;

/** 单 Sector Bourse Rust DLL 的进程内加载器与 ABI 握手入口。 */
public final class SectorBourseNativeBridge {
  /** Java 适配器期望的原生 ABI 版本。 */
  public static final int EXPECTED_ABI_VERSION = 40;

  /** 两个 value-only shadow 入口接受的最大 UTF-8 字节数。 */
  public static final int MAX_SHADOW_JSON_UTF8_BYTES = 8 * 1024 * 1024;

  /** 单个 stateful shadow 请求接受的最大 UTF-8 字节数。 */
  public static final int MAX_STATEFUL_JSON_UTF8_BYTES = 1024 * 1024;

  /** 单个 direct-buffer stateful 响应接受的最大 UTF-8 字节数。 */
  public static final int MAX_STATEFUL_RESPONSE_UTF8_BYTES = 16 * 1024 * 1024;

  /** 单个 live-runtime initialize/restore/command 请求接受的最大 UTF-8 字节数。 */
  public static final int MAX_LIVE_RUNTIME_JSON_UTF8_BYTES = 96 * 1024 * 1024;

  /** 单个 live-runtime 响应包接受的最大 UTF-8 字节数。 */
  public static final int MAX_LIVE_RUNTIME_RESPONSE_UTF8_BYTES = 192 * 1024 * 1024;

  /** canonical 产品目录允许的最大 UTF-8 字节数。 */
  public static final int MAX_PRODUCT_CATALOG_JSON_UTF8_BYTES = 16 * 1024 * 1024;

  /** canonical 商品报价快照允许的最大 UTF-8 字节数。 */
  public static final int MAX_PRODUCT_QUOTE_JSON_UTF8_BYTES = 64 * 1024 * 1024;

  /** DirectByteBuffer 只保留小请求/响应；超大快照不长期占用线程本地内存。 */
  private static final int MAX_REUSABLE_DIRECT_BUFFER_BYTES = 1024 * 1024;

  /** canonical 基金 runtime 快照允许的最大 UTF-8 字节数。 */
  public static final int MAX_FUND_RUNTIME_JSON_UTF8_BYTES = 64 * 1024 * 1024;

  /** canonical 分红 runtime 快照允许的最大 UTF-8 字节数。 */
  public static final int MAX_DIVIDEND_RUNTIME_JSON_UTF8_BYTES = 64 * 1024 * 1024;

  private static final int BUFFER_STATUS_INVALID_BUFFER = -1;
  private static final int BUFFER_STATUS_INVALID_REQUEST = -2;
  private static final int BUFFER_STATUS_RESPONSE_TOO_SMALL = -3;
  private static final int BUFFER_STATUS_INVALID_OPERATION = -4;
  private static final int BUFFER_STATUS_RESPONSE_TOO_LARGE = -5;
  private static final int BUFFER_OPERATION_CREATE = 0;
  private static final int BUFFER_OPERATION_OPEN = 1;
  private static final int BUFFER_OPERATION_COMMAND = 2;
  private static final int BUFFER_OPERATION_SAVE = 3;
  private static final int BUFFER_OPERATION_SNAPSHOT = 4;
  private static final int BUFFER_OPERATION_CLOSE = 5;
  private static final int LIVE_OPERATION_INITIALIZE = 0;
  private static final int LIVE_OPERATION_RESTORE = 1;
  private static final int LIVE_OPERATION_PREVIEW = 2;
  private static final int LIVE_OPERATION_SUBMIT = 3;
  private static final int LIVE_OPERATION_CANCEL = 4;
  private static final int LIVE_OPERATION_SNAPSHOT = 7;
  private static final int LIVE_OPERATION_CLOSE = 8;
  private static final int LIVE_OPERATION_READ_VIEW = 9;
  private static final int LIVE_OPERATION_READ_RISK = 10;

  /** 完整账户快照操作号。 */
  public static final int LIVE_OPERATION_ACCOUNT_SNAPSHOT = 11;

  /** 完整订单快照操作号。 */
  public static final int LIVE_OPERATION_ORDER_SNAPSHOT = 12;

  /** 外部钱包账本交易提交操作号。 */
  public static final int LIVE_OPERATION_COMMIT_LEDGER = 13;

  /** 全量 NPC 现金股票终止结算操作号。 */
  public static final int LIVE_OPERATION_SETTLE_TERMINATION = 14;

  /** 按幂等键或交易身份读取持久化终止回执。 */
  public static final int LIVE_OPERATION_READ_TERMINATION_RECEIPT = 15;

  /** 为账户预留影子保证金容量。 */
  public static final int LIVE_OPERATION_RESERVE_MARGIN_CAPACITY = 16;

  /** 结算影子保证金容量预占。 */
  public static final int LIVE_OPERATION_SETTLE_MARGIN_CAPACITY = 17;

  /** 预览一笔保证金多头订单。 */
  public static final int LIVE_OPERATION_PREVIEW_MARGIN_LONG = 18;

  /** 提交一笔保证金多头订单。 */
  public static final int LIVE_OPERATION_SUBMIT_MARGIN_LONG = 19;

  /** 读取股票借券池和合同视图。 */
  public static final int LIVE_OPERATION_READ_BORROW_POOLS = 20;

  /** 预览股票空头开仓经济条件。 */
  public static final int LIVE_OPERATION_PREVIEW_OPEN_SHORT = 21;

  /** 提交股票空头开仓委托。 */
  public static final int LIVE_OPERATION_SUBMIT_OPEN_SHORT = 22;

  /** 预览股票空头买入回补。 */
  public static final int LIVE_OPERATION_PREVIEW_CLOSE_SHORT = 23;

  /** 提交股票空头买入回补委托。 */
  public static final int LIVE_OPERATION_SUBMIT_CLOSE_SHORT = 24;

  /** 召回一个账户的借券合同。 */
  public static final int LIVE_OPERATION_RECALL_BORROW = 25;

  /** 执行一个已到期召回合同的强制买券。 */
  public static final int LIVE_OPERATION_EXECUTE_BUY_IN = 26;

  /** 为一个活动借券合同计提当前游戏日费用。 */
  public static final int LIVE_OPERATION_ACCRUE_BORROW_FEE = 27;

  /** 使用自由现金偿还无担保债务。 */
  public static final int LIVE_OPERATION_REPAY_DEBT = 28;

  /** 安装或替换 canonical 产品目录。 */
  public static final int LIVE_OPERATION_INSTALL_PRODUCT_CATALOG = 29;

  /** 读取当前 canonical 产品目录。 */
  public static final int LIVE_OPERATION_READ_PRODUCT_CATALOG = 30;

  /** 应用一组 EconomyAPI 商品观测并增量更新产品目录。 */
  public static final int LIVE_OPERATION_OBSERVE_PRODUCT_CATALOG = 31;

  /** 替换产品目录中的综合、行业和势力只读指数定义。 */
  public static final int LIVE_OPERATION_REPLACE_PRODUCT_INDICES = 32;

  /** 读取当前商品主力合约的只读派生视图。 */
  public static final int LIVE_OPERATION_READ_CURRENT_COMMODITY_CONTRACTS = 33;

  /** 应用一批公共 EconomyAPI 商品公开报价观测。 */
  public static final int LIVE_OPERATION_OBSERVE_PRODUCT_QUOTES = 34;

  /** 读取商品最新报价和有界日线视图。 */
  public static final int LIVE_OPERATION_READ_PRODUCT_QUOTES = 35;

  /** 从 HISTORY 安装 canonical 商品报价快照。 */
  public static final int LIVE_OPERATION_INSTALL_PRODUCT_QUOTES = 36;

  /** 读取 canonical 商品报价快照供保存使用。 */
  public static final int LIVE_OPERATION_READ_PRODUCT_QUOTE_SNAPSHOT = 37;

  /** 使用当前已提交股票报价计算产品目录指数水平。 */
  public static final int LIVE_OPERATION_READ_PRODUCT_INDEX_LEVELS = 38;

  /** 执行基金领域命令。 */
  public static final int LIVE_OPERATION_FUND_COMMAND = 39;

  /** 读取 canonical 基金 runtime 快照供保存。 */
  public static final int LIVE_OPERATION_READ_FUND_SNAPSHOT = 40;

  /** 读取基金定义、订单和生命周期视图。 */
  public static final int LIVE_OPERATION_READ_FUND_VIEW = 41;

  /** 执行 NPC 分红 runtime 命令。 */
  public static final int LIVE_OPERATION_DIVIDEND_COMMAND = 42;

  /** 读取 canonical NPC 分红 runtime 快照供保存。 */
  public static final int LIVE_OPERATION_READ_DIVIDEND_SNAPSHOT = 43;

  /** 读取 NPC 分红公告、claim、支付回执和支付批次。 */
  public static final int LIVE_OPERATION_READ_DIVIDEND_VIEW = 44;

  /** 预览一笔商品现金 LONG 开仓或平仓。 */
  public static final int LIVE_OPERATION_PREVIEW_COMMODITY_ORDER = 45;

  /** 开立一笔商品现金 LONG 仓位。 */
  public static final int LIVE_OPERATION_OPEN_COMMODITY_POSITION = 46;

  /** 按 FIFO 平掉一笔商品现金 LONG 仓位。 */
  public static final int LIVE_OPERATION_CLOSE_COMMODITY_POSITION = 47;

  /** 使用 handle 当前已提交报价标记一组商品合约。 */
  public static final int LIVE_OPERATION_MARK_COMMODITY_CONTRACTS = 48;

  /** 使用认证最终报价结算一个到期商品合约的全部账户。 */
  public static final int LIVE_OPERATION_SETTLE_COMMODITY_EXPIRY = 49;

  /** 读取商品持仓、到期记录和公开 mark 视图。 */
  public static final int LIVE_OPERATION_READ_COMMODITY_BOOK = 50;

  public static final int LIVE_OPERATION_READ_OFFICIAL_CLOSE_HISTORY = 51;

  /** 读取各工具当前日消耗的轻量只读投影。 */
  public static final int LIVE_OPERATION_READ_DAY_CONSUMED = 52;

  /** 已移除的外部报价写入口；保留 ABI53 编号并始终失败关闭。 */
  public static final int LIVE_OPERATION_SET_EXTERNAL_QUOTES = 53;

  /** 查询指定账户是否已提交某笔账本交易。 */
  public static final int LIVE_OPERATION_HAS_COMMITTED_TRANSACTION = 54;

  /** 已移除的推进并安装外部报价入口；保留 ABI55 编号并始终失败关闭。 */
  public static final int LIVE_OPERATION_ADVANCE_AND_SET_EXTERNAL_QUOTES = 55;

  /** 无状态重键公司目录 HISTORY 全量子载荷。 */
  public static final int LIVE_OPERATION_REKEY_COMPANY_CATALOG_HISTORY = 56;

  /** 在 live handle 栅栏内计算公司财务投影与估值缺口。 */
  public static final int LIVE_OPERATION_READ_COMPANY_VALUATION = 57;

  /** 无状态计算一个正价格向基本面锚的一步收敛。 */
  public static final int LIVE_OPERATION_CONVERGE_FUNDAMENTAL_PRICE = 58;

  /** 从 committed 价格样本选择市场周期参考价。 */
  public static final int LIVE_OPERATION_PROJECT_MARKET_PERIOD_RETURN_REFERENCE = 61;

  /** 规范化解析涨跌配色配置。 */
  public static final int LIVE_OPERATION_PARSE_PRICE_DIRECTION_COLOR_CONVENTION = 62;

  /** 格式化显示用信用点金额。 */
  public static final int LIVE_OPERATION_FORMAT_CREDIT_AMOUNT = 63;

  /** 投影尚未被生命周期身份代表的公开公司目录候选。 */
  public static final int LIVE_OPERATION_PROJECT_COMPANY_CATALOG_CANDIDATES = 64;

  /** 投影已提交参与者上下文的归因只读视图。 */
  public static final int LIVE_OPERATION_PROJECT_PARTICIPANT_ATTRIBUTION = 65;

  /** 从封闭风险快照估算单标的硬性强平价格。 */
  public static final int LIVE_OPERATION_ESTIMATE_STOCK_LIQUIDATION_PRICE = 66;

  /** 从已提交持仓批次汇总指定标的的整仓可卖多头数量。 */
  public static final int LIVE_OPERATION_PROJECT_CASH_SELLABLE_QUANTITY = 67;

  /** 把按股汇总成本换算为玩家可读的平均价格文本。 */
  public static final int LIVE_OPERATION_FORMAT_HOLDING_AVERAGE_COST = 68;

  /** 把已提交库存压力投影为下一开日原始/整基点变化。 */
  public static final int LIVE_OPERATION_PROJECT_PLAYER_MARKET_IMPACT = 69;

  /** 计算开盘日流动性预算和初始双边报价。 */
  public static final int LIVE_OPERATION_CALCULATE_MARKET_LIQUIDITY_BOOTSTRAP = 70;

  /** 精确解析玩家输入的信用点、数量、价格和百分比。 */
  public static final int LIVE_OPERATION_PARSE_PLAYER_NUMERIC_INPUT = 71;

  /** 把市场级财务总量按稳定余数分摊到行业值列表。 */
  public static final int LIVE_OPERATION_ALLOCATE_ECONOMY_METRIC = 72;

  /** 把行情观察周期映射为读取 committed 历史所需的样本预算。 */
  public static final int LIVE_OPERATION_PROJECT_MARKET_PERFORMANCE_PERIOD = 73;

  /** 把周期收益状态和参考价投影为稳定 changePpm。 */
  public static final int LIVE_OPERATION_PROJECT_MARKET_RETURN_PRESENTATION = 74;

  /** 计算公司目录公开主体资格与稳定分组键。 */
  public static final int LIVE_OPERATION_PROJECT_COMPANY_CATALOG_ELIGIBILITY = 75;

  /** 投影风险、市场和订单生命周期事件时间线。 */
  public static final int LIVE_OPERATION_PROJECT_RISK_EVENT_TIMELINE = 77;

  /** 投影公司当前市场条件资讯行。 */
  public static final int LIVE_OPERATION_PROJECT_COMPANY_CONDITION_NEWS_ROWS = 78;

  /** 投影公司公开资讯流并合并历史档案。 */
  public static final int LIVE_OPERATION_PROJECT_COMPANY_NEWS_FEED = 79;

  /** 投影玩家分红页状态、公告排序和支付项。 */
  public static final int LIVE_OPERATION_PROJECT_DIVIDEND_UI = 80;

  /** 过滤原始分红 runtime 视图为玩家 UI 视图。 */
  public static final int LIVE_OPERATION_PROJECT_DIVIDEND_UI_VIEW = 81;

  /** 投影 K 线交易悬浮卡的 FIFO 往返摘要。 */
  public static final int LIVE_OPERATION_PROJECT_PRICE_CHART_TRADE_SUMMARY = 82;

  /** 把公开市场信号批次解释为参与者事件。 */
  public static final int LIVE_OPERATION_INTERPRET_PUBLIC_MARKET_SIGNAL = 83;

  /** 归一终端显示配置的默认值、范围和回退策略。 */
  public static final int LIVE_OPERATION_RESOLVE_TERMINAL_DISPLAY_SETTINGS = 84;

  /** 归一单条终端验收检查项。 */
  public static final int LIVE_OPERATION_NORMALIZE_TERMINAL_ACCEPTANCE_CHECK = 85;

  /** 投影完整终端验收摘要、计数和报告 JSON。 */
  public static final int LIVE_OPERATION_PROJECT_TERMINAL_ACCEPTANCE_REPORT = 86;

  /** 从已提交账户、持仓和市场事实投影闭合股票风险结果。 */
  public static final int LIVE_OPERATION_EVALUATE_COMMITTED_STOCK_RISK = 87;

  /** 以无状态规则快照分类经济行业观察。 */
  public static final int LIVE_OPERATION_CLASSIFY_ECONOMY_SECTORS = 88;

  /** 从公司生命周期与策略规划产品指数定义替换体。 */
  public static final int LIVE_OPERATION_PLAN_PRODUCT_INDEX_DEFINITIONS = 90;

  /** 将完整参与者交易日的有序条目聚合为下一日策略状态。 */
  public static final int LIVE_OPERATION_ACCUMULATE_PARTICIPANT_DAY = 93;

  /** 从已观测游戏钱包生成新战役期初交易与组合 journal。 */
  public static final int LIVE_OPERATION_PREPARE_OPENING_BALANCE_BOOTSTRAP = 94;

  /** 从开盘参与度、状态、策略和可选事件投影单个参与者 tick。 */
  public static final int LIVE_OPERATION_PROJECT_PARTICIPANT_FLOW = 95;

  /** 公司生命周期命令操作号。 */
  public static final int LIVE_OPERATION_COMPANY_LIFECYCLE_COMMAND = 100;

  /** 公司生命周期快照读取操作号。 */
  public static final int LIVE_OPERATION_READ_COMPANY_LIFECYCLE_SNAPSHOT = 101;

  /** 经济公司投影、政策哈希、目录优选与公司工具链接操作号。 */
  public static final int LIVE_OPERATION_PROJECT_ECONOMY_COMPANY = 102;

  /** 计算下一市场 tick 的 clean mark、bid 和 ask 操作号。 */
  public static final int LIVE_OPERATION_TRANSITION_MARKET_PRICE = 103;

  /** 计算市场开日参考价的 bid 和 ask 操作号。 */
  public static final int LIVE_OPERATION_CALCULATE_MARKET_DAY_OPEN_QUOTE = 104;

  /** 投影产业停产现金流暴露并计算差分重估的操作号。 */
  public static final int LIVE_OPERATION_EVALUATE_INDUSTRY_DISRUPTION_VALUATION = 106;

  /** 推进完整市场 lane 到下一 tick 或闭市的纯值转换操作号。 */
  public static final int LIVE_OPERATION_TRANSITION_MARKET_LANE = 107;

  /** 无状态成交冲击状态转移 ABI108。 */
  public static final int LIVE_OPERATION_TRANSITION_FILL_IMPACT = 108;

  /** 无状态成交后市场 lane 状态转移 ABI109。 */
  public static final int LIVE_OPERATION_TRANSITION_FILL_MARKET_STATE = 109;

  /** 无状态公司生命周期目录迁移 ABI110。 */
  public static final int LIVE_OPERATION_MIGRATE_COMPANY_CATALOG_LIFECYCLE = 110;

  /** 无状态多 lane 市场集合推进、闭市与次日开盘 ABI111。 */
  public static final int LIVE_OPERATION_TRANSITION_MARKET_LANE_SET = 111;

  // ABI112 ledger digest 槽位不再提供 Java bridge 常量或入口；原生调度对该操作码返回失败。

  /** 无状态 runtime 组件身份与单/多 lane 组合摘要 ABI113。 */
  public static final int LIVE_OPERATION_DERIVE_RUNTIME_COMPOSITION_IDENTITY = 113;

  /** 由宿主不可变输入创建 committed live handle 的 ABI114。 */
  public static final int LIVE_OPERATION_BOOTSTRAP_HOST_RUNTIME = 114;

  /** 从同一 committed observation 读取宿主视图的 ABI115。 */
  public static final int LIVE_OPERATION_READ_COMMITTED_HOST_VIEW = 115;

  /** 原子观察公司日并提交生命周期与停产基线的 ABI116。 */
  public static final int LIVE_OPERATION_OBSERVE_COMPANY_DAY = 116;

  /** 在单一 committed 市场 owner 上原子推进会话的 ABI117。 */
  public static final int LIVE_OPERATION_ADVANCE_MARKET_SESSION = 117;

  /** 对 committed 终止工作流执行一条原子写命令的 ABI118。 */
  public static final int LIVE_OPERATION_TERMINATION_COMMAND = 118;

  /** 读取 committed 终止摘要、完整快照和按身份查询结果的 ABI119。 */
  public static final int LIVE_OPERATION_READ_TERMINATION_STATE = 119;

  /** 将完整 committed 状态导出为单个 sector_bourse.save 不透明文本的 ABI120。 */
  public static final int LIVE_OPERATION_EXPORT_COMMITTED_SNAPSHOT = 120;

  /** 从 ABI120 导出的单个 SXB1 文本恢复新 committed handle 的 ABI121。 */
  public static final int LIVE_OPERATION_RESTORE_COMMITTED_SNAPSHOT = 121;

  /** 在同一 committed observation 下读取闭合市场、账户、公司、停产与新闻快照的 ABI122。 */
  public static final int LIVE_OPERATION_READ_HOST_RUNTIME_SNAPSHOT = 122;

  /** 以单条命令原子执行 NPC 终止事件、定价、计划、报价与结算的 ABI123。 */
  public static final int LIVE_OPERATION_EXECUTE_NPC_TERMINATION = 123;

  /** 从 Rust 持有价格历史分页读取早期与近期样本的 ABI124。 */
  public static final int LIVE_OPERATION_READ_HOST_RUNTIME_PRICE_HISTORY = 124;

  /** owner 线程钱包短事务准备、确认、显式补偿和状态读取的 ABI125。 */
  public static final int LIVE_OPERATION_WALLET_SHORT_TRANSACTION = 125;

  /** 无状态 NPC 股票 bootstrap 计划、fallback、估值政策与生命周期策略的 ABI126。 */
  public static final int LIVE_OPERATION_PLAN_NPC_EQUITY_BOOTSTRAP = 126;

  /** 无状态解析钱包信用额度策略的 ABI127。 */
  public static final int LIVE_OPERATION_RESOLVE_WALLET_CREDIT_LIMIT = 127;

  /** 无状态判定余额是否符合钱包信用额度策略的 ABI128。 */
  public static final int LIVE_OPERATION_EVALUATE_WALLET_CREDIT_LIMIT = 128;

  /** 无状态归一玩家运行时设置并返回逐项回退诊断的 ABI129。 */
  public static final int LIVE_OPERATION_RESOLVE_PLAYER_SETTINGS_POLICY = 129;

  /** 无状态冻结、规范编解码开局配置并核对估值政策的 ABI130。 */
  public static final int LIVE_OPERATION_CAMPAIGN_START_CONFIGURATION = 130;

  /** 无状态把经济快照、公司投影与公开事件合成为公开市场信号批次的 ABI131。 */
  public static final int LIVE_OPERATION_ADAPT_PUBLIC_MARKET_SIGNAL_SOURCES = 131;

  /** 原子写入公开事件事实的 ABI132。 */
  public static final int LIVE_OPERATION_RECORD_PUBLIC_EVENT = 132;

  /** 只读返回当前与前一游戏日公开事件窗口的 ABI133。 */
  public static final int LIVE_OPERATION_READ_PENDING_PUBLIC_EVENTS = 133;

  /** 无状态构造现金订单票据命令的 ABI134。 */
  public static final int LIVE_OPERATION_CREATE_CASH_ORDER_TICKET = 134;

  /** 无状态计算图表移动平均、MACD、KDJ、价格轴刻度与轴模型的 ABI135。 */
  public static final int LIVE_OPERATION_CALCULATE_PRICE_CHART = 135;

  /** 无状态计算图表周期、视口、覆盖层、事件标记与渲染序列的 ABI136。 */
  public static final int LIVE_OPERATION_CALCULATE_PRICE_CHART_PROJECTION = 136;

  /** 无状态编排参与者市场日初 bootstrap、流投影、冲突状态和上下文的 ABI137。 */
  public static final int LIVE_OPERATION_BOOTSTRAP_PARTICIPANT_MARKET_DAY = 137;

  /** 无状态完成经济分类、公司投影、覆盖集合与停产证据装配的 ABI138。 */
  public static final int LIVE_OPERATION_ASSEMBLE_ECONOMY_OBSERVATION = 138;

  /** 无状态组合管理事件、已持久化事件与经济投影的生产公开信号装配 ABI139。 */
  public static final int LIVE_OPERATION_ASSEMBLE_PRODUCTION_PUBLIC_MARKET_SIGNALS = 139;

  /** 无状态解析玩家诊断命令、返回用法、渲染报告与编码紧凑失败摘要的 ABI140。 */
  public static final int LIVE_OPERATION_RESOLVE_DIAGNOSTICS = 140;

  /** 无状态派生参与者模型 tick 投影、事件应用与闭合规范哈希的 ABI141。 */
  public static final int LIVE_OPERATION_PROJECT_PARTICIPANT_DERIVED_TICK = 141;

  /** 无状态投影行情周期回看窗口与 committed 历史样本预算的 ABI142。 */
  public static final int LIVE_OPERATION_PROJECT_MARKET_PERFORMANCE_PERIOD_PROFILE = 142;

  /** 无状态投影订单整数数量规则、现金买入预占与最大可买数量的 ABI143。 */
  public static final int LIVE_OPERATION_PROJECT_ORDER_TICKET_QUANTITY = 143;

  /** 打开 Campaign 会话独占诊断句柄的 ABI144。 */
  public static final int LIVE_OPERATION_OPEN_DIAGNOSTIC_SESSION = 144;

  /** 捕获 Java 宿主故障 incident 的 ABI145。 */
  public static final int LIVE_OPERATION_CAPTURE_DIAGNOSTIC_INCIDENT = 145;

  /** 恢复 incident store 并刷新 flight 快照的 ABI146。 */
  public static final int LIVE_OPERATION_FLUSH_DIAGNOSTIC_SESSION = 146;

  /** 关闭会话诊断句柄的 ABI147。 */
  public static final int LIVE_OPERATION_CLOSE_DIAGNOSTIC_SESSION = 147;

  private static final Logger LOG = Logger.getLogger(SectorBourseNativeBridge.class);
  private static final ThreadLocal<DirectBufferScratch> DIRECT_BUFFER_SCRATCH =
      ThreadLocal.withInitial(DirectBufferScratch::new);

  private static String loadedLibrary;

  static {
    PriceChartCalculationTransportV1.bind(SectorBourseNativeBridge::calculatePriceChart);
    PriceChartProjectionTransportV1.bind(SectorBourseNativeBridge::calculatePriceChartProjection);
    ParticipantMarketBootstrapTransportV1.bind(
        SectorBourseNativeBridge::bootstrapParticipantMarketDay);
    DiagnosticCommandV1.bindNativeTransport(SectorBourseNativeBridge::resolveDiagnostics);
  }

  private SectorBourseNativeBridge() {}

  /**
   * 加载并探测原生 DLL。
   *
   * @param library sector_bourse_core.dll 绝对路径
   * @return 成功的 ABI 握手，或稳定不可用结果
   * @throws NullPointerException library 为 {@code null} 时抛出
   */
  public static synchronized ProbeResult probe(String library) {
    String requested = Objects.requireNonNull(library, "library").trim();
    if (!isAbsoluteWindowsPath(requested)) {
      return ProbeResult.unavailable("SXB-NATIVE-PATH-NOT-ABSOLUTE");
    }
    try {
      if (loadedLibrary == null) {
        System.load(requested);
        loadedLibrary = requested;
      } else if (!loadedLibrary.equals(requested)) {
        return ProbeResult.unavailable("SXB-NATIVE-DLL-ALREADY-LOADED");
      }
      int actual = abiVersion();
      if (actual != EXPECTED_ABI_VERSION) {
        return ProbeResult.unavailable("SXB-NATIVE-ABI-MISMATCH");
      }
      LOG.info("[SXB][NATIVE] ABI handshake passed: version=" + actual);
      return ProbeResult.available(actual, loadedLibrary);
    } catch (RuntimeException | LinkageError failure) {
      loadedLibrary = null;
      LOG.warn("[SXB][NATIVE] DLL load or ABI handshake failed.", failure);
      return ProbeResult.unavailable("SXB-NATIVE-LOAD-FAILED");
    }
  }

  private static boolean isAbsoluteWindowsPath(String value) {
    return value.length() >= 3
        && Character.isLetter(value.charAt(0))
        && value.charAt(1) == ':'
        && (value.charAt(2) == '/' || value.charAt(2) == '\\');
  }

  private static native int abiVersion();

  /**
   * 执行一次仅测试使用的 Rust CAS shadow 操作。
   *
   * <p>请求和响应都是有界 JSON。该方法不得用于真实 Save 路径，不得释放生产写屏障，也不得在 Java 仍持有 StateStore 时充当第二权威。
   *
   * @param requestJson value-only shadow 请求
   * @return value-only shadow 结果 JSON
   */
  static native String settleSaveAttemptShadow(String requestJson);

  /**
   * 执行一次仅测试使用的 Rust generation assembly 与 root-last 计划 shadow。
   *
   * @param requestJson 有界 value-only generation 请求
   * @return 有界 value-only 结果 JSON
   */
  static native String assembleGenerationShadow(String requestJson);

  /** 通过旧 String 边界创建一个 stateful shadow handle。 */
  private static native String createStatefulShadowNative(String requestJson);

  /** 通过旧 String 边界打开一个 stateful shadow handle。 */
  private static native String openStatefulShadowNative(long handleId);

  /** 通过旧 String 边界应用一个命令。 */
  private static native String commandStatefulShadowNative(long handleId, String requestJson);

  /** 通过旧 String 边界保存一个 stateful shadow handle。 */
  private static native String saveStatefulShadowNative(long handleId, String requestJson);

  /** 通过旧 String 边界快照一个 stateful shadow handle。 */
  private static native String snapshotStatefulShadowNative(long handleId);

  /** 通过旧 String 边界关闭一个 stateful shadow handle。 */
  private static native String closeStatefulShadowNative(long handleId);

  /**
   * 通过有界 direct buffer 执行一个 stateful 操作。
   *
   * @return UTF-8 响应长度，或稳定负 buffer 状态
   */
  private static native int invokeStatefulShadowBufferNative(
      long handleId,
      int operation,
      int requestLength,
      ByteBuffer requestBuffer,
      ByteBuffer responseBuffer);

  /**
   * 通过有界 direct buffer 执行一个真实 live-runtime 操作。
   *
   * @return UTF-8 响应长度，或稳定负 buffer 状态
   */
  private static native int invokeLiveCashStockBufferNative(
      long handleId,
      int operation,
      int requestLength,
      ByteBuffer requestBuffer,
      ByteBuffer responseBuffer);

  /**
   * 为迁移 probe 运行 value-only Rust CAS shadow。
   *
   * @param requestJson 有界 JSON 请求
   * @return 有界 JSON 结果
   */
  public static String shadowSettlement(String requestJson) {
    return settleSaveAttemptShadow(requireBoundedJson(requestJson));
  }

  /**
   * 运行 value-only Rust generation assembly 与 root-last 计划 shadow。
   *
   * @param requestJson 有界 JSON 请求
   * @return 有界 JSON 结果
   */
  public static String shadowGenerationAssembly(String requestJson) {
    return assembleGenerationShadow(requireBoundedJson(requestJson));
  }

  /**
   * 通过 String 创建一个进程内 stateful shadow handle。
   *
   * @param requestJson 有界 create 请求
   * @return 包含 {@code handle_id} 的稳定 JSON 结果
   */
  public static String createStatefulShadow(String requestJson) {
    return createStatefulShadowNative(requireBoundedStatefulJson(requestJson));
  }

  /**
   * 通过 DirectByteBuffer 协议创建一个 stateful shadow。
   *
   * @param requestJson 有界 create 请求
   * @return 包含 {@code handle_id} 的稳定 JSON 结果
   */
  public static String createStatefulShadowBuffered(String requestJson) {
    return invokeStatefulShadowBuffered(0L, BUFFER_OPERATION_CREATE, requestJson);
  }

  /**
   * 原生创建成功后返回 Java handle 包装器。
   *
   * @param requestJson 有界 create 请求
   * @return owner 线程 handle 包装器
   */
  public static StatefulShadowHandle createStatefulShadowHandle(String requestJson) {
    String result = createStatefulShadow(requestJson);
    requireStatus(result, "OPENED");
    return new StatefulShadowHandle(parseHandleId(result), Thread.currentThread());
  }

  /**
   * 通过 DirectByteBuffer 协议返回 Java handle 包装器。
   *
   * @param requestJson 有界 create 请求
   * @return owner 线程 handle 包装器
   */
  public static StatefulShadowHandle createStatefulShadowHandleBuffered(String requestJson) {
    String result = createStatefulShadowBuffered(requestJson);
    requireStatus(result, "OPENED");
    return new StatefulShadowHandle(parseHandleId(result), Thread.currentThread());
  }

  /**
   * 在当前线程打开一个既有原生 handle。
   *
   * @param handleId 原生 handle 身份
   * @return 稳定 JSON 结果
   */
  public static String openStatefulShadow(long handleId) {
    return openStatefulShadowNative(handleId);
  }

  /**
   * 通过 DirectByteBuffer 协议打开 stateful shadow。
   *
   * @param handleId 原生 handle 身份
   * @return 稳定 JSON 结果
   */
  public static String openStatefulShadowBuffered(long handleId) {
    return invokeStatefulShadowBuffered(handleId, BUFFER_OPERATION_OPEN, "");
  }

  /**
   * 打开并包装一个既有原生 handle。
   *
   * @param handleId 原生 handle 身份
   * @return owner 线程 handle 包装器
   */
  public static StatefulShadowHandle openStatefulShadowHandle(long handleId) {
    String result = openStatefulShadow(handleId);
    requireStatus(result, "OPENED");
    return new StatefulShadowHandle(handleId, Thread.currentThread());
  }

  /**
   * 应用一个 generation/sequence fenced 命令。
   *
   * @param handleId 原生 handle 身份
   * @param requestJson 有界命令请求
   * @return 稳定 JSON 结果
   */
  public static String commandStatefulShadow(long handleId, String requestJson) {
    return commandStatefulShadowNative(handleId, requireBoundedStatefulJson(requestJson));
  }

  /**
   * 通过 DirectByteBuffer 协议应用命令。
   *
   * @param handleId 原生 handle 身份
   * @param requestJson 有界命令请求
   * @return 稳定 JSON 结果
   */
  public static String commandStatefulShadowBuffered(long handleId, String requestJson) {
    return invokeStatefulShadowBuffered(handleId, BUFFER_OPERATION_COMMAND, requestJson);
  }

  /**
   * 保存 handle 的 value-only shadow 进度。
   *
   * @param handleId 原生 handle 身份
   * @param requestJson 有界保存请求
   * @return 稳定 JSON 结果
   */
  public static String saveStatefulShadow(long handleId, String requestJson) {
    return saveStatefulShadowNative(handleId, requireBoundedStatefulJson(requestJson));
  }

  /**
   * 通过 DirectByteBuffer 协议保存 handle。
   *
   * @param handleId 原生 handle 身份
   * @param requestJson 有界保存请求
   * @return 稳定 JSON 结果
   */
  public static String saveStatefulShadowBuffered(long handleId, String requestJson) {
    return invokeStatefulShadowBuffered(handleId, BUFFER_OPERATION_SAVE, requestJson);
  }

  /**
   * 返回 handle 快照。
   *
   * @param handleId 原生 handle 身份
   * @return 稳定 JSON 结果
   */
  public static String snapshotStatefulShadow(long handleId) {
    return snapshotStatefulShadowNative(handleId);
  }

  /**
   * 通过 DirectByteBuffer 协议返回快照。
   *
   * @param handleId 原生 handle 身份
   * @return 稳定 JSON 结果
   */
  public static String snapshotStatefulShadowBuffered(long handleId) {
    return invokeStatefulShadowBuffered(handleId, BUFFER_OPERATION_SNAPSHOT, "");
  }

  /**
   * 关闭 handle；重复关闭返回稳定 closed-handle 错误。
   *
   * @param handleId 原生 handle 身份
   * @return 稳定 JSON 结果
   */
  public static String closeStatefulShadow(long handleId) {
    return closeStatefulShadowNative(handleId);
  }

  /**
   * 通过 DirectByteBuffer 协议关闭 handle。
   *
   * @param handleId 原生 handle 身份
   * @return 稳定 JSON 结果
   */
  public static String closeStatefulShadowBuffered(long handleId) {
    return invokeStatefulShadowBuffered(handleId, BUFFER_OPERATION_CLOSE, "");
  }

  /**
   * 通过严格 canonical 配置 JSON 初始化真实 live-runtime handle。
   *
   * @param configJson 严格 live 初始化配置
   * @return 稳定 live handle 响应
   */
  public static String initializeLiveCashStockBuffered(String configJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_INITIALIZE, configJson);
  }

  /**
   * 初始化并包装真实 live-runtime handle。
   *
   * @param configJson 严格 live 初始化配置
   * @return owner 线程 live handle 包装器
   */
  public static LiveCashStockHandle initializeLiveCashStockHandle(String configJson) {
    String result = initializeLiveCashStockBuffered(configJson);
    requireStatus(result, "INITIALIZED");
    return new LiveCashStockHandle(parseHandleId(result), Thread.currentThread());
  }

  /**
   * 从精确 canonical 快照 JSON 恢复真实 live-runtime handle。
   *
   * @param snapshotJson canonical live 快照
   * @return 稳定 live handle 响应
   */
  public static String restoreLiveCashStockBuffered(String snapshotJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_RESTORE, snapshotJson);
  }

  /**
   * 恢复并包装真实 live-runtime handle。
   *
   * @param snapshotJson canonical live 快照
   * @return owner 线程 live handle 包装器
   */
  public static LiveCashStockHandle restoreLiveCashStockHandle(String snapshotJson) {
    String result = restoreLiveCashStockBuffered(snapshotJson);
    requireStatus(result, "RESTORED");
    return new LiveCashStockHandle(parseHandleId(result), Thread.currentThread());
  }

  /**
   * 预检一个 generation/sequence fenced live 订单。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced submission 请求
   * @return 稳定 live handle 响应
   */
  public static String previewLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_PREVIEW, requestJson);
  }

  /**
   * 提交一个 generation/sequence fenced live 订单。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced submission 请求
   * @return 稳定 live handle 响应
   */
  public static String submitLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_SUBMIT, requestJson);
  }

  /**
   * 撤销或过期一个 generation/sequence fenced live 订单。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced cancellation 请求
   * @return 稳定 live handle 响应
   */
  public static String cancelLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_CANCEL, requestJson);
  }

  /**
   * 返回 live handle 的 canonical 快照。
   *
   * @param handleId live handle 标识
   * @return 带 snapshotJson 的稳定 live handle 响应
   */
  public static String snapshotLiveCashStock(long handleId) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_SNAPSHOT, "");
  }

  /** 返回带请求级操作上下文的 live handle 快照。 */
  public static String snapshotLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_SNAPSHOT, requestJson);
  }

  /**
   * 关闭 live handle。
   *
   * @param handleId live handle 标识
   * @return 稳定 live handle 响应
   */
  public static String closeLiveCashStock(long handleId) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_CLOSE, "");
  }

  /** 关闭 live handle 并携带请求级操作上下文。 */
  public static String closeLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_CLOSE, requestJson);
  }

  /**
   * 返回 live handle 的只读账户视图。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced view 请求
   * @return 稳定 live handle 响应
   */
  public static String readViewLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_READ_VIEW, requestJson);
  }

  /**
   * 返回 live handle 的只读风险投影。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced risk 请求
   * @return 稳定 live handle 响应
   */
  public static String readRiskLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_READ_RISK, requestJson);
  }

  /**
   * 在 live handle 栅栏内读取 Rust 计算的公司估值缺口。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced 估值输入
   * @return 稳定 live handle 响应
   */
  public static String readCompanyValuationLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_READ_COMPANY_VALUATION, requestJson);
  }

  /**
   * 返回 live handle 的股票借券池只读视图。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced borrow-pool 请求
   * @return 稳定 live handle 响应
   */
  public static String readBorrowPoolsLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_READ_BORROW_POOLS, requestJson);
  }

  /**
   * 返回 live handle 的股票空头开仓只读预览。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced submission 请求
   * @return 稳定 live handle 响应
   */
  public static String previewOpenShortLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_PREVIEW_OPEN_SHORT, requestJson);
  }

  /**
   * 提交一笔股票空头开仓委托。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced submission 请求
   * @return 稳定 live handle 响应
   */
  public static String submitOpenShortLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_SUBMIT_OPEN_SHORT, requestJson);
  }

  /**
   * 预览一笔股票空头买入回补。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced submission 请求
   * @return 稳定 live handle 响应
   */
  public static String previewCloseShortLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_PREVIEW_CLOSE_SHORT, requestJson);
  }

  /**
   * 提交一笔股票空头买入回补委托。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced submission 请求
   * @return 稳定 live handle 响应
   */
  public static String submitCloseShortLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_SUBMIT_CLOSE_SHORT, requestJson);
  }

  /**
   * 召回一个账户的借券合同。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced recall 请求
   * @return 稳定 live handle 响应
   */
  public static String recallBorrowLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_RECALL_BORROW, requestJson);
  }

  /**
   * 执行一个已到期召回合同的强制买券。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced buy-in 请求
   * @return 稳定 live handle 响应
   */
  public static String executeBuyInLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_EXECUTE_BUY_IN, requestJson);
  }

  /**
   * 为一个活动借券合同计提当前游戏日费用。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced accrual 请求
   * @return 稳定 live handle 响应
   */
  public static String accrueBorrowFeeLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_ACCRUE_BORROW_FEE, requestJson);
  }

  /**
   * 使用自由现金偿还无担保债务。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced debt-repayment 请求
   * @return 稳定 live handle 响应
   */
  public static String repayDebtLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_REPAY_DEBT, requestJson);
  }

  /**
   * 安装或替换 live handle 的 canonical 产品目录。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced 产品目录安装请求
   * @return 稳定 live handle 响应
   */
  public static String installProductCatalogLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_INSTALL_PRODUCT_CATALOG, requestJson);
  }

  /**
   * 读取 live handle 的 canonical 产品目录。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced 产品目录读取请求
   * @return 稳定 live handle 响应
   */
  public static String readProductCatalogLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_READ_PRODUCT_CATALOG, requestJson);
  }

  /**
   * 应用一组 EconomyAPI 商品观测并增量更新产品目录。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced 产品目录观测请求
   * @return 稳定 live handle 响应
   */
  public static String observeProductCatalogLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_OBSERVE_PRODUCT_CATALOG, requestJson);
  }

  /**
   * 替换 live handle 产品目录中的全部指数定义。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced 指数定义替换请求
   * @return 稳定 live handle 响应
   */
  public static String replaceProductIndicesLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_REPLACE_PRODUCT_INDICES, requestJson);
  }

  /**
   * 读取当前商品主力合约派生视图。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced 商品合约读取请求
   * @return 稳定 live handle 响应
   */
  public static String readCurrentCommodityContractsLiveCashStock(
      long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_READ_CURRENT_COMMODITY_CONTRACTS, requestJson);
  }

  /**
   * 应用一批公共 EconomyAPI 商品公开报价观测。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced 商品报价观测请求
   * @return 稳定 live handle 响应
   */
  public static String observeProductQuotesLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_OBSERVE_PRODUCT_QUOTES, requestJson);
  }

  /**
   * 读取商品最新报价和有界日线视图。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced 商品报价读取请求
   * @return 稳定 live handle 响应
   */
  public static String readProductQuotesLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_READ_PRODUCT_QUOTES, requestJson);
  }

  /**
   * 从 HISTORY 安装 canonical 商品报价快照。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced 商品报价安装请求
   * @return 稳定 live handle 响应
   */
  public static String installProductQuotesLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_INSTALL_PRODUCT_QUOTES, requestJson);
  }

  /**
   * 读取 canonical 商品报价快照供保存使用。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced 商品报价快照读取请求
   * @return 稳定 live handle 响应
   */
  public static String readProductQuoteSnapshotLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_READ_PRODUCT_QUOTE_SNAPSHOT, requestJson);
  }

  /**
   * 使用当前已提交股票报价计算产品目录指数水平。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced 指数水平读取请求
   * @return 稳定 live handle 响应
   */
  public static String readProductIndexLevelsLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_READ_PRODUCT_INDEX_LEVELS, requestJson);
  }

  /**
   * 执行基金领域命令。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced 基金命令
   * @return 稳定 live handle 响应
   */
  public static String fundCommandLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_FUND_COMMAND, requestJson);
  }

  /**
   * 读取 canonical 基金状态书供保存。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced 基金快照读取请求
   * @return 稳定 live handle 响应
   */
  public static String readFundSnapshotLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_READ_FUND_SNAPSHOT, requestJson);
  }

  /**
   * 读取基金定义、订单和生命周期视图。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced 基金视图读取请求
   * @return 稳定 live handle 响应
   */
  public static String readFundViewLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_READ_FUND_VIEW, requestJson);
  }

  /**
   * 执行 NPC 分红 runtime 命令。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced 分红命令
   * @return 稳定 live handle 响应
   */
  public static String dividendCommandLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_DIVIDEND_COMMAND, requestJson);
  }

  /**
   * 读取 canonical 分红 runtime 快照。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced 分红快照读取请求
   * @return 稳定 live handle 响应
   */
  public static String readDividendSnapshotLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_READ_DIVIDEND_SNAPSHOT, requestJson);
  }

  /**
   * 读取分红公告、claim、支付回执和当前支付批次。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced 分红视图读取请求
   * @return 稳定 live handle 响应
   */
  public static String readDividendViewLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_READ_DIVIDEND_VIEW, requestJson);
  }

  /** 执行公司生命周期命令。 */
  public static String companyLifecycleCommandLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_COMPANY_LIFECYCLE_COMMAND, requestJson);
  }

  /** 读取公司生命周期规范快照。 */
  public static String readCompanyLifecycleSnapshotLiveCashStock(
      long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_READ_COMPANY_LIFECYCLE_SNAPSHOT, requestJson);
  }

  /** 预览商品现金 LONG 开仓或平仓。 */
  public static String previewCommodityOrderLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_PREVIEW_COMMODITY_ORDER, requestJson);
  }

  /** 开立商品现金 LONG 仓位。 */
  public static String openCommodityPositionLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_OPEN_COMMODITY_POSITION, requestJson);
  }

  /** 按 FIFO 平掉商品现金 LONG 仓位。 */
  public static String closeCommodityPositionLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_CLOSE_COMMODITY_POSITION, requestJson);
  }

  /** 标记一组商品合约。 */
  public static String markCommodityContractsLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_MARK_COMMODITY_CONTRACTS, requestJson);
  }

  /** 结算一个到期商品合约。 */
  public static String settleCommodityExpiryLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_SETTLE_COMMODITY_EXPIRY, requestJson);
  }

  /** 读取商品 book 只读视图。 */
  public static String readCommodityBookLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_READ_COMMODITY_BOOK, requestJson);
  }

  public static String readOfficialCloseHistoryLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_READ_OFFICIAL_CLOSE_HISTORY, requestJson);
  }

  /** 读取各工具当前日消耗，不构造或解析完整 canonical snapshot。 */
  public static String readDayConsumedLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_READ_DAY_CONSUMED, requestJson);
  }

  /** 查询账户级已提交交易存在性，不解析完整 canonical snapshot。 */
  public static String hasCommittedTransactionLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_HAS_COMMITTED_TRANSACTION, requestJson);
  }

  /**
   * 以纯值方式重键同代公司目录 HISTORY 子载荷，不创建或修改 live handle。
   *
   * @param requestJson 严格 camelCase 的公司目录迁移请求
   * @return 重键后的 canonical 子载荷与状态哈希，或稳定失败诊断
   */
  public static String rekeyCompanyCatalogHistory(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_REKEY_COMPANY_CATALOG_HISTORY, requestJson);
  }

  /**
   * 以纯值方式迁移公司生命周期身份、嵌入状态和哈希映射，不创建或修改 live handle。
   *
   * @param requestJson 严格 camelCase 的生命周期快照与迁移计划请求
   * @return 闭合迁移快照、重绑定映射和计数，或稳定失败诊断
   */
  public static String migrateCompanyCatalogLifecycle(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_MIGRATE_COMPANY_CATALOG_LIFECYCLE, requestJson);
  }

  /**
   * 以纯值方式计算基本面价格锚收敛，不创建或修改 live handle。
   *
   * @param requestJson 严格 camelCase 的观察价、基本面价和可选收敛比例
   * @return 收敛后的正价格或稳定失败诊断
   */
  public static String convergeFundamentalPrice(String requestJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_CONVERGE_FUNDAMENTAL_PRICE, requestJson);
  }

  /**
   * 以纯值方式规划 NPC 股票 bootstrap、选择公开市场 fallback 或读取冻结策略。
   *
   * @param requestJson 严格 camelCase 的 ABI126 无状态请求
   * @return 闭合计划、策略或稳定诊断
   */
  public static String planNpcEquityBootstrap(String requestJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_PLAN_NPC_EQUITY_BOOTSTRAP, requestJson);
  }

  /**
   * 以纯值方式解析钱包信用额度策略。
   *
   * @param requestJson 严格 camelCase 的原始额度配置值
   * @return 冻结策略或稳定诊断
   */
  public static String resolveWalletCreditLimitPolicy(String requestJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_RESOLVE_WALLET_CREDIT_LIMIT, requestJson);
  }

  /**
   * 以纯值方式判定余额是否符合冻结的钱包信用额度策略。
   *
   * @param requestJson 严格 camelCase 的策略版本、模式与余额最小单位
   * @return 显式允许/拒绝结果或稳定诊断
   */
  public static String evaluateWalletCreditLimitPolicy(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_EVALUATE_WALLET_CREDIT_LIMIT, requestJson);
  }

  /**
   * 以纯值方式归一玩家可见运行时设置。
   *
   * @param requestJson 严格 camelCase 的操作名与合并设置 JSON
   * @return 闭合设置策略、逐项警告或稳定诊断
   */
  public static String resolvePlayerSettingsPolicy(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_RESOLVE_PLAYER_SETTINGS_POLICY, requestJson);
  }

  /**
   * 以纯值方式冻结、规范编解码战役开局配置并核对估值政策。
   *
   * @param requestJson 严格 camelCase 的 ABI130 无状态请求
   * @return 闭合配置、估值政策或稳定诊断
   */
  public static String resolveCampaignStartConfiguration(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_CAMPAIGN_START_CONFIGURATION, requestJson);
  }

  /**
   * 以纯值方式把经济快照、公司投影与公开事件合成为公开市场信号批次。
   *
   * @param requestJson 严格 camelCase 的 ABI131 无状态请求
   * @return 闭合信号批次、空批次集合或稳定诊断
   */
  public static String adaptPublicMarketSignalSources(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_ADAPT_PUBLIC_MARKET_SIGNAL_SOURCES, requestJson);
  }

  /**
   * 以纯值方式组合管理事件、已持久化事件与经济投影，生成生产公开市场信号批次。
   *
   * @param requestJson 严格 camelCase 的 ABI139 无状态请求
   * @return 闭合信号批次、显式降级状态或稳定诊断
   */
  public static String assembleProductionPublicMarketSignals(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_ASSEMBLE_PRODUCTION_PUBLIC_MARKET_SIGNALS, requestJson);
  }

  /**
   * 以纯值方式把终端票据类型、报价或条件字段、杠杆与高级条款构造成完整现金订单命令。
   *
   * @param requestJson 严格 camelCase 的 ABI134 无状态请求
   * @return 闭合订单命令或稳定诊断
   */
  public static String createCashOrderTicket(String requestJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_CREATE_CASH_ORDER_TICKET, requestJson);
  }

  /**
   * 以纯值方式计算图表移动平均、MACD、KDJ、价格轴刻度与轴模型投影。
   *
   * @param requestJson 严格 camelCase 的 ABI135 无状态请求
   * @return 闭合计算结果或稳定诊断
   */
  public static String calculatePriceChart(String requestJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_CALCULATE_PRICE_CHART, requestJson);
  }

  /**
   * 以纯值方式计算图表周期、视口、覆盖层、事件标记与渲染序列投影。
   *
   * @param requestJson 严格 camelCase 的 ABI136 无状态请求
   * @return 闭合投影结果或稳定诊断
   */
  public static String calculatePriceChartProjection(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_CALCULATE_PRICE_CHART_PROJECTION, requestJson);
  }

  /**
   * 以纯值方式编排参与者市场日初 bootstrap、流投影、冲突状态和上下文。
   *
   * @param requestJson 严格 camelCase 的 ABI137 无状态请求
   * @return 闭合参与者投影或稳定诊断
   */
  public static String bootstrapParticipantMarketDay(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_BOOTSTRAP_PARTICIPANT_MARKET_DAY, requestJson);
  }

  /**
   * 以纯值方式完成经济分类流水线或公司日观察装配。
   *
   * @param requestJson 严格 camelCase 的 ABI138 无状态请求
   * @return 闭合分类批次、公司日观察对象或稳定诊断
   */
  public static String assembleEconomyObservation(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_ASSEMBLE_ECONOMY_OBSERVATION, requestJson);
  }

  /**
   * 以纯值方式解析玩家诊断命令、返回用法、渲染报告或编码紧凑失败摘要。
   *
   * @param requestJson 严格 camelCase 的 ABI140 无状态请求
   * @return 闭合诊断结果或稳定协议诊断
   */
  public static String resolveDiagnostics(String requestJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_RESOLVE_DIAGNOSTICS, requestJson);
  }

  /**
   * 从 committed 价格样本投影周期收益参考价。
   *
   * @param requestJson 严格 camelCase 的样本、当前日和回看天数
   * @return 版本化参考价或稳定诊断
   */
  public static String projectMarketPeriodReturnReference(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_PROJECT_MARKET_PERIOD_RETURN_REFERENCE, requestJson);
  }

  /**
   * 以纯值方式解析涨跌配色配置。
   *
   * @param requestJson 严格 camelCase 的字符串或 null 配置值
   * @return 规范化配色约定或稳定诊断
   */
  public static String parsePriceDirectionColorConvention(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_PARSE_PRICE_DIRECTION_COLOR_CONVENTION, requestJson);
  }

  /**
   * 以纯值方式格式化显示用信用点金额。
   *
   * @param requestJson 严格 camelCase 的定点金额、缩写开关和输出模式
   * @return 稳定格式化文本或诊断
   */
  public static String formatCreditAmount(String requestJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_FORMAT_CREDIT_AMOUNT, requestJson);
  }

  /**
   * 以纯值方式投影公开公司目录候选。
   *
   * @param requestJson 严格 camelCase 的目录条目和生命周期身份
   * @return 稳定公司编号列表或诊断
   */
  public static String projectCompanyCatalogCandidates(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_PROJECT_COMPANY_CATALOG_CANDIDATES, requestJson);
  }

  /**
   * 以纯值方式投影参与者市场归因视图。
   *
   * @param requestJson 严格 camelCase 的已提交参与者上下文原始字段
   * @return 排序和可见窗口已由 Rust 计算的只读归因视图或诊断
   */
  public static String projectParticipantAttribution(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_PROJECT_PARTICIPANT_ATTRIBUTION, requestJson);
  }

  /**
   * 以纯值方式估算给定持仓触及硬性强平阈值时的价格。
   *
   * @param requestJson 严格 camelCase 的封闭风险快照事实
   * @return 估算价格或稳定的不可用/失败结果
   */
  public static String estimateStockLiquidationPrice(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_ESTIMATE_STOCK_LIQUIDATION_PRICE, requestJson);
  }

  /**
   * 以纯值方式汇总现金多头可整仓卖出的数量。
   *
   * @param requestJson 严格 camelCase 的标的与已提交持仓批次字段
   * @return 正多头数量、正常空结果或稳定诊断
   */
  public static String projectCashSellableQuantity(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_PROJECT_CASH_SELLABLE_QUANTITY, requestJson);
  }

  /**
   * 以纯值方式格式化持仓平均成本价格。
   *
   * @param requestJson 严格 camelCase 的带符号成本与股数
   * @return 稳定十进制文本或诊断
   */
  public static String formatHoldingAverageCost(String requestJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_FORMAT_HOLDING_AVERAGE_COST, requestJson);
  }

  /**
   * 以纯值方式投影玩家库存压力到下一市场开日价格变化。
   *
   * @param requestJson 严格 camelCase 的库存压力原始单位
   * @return 原始与整基点变化或稳定诊断
   */
  public static String projectPlayerMarketImpact(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_PROJECT_PLAYER_MARKET_IMPACT, requestJson);
  }

  /**
   * 以纯值方式计算开盘日流动性预算与双边报价。
   *
   * @param requestJson 严格 camelCase 的股本、tick、参考价和流动性策略
   * @return 稳定预算/报价或诊断
   */
  public static String calculateMarketLiquidityBootstrap(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_CALCULATE_MARKET_LIQUIDITY_BOOTSTRAP, requestJson);
  }

  /**
   * 以纯值方式计算下一市场 tick 的确定性价格与双边报价。
   *
   * @param requestJson 严格 camelCase 的市场身份、tick、当前价格、预算与价差
   * @return 闭合价格转移结果或稳定诊断
   */
  public static String transitionMarketPrice(String requestJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_TRANSITION_MARKET_PRICE, requestJson);
  }

  /**
   * 以纯值方式计算市场开日参考价的双边报价。
   *
   * @param requestJson 严格 camelCase 的参考价与基点价差
   * @return bid/ask 原始价格或稳定诊断
   */
  public static String calculateMarketDayOpenQuote(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_CALCULATE_MARKET_DAY_OPEN_QUOTE, requestJson);
  }

  /**
   * 以纯值方式投影产业停产现金流暴露或计算相邻投影差分重估。
   *
   * @param requestJson 严格 camelCase 的设施证据、观察、分类批次或重估请求
   * @return 闭合投影、差分或稳定诊断
   */
  public static String evaluateIndustryDisruptionValuation(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_EVALUATE_INDUSTRY_DISRUPTION_VALUATION, requestJson);
  }

  /**
   * 以纯值方式推进完整市场 lane 到下一可执行 tick 或闭市游标。
   *
   * @param requestJson 严格 camelCase 的完整市场复合状态与操作请求
   * @return 闭合派生标量、无转换标记或稳定诊断
   */
  public static String transitionMarketLane(String requestJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_TRANSITION_MARKET_LANE, requestJson);
  }

  /**
   * 以纯值方式按成交冲击策略推导下一份完整冲击状态。
   *
   * @param requestJson 严格 camelCase 的策略、成交前状态与成交参数
   * @return 完整闭合冲击状态或稳定诊断
   */
  public static String transitionFillImpact(String requestJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_TRANSITION_FILL_IMPACT, requestJson);
  }

  /**
   * 以纯值方式把已实现成交预算与冲击投影应用到市场 lane。
   *
   * @param requestJson 严格 camelCase 的成交前市场状态、预算与成交后冲击
   * @return 闭合下一市场状态标量或稳定诊断
   */
  public static String transitionFillMarketState(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_TRANSITION_FILL_MARKET_STATE, requestJson);
  }

  /**
   * 以纯值方式推进、闭市或应用一组同步市场 lane。
   *
   * @param requestJson 严格 camelCase 的全部市场状态与集合操作请求
   * @return 全部闭合派生状态、空转换标记或稳定诊断
   */
  public static String transitionMarketLaneSet(String requestJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_TRANSITION_MARKET_LANE_SET, requestJson);
  }

  /**
   * 以纯值方式派生 runtime 组件身份、单/多 lane 组合摘要或恢复组合摘要。
   *
   * @param requestJson 严格 camelCase 的完整市场状态、策略、配置或恢复组合请求
   * @return 组件身份闭包与组合摘要，或稳定失败诊断
   */
  public static String deriveRuntimeCompositionIdentity(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_DERIVE_RUNTIME_COMPOSITION_IDENTITY, requestJson);
  }

  /**
   * 以纯值方式解析玩家数值文本。
   *
   * @param requestJson 严格 camelCase 的输入类别和原始文本
   * @return 规范整数结果或稳定诊断
   */
  public static String parsePlayerNumericInput(String requestJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_PARSE_PLAYER_NUMERIC_INPUT, requestJson);
  }

  /**
   * 以纯值方式分摊市场级财务总量到行业值。
   *
   * @param requestJson 严格 camelCase 的可选市场总量与行业值数组
   * @return 同长度行业值数组或稳定诊断
   */
  public static String allocateEconomyMetric(String requestJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_ALLOCATE_ECONOMY_METRIC, requestJson);
  }

  /**
   * 以纯值方式投影行情周期历史样本预算。
   *
   * @param requestJson 严格 camelCase 的周期枚举名
   * @return 正样本预算或稳定诊断
   */
  public static String projectMarketPerformancePeriod(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_PROJECT_MARKET_PERFORMANCE_PERIOD, requestJson);
  }

  /**
   * 以纯值方式投影行情周期的回看窗口与历史样本预算。
   *
   * @param requestJson 严格 camelCase 的周期枚举名
   * @return 正回看天数、正样本预算或稳定诊断
   */
  public static String projectMarketPerformancePeriodProfile(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_PROJECT_MARKET_PERFORMANCE_PERIOD_PROFILE, requestJson);
  }

  /**
   * 以纯值方式投影订单整数数量规则、现金买入预占与最大可买数量。
   *
   * @param requestJson 严格 camelCase 的方向、整手、数量、上限和现金预占参数
   * @return 闭合只读投影或稳定诊断
   */
  public static String projectOrderTicketQuantity(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_PROJECT_ORDER_TICKET_QUANTITY, requestJson);
  }

  /**
   * 以纯值方式投影行情周期收益展示状态。
   *
   * @param requestJson 严格 camelCase 的展示价、可选参考价和证据状态
   * @return 已校验的收益摘要或稳定诊断
   */
  public static String projectMarketReturnPresentation(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_PROJECT_MARKET_RETURN_PRESENTATION, requestJson);
  }

  /**
   * 以纯值方式计算公司目录公开主体资格。
   *
   * @param requestJson 严格 camelCase 的目录条目和公司身份
   * @return 公开主体键、缺席状态或稳定诊断
   */
  public static String projectCompanyCatalogEligibility(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_PROJECT_COMPANY_CATALOG_ELIGIBILITY, requestJson);
  }

  /**
   * 以纯值方式投影风险事件时间线。
   *
   * @param requestJson 严格 camelCase 的风险结果、市场状态、订单事件和窗口
   * @return 按 tick/序列倒序的事件列表或稳定诊断
   */
  public static String projectRiskEventTimeline(String requestJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_PROJECT_RISK_EVENT_TIMELINE, requestJson);
  }

  /**
   * 以纯值方式投影公司当前市场条件资讯行。
   *
   * @param requestJson 严格 camelCase 的市场观察、信号和可见窗口
   * @return 条件资讯行或稳定诊断
   */
  public static String projectCompanyConditionNewsRows(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_PROJECT_COMPANY_CONDITION_NEWS_ROWS, requestJson);
  }

  /**
   * 以纯值方式投影公司公开资讯流。
   *
   * @param requestJson 严格 camelCase 的市场观察、公开信号和历史档案
   * @return 排序后的公开资讯行或稳定诊断
   */
  public static String projectCompanyNewsFeed(String requestJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_PROJECT_COMPANY_NEWS_FEED, requestJson);
  }

  /**
   * 以纯值方式投影玩家分红页状态。
   *
   * @param requestJson 严格 camelCase 的可选视图、公告、claim、回执和支付项
   * @return 状态、公告排序和支付项投影或稳定诊断
   */
  public static String projectDividendUi(String requestJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_PROJECT_DIVIDEND_UI, requestJson);
  }

  /**
   * 以纯值方式过滤和投影玩家分红 UI 视图。
   *
   * @param requestJson 严格 camelCase 的账户、报价标的和原始分红视图
   * @return 玩家 UI 视图或稳定诊断
   */
  public static String projectDividendUiView(String requestJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_PROJECT_DIVIDEND_UI_VIEW, requestJson);
  }

  /**
   * 以纯值方式投影 K 线交易悬浮卡的 FIFO 往返摘要。
   *
   * @param requestJson 严格 camelCase 的标的与逐笔成交输入
   * @return 完整配对摘要或稳定诊断
   */
  public static String projectPriceChartTradeSummary(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_PROJECT_PRICE_CHART_TRADE_SUMMARY, requestJson);
  }

  /**
   * 以纯值方式解释公开市场信号批次。
   *
   * @param requestJson 严格 camelCase 的标的、日、tick 与来源批次
   * @return 聚合参与者事件、显式空结果或稳定诊断
   */
  public static String interpretPublicMarketSignal(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_INTERPRET_PUBLIC_MARKET_SIGNAL, requestJson);
  }

  /**
   * 以纯值方式归一终端显示配置。
   *
   * @param requestJson 严格 camelCase 的合并设置 JSON 包装
   * @return 已归一显示设置、warning 码或稳定诊断
   */
  public static String resolveTerminalDisplaySettings(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_RESOLVE_TERMINAL_DISPLAY_SETTINGS, requestJson);
  }

  /**
   * 以纯值方式归一终端验收检查项。
   *
   * @param requestJson 严格 camelCase 的类别、名称、状态和证据
   * @return 规范检查项或稳定诊断
   */
  public static String normalizeTerminalAcceptanceCheck(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_NORMALIZE_TERMINAL_ACCEPTANCE_CHECK, requestJson);
  }

  /**
   * 以纯值方式投影终端验收报告。
   *
   * @param requestJson 严格 camelCase 的会话、时间和检查列表
   * @return 摘要、计数、自动失败状态、报告 JSON 或稳定诊断
   */
  public static String projectTerminalAcceptanceReport(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_PROJECT_TERMINAL_ACCEPTANCE_REPORT, requestJson);
  }

  /**
   * 以纯值方式评估已提交股票风险。
   *
   * @param requestJson 严格 camelCase 的账户、持仓、市场与策略事实
   * @return 闭合风险快照、显式不可用原因或稳定诊断
   */
  public static String evaluateCommittedStockRisk(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_EVALUATE_COMMITTED_STOCK_RISK, requestJson);
  }

  /**
   * 以纯值方式分类经济行业观察。
   *
   * @param requestJson 严格 camelCase 的默认规则开关、自定义规则与行业观察
   * @return 逐观察分类决策或稳定诊断
   */
  public static String classifyEconomySectors(String requestJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_CLASSIFY_ECONOMY_SECTORS, requestJson);
  }

  /**
   * 以纯值方式规划产品指数定义。
   *
   * @param requestJson 严格 camelCase 的指数策略与公司生命周期事实
   * @return ABI24 指数替换体或稳定诊断
   */
  public static String planProductIndexDefinitions(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_PLAN_PRODUCT_INDEX_DEFINITIONS, requestJson);
  }

  /**
   * 以纯值方式执行经济公司投影、政策哈希、目录优选或公司工具链接。
   *
   * @param requestJson 严格 camelCase 的政策、分类、目录或公司身份请求
   * @return 闭合政策、批次、工具链接、选中索引或稳定诊断
   */
  public static String projectEconomyCompany(String requestJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_PROJECT_ECONOMY_COMPANY, requestJson);
  }

  /**
   * 以纯值方式累积一个完整参与者交易日。
   *
   * @param requestJson 严格 camelCase 的开盘状态、策略与有序 tick 条目
   * @return 下一日策略状态或稳定诊断
   */
  public static String accumulateParticipantDay(String requestJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_ACCUMULATE_PARTICIPANT_DAY, requestJson);
  }

  /**
   * 以纯值方式生成新战役期初余额 bootstrap 证据。
   *
   * @param requestJson 严格 camelCase 的 lineage、basis、账户、钱包金额、来源哈希与游戏日
   * @return 期初 claim、可选交易摘要与组合 journal，或稳定诊断
   */
  public static String prepareOpeningBalanceBootstrap(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_PREPARE_OPENING_BALANCE_BOOTSTRAP, requestJson);
  }

  /**
   * 以纯值方式投影单个参与者 tick。
   *
   * @param requestJson 严格 camelCase 的开盘参与度、状态、策略、事件与 tick
   * @return 流量、参与度、压力、注意力、覆盖率或稳定诊断
   */
  public static String projectParticipantFlow(String requestJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_PROJECT_PARTICIPANT_FLOW, requestJson);
  }

  /**
   * 以纯值方式派生一个参与者模型 tick 投影。
   *
   * @param requestJson 严格 camelCase 的参与者上下文载荷、市场哈希、合成活动与 tick
   * @return 闭合派生投影、无可用上下文或稳定诊断
   */
  public static String projectParticipantDerivedTick(String requestJson) {
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_PROJECT_PARTICIPANT_DERIVED_TICK, requestJson);
  }

  /**
   * 以宿主原始输入创建 committed live handle。
   *
   * @param requestJson 严格 JSON 的宿主 bootstrap 请求
   * @return 稳定 BOOTSTRAPPED 响应或错误信封
   */
  public static String bootstrapHostRuntimeBuffered(String requestJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_BOOTSTRAP_HOST_RUNTIME, requestJson);
  }

  /**
   * 从活动 handle 的同一 committed observation 读取宿主视图。
   *
   * @param handleId 正 live handle 身份
   * @param requestJson 严格 JSON 的宿主视图请求
   * @return 稳定 COMMITTED_HOST_VIEW 响应或错误信封
   */
  public static String readCommittedHostViewLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_READ_COMMITTED_HOST_VIEW, requestJson);
  }

  /**
   * 在活动 handle 上原子观察一个公司日。
   *
   * @param handleId 正 live handle 身份
   * @param requestJson 严格 JSON 的公司日观察请求
   * @return 稳定 COMPANY_DAY_RESULT 响应或错误信封
   */
  public static String observeCompanyDayLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_OBSERVE_COMPANY_DAY, requestJson);
  }

  /**
   * 在活动 handle 上原子推进市场会话。
   *
   * @param handleId 正 live handle 身份
   * @param requestJson 严格 JSON 的市场推进请求
   * @return 稳定 live handle 响应
   */
  public static String advanceMarketSessionLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_ADVANCE_MARKET_SESSION, requestJson);
  }

  /**
   * 在活动 handle 上执行一条原子终止工作流写命令。
   *
   * @param handleId 正 live handle 身份
   * @param requestJson 严格 JSON 的终止工作流命令请求
   * @return 稳定 APPLIED、REPLAYED、REJECTED 或错误信封
   */
  public static String terminationCommandLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_TERMINATION_COMMAND, requestJson);
  }

  /**
   * 从活动 handle 读取 committed 终止状态。
   *
   * @param handleId 正 live handle 身份
   * @param requestJson 严格 JSON 的终止状态读取请求
   * @return 稳定 TERMINATION_STATE 或错误信封
   */
  public static String readTerminationStateLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_READ_TERMINATION_STATE, requestJson);
  }

  /**
   * 打开当前 Campaign 独占的 Rust 诊断句柄。
   *
   * @param requestJson 严格会话环境与绝对诊断根请求
   * @return OPENED、ERROR 或稳定协议结果
   */
  public static String openDiagnosticSession(String requestJson) {
    return invokeLiveCashStockBuffered(0L, LIVE_OPERATION_OPEN_DIAGNOSTIC_SESSION, requestJson);
  }

  /**
   * 捕获一条宿主侧故障 incident。
   *
   * @param diagnosticHandleId 当前会话诊断句柄
   * @param requestJson 严格故障语义请求
   * @return CAPTURED、ERROR 或稳定协议结果
   */
  public static String captureDiagnosticIncident(long diagnosticHandleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        diagnosticHandleId, LIVE_OPERATION_CAPTURE_DIAGNOSTIC_INCIDENT, requestJson);
  }

  /**
   * 显式恢复 incident store 并刷新最后完整 flight 快照。
   *
   * @param diagnosticHandleId 当前会话诊断句柄
   * @param requestJson 严格版本请求
   * @return FLUSHED、ERROR 或稳定协议结果
   */
  public static String flushDiagnosticSession(long diagnosticHandleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        diagnosticHandleId, LIVE_OPERATION_FLUSH_DIAGNOSTIC_SESSION, requestJson);
  }

  /**
   * 关闭当前会话诊断句柄。
   *
   * @param diagnosticHandleId 当前会话诊断句柄
   * @param requestJson 严格版本请求
   * @return CLOSED、ERROR 或稳定协议结果
   */
  public static String closeDiagnosticSession(long diagnosticHandleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        diagnosticHandleId, LIVE_OPERATION_CLOSE_DIAGNOSTIC_SESSION, requestJson);
  }

  /**
   * 在活动 handle 上导出单个 sector_bourse.save 不透明快照文本。
   *
   * @param handleId 正 live handle 身份
   * @return 稳定 COMMITTED_SNAPSHOT 响应或错误信封
   */
  public static String exportCommittedSnapshotLiveCashStock(long handleId) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_EXPORT_COMMITTED_SNAPSHOT, "");
  }

  /** 导出 committed 快照并携带请求级操作上下文。 */
  public static String exportCommittedSnapshotLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_EXPORT_COMMITTED_SNAPSHOT, requestJson);
  }

  /**
   * 使用 ABI120 导出的原始 SXB1 文本原子恢复新 handle。
   *
   * @param singleKeySnapshot 未包装的原始 SXB1 文本
   * @return 稳定 RESTORED 响应或错误信封
   */
  public static String restoreCommittedSnapshotLiveCashStock(String singleKeySnapshot) {
    Objects.requireNonNull(singleKeySnapshot, "singleKeySnapshot");
    return invokeLiveCashStockBuffered(
        0L, LIVE_OPERATION_RESTORE_COMMITTED_SNAPSHOT, singleKeySnapshot);
  }

  /** 使用带操作上下文的 JSON 请求恢复 committed 单 key 快照。 */
  public static String restoreCommittedSnapshotLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_RESTORE_COMMITTED_SNAPSHOT, requestJson);
  }

  /**
   * 在 live owner 线程上执行钱包短事务阶段命令。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 JSON 的阶段请求
   * @return 稳定 live handle 响应
   */
  public static String walletShortTransactionLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_WALLET_SHORT_TRANSACTION, requestJson);
  }

  /**
   * 读取同一 committed observation 下的闭合宿主运行时快照。
   *
   * @param handleId 正 live handle 身份
   * @param requestJson 严格 JSON 的 ABI122 请求
   * @return 稳定 HOST_RUNTIME_SNAPSHOT 或错误信封
   */
  public static String readHostRuntimeSnapshotLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_READ_HOST_RUNTIME_SNAPSHOT, requestJson);
  }

  /**
   * 以单条 ABI123 命令执行完整 NPC 退市终止。
   *
   * @param handleId 正 live handle 身份
   * @param requestJson 严格 JSON 的 ABI123 请求
   * @return 稳定终止回执或错误信封
   */
  public static String executeNpcTerminationLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_EXECUTE_NPC_TERMINATION, requestJson);
  }

  /**
   * 从 Rust 价格历史 owner 分页读取样本。
   *
   * @param handleId 正 live handle 身份
   * @param requestJson 严格 JSON 的 ABI124 请求
   * @return 稳定 HOST_RUNTIME_PRICE_HISTORY 或错误信封
   */
  public static String readHostRuntimePriceHistoryLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_READ_HOST_RUNTIME_PRICE_HISTORY, requestJson);
  }

  /**
   * 将公开事件事实幂等写入 committed 状态。
   *
   * @param handleId 正 live handle 身份
   * @param requestJson 严格 camelCase 的 ABI132 请求
   * @return 稳定 PUBLIC_EVENT_RECORDED、PUBLIC_EVENT_OBSERVED 或错误信封
   */
  public static String recordPublicEventLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_RECORD_PUBLIC_EVENT, requestJson);
  }

  /**
   * 只读返回当前及前一游戏日仍可参与市场信号的公开事件。
   *
   * @param handleId 正 live handle 身份
   * @param requestJson 严格 camelCase 的 ABI133 请求
   * @return 稳定 PUBLIC_EVENTS_READ 或错误信封
   */
  public static String readPendingPublicEventsLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_READ_PENDING_PUBLIC_EVENTS, requestJson);
  }

  /**
   * 返回 live handle 的完整账户快照。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced account-snapshot 请求
   * @return 稳定 live handle 响应
   */
  public static String accountSnapshotLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_ACCOUNT_SNAPSHOT, requestJson);
  }

  /**
   * 返回 live handle 的完整订单视图。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced order-snapshot 请求
   * @return 稳定 live handle 响应
   */
  public static String orderSnapshotLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_ORDER_SNAPSHOT, requestJson);
  }

  /**
   * 向 live handle 提交一笔严格 canonical ledger transaction。
   *
   * @param handleId 活动 live handle
   * @param requestJson 带 generation/sequence fence 的交易请求
   * @return 原生提交响应
   */
  public static String commitLedgerLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_COMMIT_LEDGER, requestJson);
  }

  /**
   * 在 live handle 上执行一次已冻结的 NPC 终止结算。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced termination-settlement 请求
   * @return 稳定 live handle 响应
   */
  public static String settleTerminationLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_SETTLE_TERMINATION, requestJson);
  }

  /**
   * 按幂等键或交易身份读取持久化终止回执。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced termination-receipt 请求
   * @return 稳定 live handle 响应
   */
  public static String readTerminationReceiptLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_READ_TERMINATION_RECEIPT, requestJson);
  }

  /**
   * 为 live 账户预留影子保证金容量。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced margin-reserve 请求
   * @return 稳定 live handle 响应
   */
  public static String reserveMarginCapacityLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_RESERVE_MARGIN_CAPACITY, requestJson);
  }

  /**
   * 结算 live 账户的影子保证金容量预占。
   *
   * @param handleId live handle 标识
   * @param requestJson 严格 fenced margin-settle 请求
   * @return 稳定 live handle 响应
   */
  public static String settleMarginCapacityLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(
        handleId, LIVE_OPERATION_SETTLE_MARGIN_CAPACITY, requestJson);
  }

  /**
   * 在 owner 线程预览一笔 fenced 保证金多头订单。
   *
   * @param handleId 正 live handle 身份
   * @param requestJson 严格 fenced submission 请求
   * @return 稳定 live handle 响应
   */
  public static String previewMarginLongLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_PREVIEW_MARGIN_LONG, requestJson);
  }

  /**
   * 在 owner 线程提交一笔 fenced 保证金多头订单。
   *
   * @param handleId 正 live handle 身份
   * @param requestJson 严格 fenced submission 请求
   * @return 稳定 live handle 响应
   */
  public static String submitMarginLongLiveCashStock(long handleId, String requestJson) {
    return invokeLiveCashStockBuffered(handleId, LIVE_OPERATION_SUBMIT_MARGIN_LONG, requestJson);
  }

  private static String requireBoundedJson(String requestJson) {
    Objects.requireNonNull(requestJson, "requestJson");
    if (exceedsUtf8ByteLimit(requestJson, MAX_SHADOW_JSON_UTF8_BYTES)) {
      throw new IllegalArgumentException(
          "shadow request exceeds " + MAX_SHADOW_JSON_UTF8_BYTES + " UTF-8 bytes");
    }
    return requestJson;
  }

  private static String requireBoundedStatefulJson(String requestJson) {
    Objects.requireNonNull(requestJson, "requestJson");
    if (exceedsUtf8ByteLimit(requestJson, MAX_STATEFUL_JSON_UTF8_BYTES)) {
      throw new IllegalArgumentException(
          "stateful shadow request exceeds " + MAX_STATEFUL_JSON_UTF8_BYTES + " UTF-8 bytes");
    }
    return requestJson;
  }

  private static String invokeStatefulShadowBuffered(
      long handleId, int operation, String requestJson) {
    Objects.requireNonNull(requestJson, "requestJson");
    if (exceedsUtf8ByteLimit(requestJson, MAX_STATEFUL_JSON_UTF8_BYTES)) {
      throw new IllegalArgumentException(
          "stateful shadow request exceeds " + MAX_STATEFUL_JSON_UTF8_BYTES + " UTF-8 bytes");
    }
    byte[] requestBytes = requestJson.getBytes(StandardCharsets.UTF_8);
    DirectBufferScratch scratch = DIRECT_BUFFER_SCRATCH.get();
    ByteBuffer request = scratch.request(requestBytes.length);
    request.put(requestBytes);
    ((Buffer) request).flip();

    int initialCapacity = Math.max(256, Math.min(MAX_STATEFUL_RESPONSE_UTF8_BYTES, 4096));
    ByteBuffer response = scratch.response(initialCapacity);
    int written =
        invokeStatefulShadowBufferNative(
            handleId, operation, requestBytes.length, request, response);
    if (written == BUFFER_STATUS_RESPONSE_TOO_SMALL) {
      int required = requiredResponseBytes(response);
      if (required <= initialCapacity || required > MAX_STATEFUL_RESPONSE_UTF8_BYTES) {
        throw new IllegalStateException("native response capacity is invalid: " + required);
      }
      response = scratch.response(required);
      written =
          invokeStatefulShadowBufferNative(
              handleId, operation, requestBytes.length, request, response);
    }
    if (written < 0) {
      throw new IllegalStateException(
          "native direct-buffer operation failed: status="
              + written
              + " ("
              + bufferStatusName(written)
              + ") operation="
              + operation);
    }
    if (written > MAX_STATEFUL_RESPONSE_UTF8_BYTES || written > response.capacity()) {
      throw new IllegalStateException("native response length is out of range: " + written);
    }
    ByteBuffer responseView = response.duplicate();
    ((Buffer) responseView).limit(written);
    return StandardCharsets.UTF_8.decode(responseView).toString();
  }

  private static String invokeLiveCashStockBuffered(
      long handleId, int operation, String requestJson) {
    Objects.requireNonNull(requestJson, "requestJson");
    if (exceedsUtf8ByteLimit(requestJson, MAX_LIVE_RUNTIME_JSON_UTF8_BYTES)) {
      throw new IllegalArgumentException(
          "live runtime request exceeds " + MAX_LIVE_RUNTIME_JSON_UTF8_BYTES + " UTF-8 bytes");
    }
    byte[] requestBytes = requestJson.getBytes(StandardCharsets.UTF_8);
    DirectBufferScratch scratch = DIRECT_BUFFER_SCRATCH.get();
    ByteBuffer request = scratch.request(requestBytes.length);
    request.put(requestBytes);
    ((Buffer) request).flip();

    int initialCapacity = Math.max(256, Math.min(MAX_LIVE_RUNTIME_RESPONSE_UTF8_BYTES, 4096));
    ByteBuffer response = scratch.response(initialCapacity);
    int written =
        invokeLiveCashStockBufferNative(
            handleId, operation, requestBytes.length, request, response);
    if (written == BUFFER_STATUS_RESPONSE_TOO_SMALL) {
      int required = requiredResponseBytes(response);
      if (required <= initialCapacity || required > MAX_LIVE_RUNTIME_RESPONSE_UTF8_BYTES) {
        throw new IllegalStateException("live native response capacity is invalid: " + required);
      }
      response = scratch.response(required);
      written =
          invokeLiveCashStockBufferNative(
              handleId, operation, requestBytes.length, request, response);
    }
    if (written < 0) {
      throw new IllegalStateException(
          "live native direct-buffer operation failed: status="
              + written
              + " operation="
              + operation);
    }
    if (written > MAX_LIVE_RUNTIME_RESPONSE_UTF8_BYTES || written > response.capacity()) {
      throw new IllegalStateException("live native response length is out of range: " + written);
    }
    ByteBuffer responseView = response.duplicate();
    ((Buffer) responseView).limit(written);
    return StandardCharsets.UTF_8.decode(responseView).toString();
  }

  private static int requiredResponseBytes(ByteBuffer response) {
    if (response.capacity() < Integer.BYTES) {
      throw new IllegalStateException("native response did not expose a required length");
    }
    int required = response.getInt(0);
    if (required < 0) {
      throw new IllegalStateException("native response required length is negative: " + required);
    }
    return required;
  }

  /** 每个 owner 线程复用小容量 direct buffer；超出保留阈值时按调用临时分配。 */
  private static final class DirectBufferScratch {
    private ByteBuffer request;
    private ByteBuffer response;

    private ByteBuffer request(int capacity) {
      if (capacity > MAX_REUSABLE_DIRECT_BUFFER_BYTES) {
        return ByteBuffer.allocateDirect(capacity);
      }
      request = reusable(request, capacity);
      ((Buffer) request).clear();
      return request;
    }

    private ByteBuffer response(int capacity) {
      if (capacity > MAX_REUSABLE_DIRECT_BUFFER_BYTES) {
        return ByteBuffer.allocateDirect(capacity);
      }
      response = reusable(response, capacity);
      ((Buffer) response).clear();
      return response;
    }

    private static ByteBuffer reusable(ByteBuffer current, int capacity) {
      if (current != null && current.capacity() >= capacity) {
        return current;
      }
      return ByteBuffer.allocateDirect(Math.max(capacity, 256));
    }
  }

  private static String bufferStatusName(int status) {
    if (status == BUFFER_STATUS_INVALID_BUFFER) {
      return "SXB-BUFFER-INVALID";
    }
    if (status == BUFFER_STATUS_INVALID_REQUEST) {
      return "SXB-BUFFER-REQUEST";
    }
    if (status == BUFFER_STATUS_RESPONSE_TOO_SMALL) {
      return "SXB-BUFFER-CAPACITY";
    }
    if (status == BUFFER_STATUS_INVALID_OPERATION) {
      return "SXB-BUFFER-OPERATION";
    }
    if (status == BUFFER_STATUS_RESPONSE_TOO_LARGE) {
      return "SXB-BUFFER-RANGE";
    }
    return "SXB-BUFFER-UNKNOWN";
  }

  private static void requireStatus(String result, String status) {
    String token = "\"status\":\"" + status + "\"";
    if (!result.contains(token)) {
      throw new IllegalStateException("native handle result was not " + status + ": " + result);
    }
  }

  private static long parseHandleId(String result) {
    String token = "\"handle_id\":";
    int offset = result.indexOf(token);
    if (offset < 0) {
      token = "\"handleId\":";
      offset = result.indexOf(token);
    }
    if (offset < 0) {
      throw new IllegalStateException("native handle result has no handle_id: " + result);
    }
    int start = offset + token.length();
    int end = start;
    while (end < result.length() && Character.isDigit(result.charAt(end))) {
      end++;
    }
    if (end == start) {
      throw new IllegalStateException("native handle result has an invalid handle_id: " + result);
    }
    try {
      return Long.parseLong(result.substring(start, end));
    } catch (NumberFormatException failure) {
      throw new IllegalStateException("native handle id is out of range: " + result, failure);
    }
  }

  private static boolean exceedsUtf8ByteLimit(String value, int maximumBytes) {
    long bytes = 0L;
    for (int index = 0; index < value.length(); ) {
      int codePoint = value.codePointAt(index);
      if (codePoint <= 0x7f) {
        bytes += 1L;
      } else if (codePoint <= 0x7ff) {
        bytes += 2L;
      } else if (codePoint <= 0xffff) {
        bytes += 3L;
      } else {
        bytes += 4L;
      }
      if (bytes > maximumBytes) {
        return true;
      }
      index += Character.charCount(codePoint);
    }
    return false;
  }

  /** 真实 live cash-stock 运行时 handle 的 owner 线程包装器。 */
  public static final class LiveCashStockHandle implements AutoCloseable {
    private final long handleId;
    private final Thread ownerThread;
    private volatile boolean closed;

    private LiveCashStockHandle(long handleId, Thread ownerThread) {
      if (handleId <= 0L) {
        throw new IllegalArgumentException("handleId must be positive");
      }
      this.handleId = handleId;
      this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
    }

    /**
     * 返回原生 live handle 身份。
     *
     * @return 正 handle id
     */
    public long handleId() {
      return handleId;
    }

    /**
     * 在 owner 线程预检一个 fenced 订单。
     *
     * @param requestJson 严格 fenced submission 请求
     * @return 稳定 live handle 响应
     */
    public String preview(String requestJson) {
      requireOwnerThread();
      return previewLiveCashStock(handleId, requestJson);
    }

    /**
     * 在 owner 线程提交一个 fenced 订单。
     *
     * @param requestJson 严格 fenced submission 请求
     * @return 稳定 live handle 响应
     */
    public String submit(String requestJson) {
      requireOwnerThread();
      return submitLiveCashStock(handleId, requestJson);
    }

    /**
     * 在 owner 线程撤销一个 fenced 订单。
     *
     * @param requestJson 严格 fenced cancellation 请求
     * @return 稳定 live handle 响应
     */
    public String cancel(String requestJson) {
      requireOwnerThread();
      return cancelLiveCashStock(handleId, requestJson);
    }

    /**
     * 在 owner 线程返回只读账户视图。
     *
     * @param requestJson 严格 fenced view 请求
     * @return 稳定 live handle 响应
     */
    public String readView(String requestJson) {
      requireOwnerThread();
      return readViewLiveCashStock(handleId, requestJson);
    }

    /**
     * 在 owner 线程返回只读风险投影。
     *
     * @param requestJson 严格 fenced risk 请求
     * @return 稳定 live handle 响应
     */
    public String readRisk(String requestJson) {
      requireOwnerThread();
      return readRiskLiveCashStock(handleId, requestJson);
    }

    /**
     * 在 owner 线程读取同一 committed observation 的宿主视图。
     *
     * @param requestJson 严格 JSON 的宿主视图请求
     * @return 稳定 live handle 响应
     */
    public String readCommittedHostView(String requestJson) {
      requireOwnerThread();
      return readCommittedHostViewLiveCashStock(handleId, requestJson);
    }

    /**
     * 在 owner 线程原子观察一个公司日。
     *
     * @param requestJson 严格 JSON 的公司日观察请求
     * @return 稳定 live handle 响应
     */
    public String observeCompanyDay(String requestJson) {
      requireOwnerThread();
      return observeCompanyDayLiveCashStock(handleId, requestJson);
    }

    /**
     * 在 owner 线程原子推进市场会话。
     *
     * @param requestJson 严格 JSON 的市场推进请求
     * @return 稳定 live handle 响应
     */
    public String advanceMarketSession(String requestJson) {
      requireOwnerThread();
      return advanceMarketSessionLiveCashStock(handleId, requestJson);
    }

    /**
     * 在 owner 线程执行一条原子终止工作流写命令。
     *
     * @param requestJson 严格 JSON 的终止工作流命令请求
     * @return 稳定 live handle 响应
     */
    public String terminationCommand(String requestJson) {
      requireOwnerThread();
      return terminationCommandLiveCashStock(handleId, requestJson);
    }

    /**
     * 在 owner 线程读取 committed 终止状态。
     *
     * @param requestJson 严格 JSON 的终止状态读取请求
     * @return 稳定 live handle 响应
     */
    public String readTerminationState(String requestJson) {
      requireOwnerThread();
      return readTerminationStateLiveCashStock(handleId, requestJson);
    }

    /**
     * 在 owner 线程读取闭合宿主运行时快照。
     *
     * @param requestJson 严格 JSON 的 ABI122 请求
     * @return 稳定 live handle 响应
     */
    public String readHostRuntimeSnapshot(String requestJson) {
      requireOwnerThread();
      return readHostRuntimeSnapshotLiveCashStock(handleId, requestJson);
    }

    /**
     * 在 owner 线程提交一条完整 NPC 终止命令。
     *
     * @param requestJson 严格 JSON 的 ABI123 请求
     * @return 稳定 live handle 响应
     */
    public String executeNpcTermination(String requestJson) {
      requireOwnerThread();
      return executeNpcTerminationLiveCashStock(handleId, requestJson);
    }

    /**
     * 在 owner 线程分页读取 Rust committed 价格历史。
     *
     * @param requestJson 严格 JSON 的 ABI124 请求
     * @return 稳定 live handle 响应
     */
    public String readHostRuntimePriceHistory(String requestJson) {
      requireOwnerThread();
      return readHostRuntimePriceHistoryLiveCashStock(handleId, requestJson);
    }

    /**
     * 在 owner 线程把完整 committed 状态导出为单个不透明快照文本。
     *
     * @return 稳定 COMMITTED_SNAPSHOT 响应
     */
    public String exportCommittedSnapshot() {
      requireOwnerThread();
      return exportCommittedSnapshotLiveCashStock(handleId);
    }

    /**
     * 在 owner 线程预留影子保证金容量。
     *
     * @param requestJson 严格 fenced margin-reserve 请求
     * @return 稳定 live handle 响应
     */
    public String reserveMarginCapacity(String requestJson) {
      requireOwnerThread();
      return reserveMarginCapacityLiveCashStock(handleId, requestJson);
    }

    /**
     * 在 owner 线程结算影子保证金容量预占。
     *
     * @param requestJson 严格 fenced margin-settle 请求
     * @return 稳定 live handle 响应
     */
    public String settleMarginCapacity(String requestJson) {
      requireOwnerThread();
      return settleMarginCapacityLiveCashStock(handleId, requestJson);
    }

    /**
     * 在 owner 线程预览一笔保证金多头订单。
     *
     * @param requestJson 严格 fenced submission 请求
     * @return 稳定 live handle 响应
     */
    public String previewMarginLong(String requestJson) {
      requireOwnerThread();
      return previewMarginLongLiveCashStock(handleId, requestJson);
    }

    /**
     * 在 owner 线程提交一笔保证金多头订单。
     *
     * @param requestJson 严格 fenced submission 请求
     * @return 稳定 live handle 响应
     */
    public String submitMarginLong(String requestJson) {
      requireOwnerThread();
      return submitMarginLongLiveCashStock(handleId, requestJson);
    }

    /**
     * 在 owner 线程提交一笔股票空头开仓委托。
     *
     * @param requestJson 严格 fenced submission 请求
     * @return 稳定 live handle 响应
     */
    public String submitOpenShort(String requestJson) {
      requireOwnerThread();
      return submitOpenShortLiveCashStock(handleId, requestJson);
    }

    /**
     * 在 owner 线程预览一笔股票空头买入回补。
     *
     * @param requestJson 严格 fenced submission 请求
     * @return 稳定 live handle 响应
     */
    public String previewCloseShort(String requestJson) {
      requireOwnerThread();
      return previewCloseShortLiveCashStock(handleId, requestJson);
    }

    /**
     * 在 owner 线程提交一笔股票空头买入回补。
     *
     * @param requestJson 严格 fenced submission 请求
     * @return 稳定 live handle 响应
     */
    public String submitCloseShort(String requestJson) {
      requireOwnerThread();
      return submitCloseShortLiveCashStock(handleId, requestJson);
    }

    /**
     * 在 owner 线程召回借券合同。
     *
     * @param requestJson 严格 fenced recall 请求
     * @return 稳定 live handle 响应
     */
    public String recallBorrow(String requestJson) {
      requireOwnerThread();
      return recallBorrowLiveCashStock(handleId, requestJson);
    }

    /**
     * 在 owner 线程执行强制买券。
     *
     * @param requestJson 严格 fenced buy-in 请求
     * @return 稳定 live handle 响应
     */
    public String executeBuyIn(String requestJson) {
      requireOwnerThread();
      return executeBuyInLiveCashStock(handleId, requestJson);
    }

    /**
     * 在 owner 线程返回完整账户快照。
     *
     * @param requestJson 严格 fenced account-snapshot 请求
     * @return 稳定 live handle 响应
     */
    public String accountSnapshot(String requestJson) {
      requireOwnerThread();
      return accountSnapshotLiveCashStock(handleId, requestJson);
    }

    /**
     * 在 owner 线程返回完整订单视图。
     *
     * @param requestJson 严格 fenced order-snapshot 请求
     * @return 稳定 live handle 响应
     */
    public String orderSnapshot(String requestJson) {
      requireOwnerThread();
      return orderSnapshotLiveCashStock(handleId, requestJson);
    }

    /**
     * 在 owner 线程返回 canonical 快照。
     *
     * @return 带 snapshotJson 的稳定 live handle 响应
     */
    public String snapshot() {
      requireOwnerThread();
      return snapshotLiveCashStock(handleId);
    }

    /**
     * 关闭原生 handle；再次调用会命中原生 tombstone。
     *
     * @return 稳定 live handle 响应
     */
    public String closeHandle() {
      requireOwnerThread();
      String result = closeLiveCashStock(handleId);
      if (result.contains("\"status\":\"CLOSED\"")) {
        closed = true;
      }
      return result;
    }

    /**
     * 判断原生关闭是否成功完成。
     *
     * @return 成功 close 响应后为 {@code true}
     */
    public boolean isClosed() {
      return closed;
    }

    /** {@inheritDoc} */
    @Override
    public void close() {
      String result = closeHandle();
      if (!result.contains("\"status\":\"CLOSED\"")
          && !result.contains("\"diagnosticCode\":\"SXB-LIVE-HANDLE-CLOSED\"")) {
        throw new IllegalStateException("live cash-stock close failed: " + result);
      }
    }

    private void requireOwnerThread() {
      if (Thread.currentThread() != ownerThread) {
        throw new IllegalStateException("live cash-stock handle must be used by its owner thread");
      }
    }
  }

  /** 原生 stateful shadow handle 的 owner 线程包装器。 */
  public static final class StatefulShadowHandle implements AutoCloseable {
    private final long handleId;
    private final Thread ownerThread;
    private volatile boolean closed;

    private StatefulShadowHandle(long handleId, Thread ownerThread) {
      if (handleId <= 0L) {
        throw new IllegalArgumentException("handleId must be positive");
      }
      this.handleId = handleId;
      this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
    }

    /**
     * 返回原生 handle 身份。
     *
     * @return 正 handle id
     */
    public long handleId() {
      return handleId;
    }

    /**
     * 在 owner 线程打开 handle。
     *
     * @return 稳定 JSON 结果
     */
    public String openShadow() {
      requireOwnerThread();
      return openStatefulShadowBuffered(handleId);
    }

    /**
     * 在 owner 线程应用一个 bounded 命令。
     *
     * @param requestJson 命令请求
     * @return 稳定 JSON 结果
     */
    public String commandShadow(String requestJson) {
      requireOwnerThread();
      return commandStatefulShadowBuffered(handleId, requestJson);
    }

    /**
     * 在 owner 线程保存 value-only shadow 进度。
     *
     * @param requestJson 保存请求
     * @return 稳定 JSON 结果
     */
    public String saveShadow(String requestJson) {
      requireOwnerThread();
      return saveStatefulShadowBuffered(handleId, requestJson);
    }

    /**
     * 在 owner 线程返回快照。
     *
     * @return 稳定 JSON 结果
     */
    public String snapshotShadow() {
      requireOwnerThread();
      return snapshotStatefulShadowBuffered(handleId);
    }

    /**
     * 关闭原生 handle；再次调用会命中原生 tombstone。
     *
     * @return 稳定 JSON 结果
     */
    public String closeShadow() {
      requireOwnerThread();
      String result = closeStatefulShadowBuffered(handleId);
      if (result.contains("\"status\":\"CLOSED\"")) {
        closed = true;
      }
      return result;
    }

    /**
     * 判断最近一次 close 调用是否成功完成。
     *
     * @return 成功 close 响应后为 {@code true}
     */
    public boolean isClosed() {
      return closed;
    }

    /** {@inheritDoc} */
    @Override
    public void close() {
      String result = closeShadow();
      if (!result.contains("\"status\":\"CLOSED\"")
          && !result.contains("\"diagnostic_code\":\"SXB-HANDLE-CLOSED\"")) {
        throw new IllegalStateException("stateful shadow close failed: " + result);
      }
    }

    private void requireOwnerThread() {
      if (Thread.currentThread() != ownerThread) {
        throw new IllegalStateException("stateful shadow handle must be used by its owner thread");
      }
    }
  }

  /** 不可变的进程内 native bridge probe 结果。 */
  public static final class ProbeResult {
    private final boolean available;
    private final int abiVersion;
    private final String library;
    private final String diagnosticCode;

    private ProbeResult(boolean available, int abiVersion, String library, String diagnosticCode) {
      this.available = available;
      this.abiVersion = abiVersion;
      this.library = library;
      this.diagnosticCode = diagnosticCode;
    }

    private static ProbeResult available(int abiVersion, String library) {
      return new ProbeResult(true, abiVersion, library, "");
    }

    /**
     * 创建一个明确的原生不可用结果。
     *
     * @param diagnosticCode 稳定诊断码
     * @return 带诊断码的不可用结果
     */
    public static ProbeResult unavailable(String diagnosticCode) {
      return new ProbeResult(false, -1, null, diagnosticCode);
    }

    /**
     * 返回加载与 ABI 校验是否成功。
     *
     * @return 仅在原生 ABI 握手成功后为 {@code true}
     */
    public boolean available() {
      return available;
    }

    /**
     * 返回协商后的 ABI 版本。
     *
     * @return 协商 ABI 版本；不可用时为 {@code -1}
     */
    public int abiVersion() {
      return abiVersion;
    }

    /**
     * 返回已加载 DLL 路径。
     *
     * @return 已加载路径；不可用时为空
     */
    public Optional<String> library() {
      return Optional.ofNullable(library);
    }

    /**
     * 返回稳定诊断码。
     *
     * @return 诊断码；成功时为空字符串
     */
    public String diagnosticCode() {
      return diagnosticCode;
    }
  }
}
