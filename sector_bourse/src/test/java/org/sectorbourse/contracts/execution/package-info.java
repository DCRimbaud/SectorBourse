// 保护执行意图、排序键、成交提案和余量策略的不可变边界。
// 失败时应检查订单类型与价格字段组合以及执行排序是否确定。
/** 针对不可变的 Stage 2 执行投影契约的测试。 */
package org.sectorbourse.contracts.execution;
