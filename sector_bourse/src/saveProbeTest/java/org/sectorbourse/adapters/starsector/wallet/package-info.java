/*
 * 职责：承载玩家钱包只读适配与授信策略的离线探针测试。
 * 边界：只验证权威观察值到 UI 只读视图的映射，不提交真实资金变更。
 * 失败语义：字段缺失或越界必须显式失败。
 */
/** Starsector 钱包适配离线探针测试。 */
package org.sectorbourse.adapters.starsector.wallet;
