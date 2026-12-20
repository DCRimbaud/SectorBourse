/*
 * 职责：为 ABI117 单个已关闭市场日生成公司日观察对象。
 * 边界：只读取当前 Rust 权威已提交的公司生命周期与停产基线，不提交任何公司或市场状态。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

@FunctionalInterface
public interface RustCompanyDayObservationSourceV1 {
  /**
   * 读取当前同一权威的 committed 公司状态并生成一个关闭日的原始观察。
   *
   * @param authority 正在推进的 Rust 交易权威
   * @param closedMarketDay 即将关闭的市场日
   * @return 严格 JSON 公司日观察对象
   */
  String observationJson(RustTradingAuthorityV1 authority, long closedMarketDay);
}
