/*
 * 职责：定义绑定核心会话 runtime 聚合的已提交报价读取入口。
 * 边界：只返回当前工具和 tick 的 committed quote；不生成 UI 报价或可执行替代价格。
 */
package org.sectorbourse.bootstrap.runtime;

import org.sectorbourse.contracts.order.CashMarketQuotePort;
import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/** 绑定到单个核心会话 runtime 聚合的已提交报价读端口。 */
public interface SessionRuntimeQuotePortV1 extends CashMarketQuotePort, MutationBarrierAwareV1 {
  // 继承的报价查询在指定工具或 tick 不是当前值时返回 null。
}
