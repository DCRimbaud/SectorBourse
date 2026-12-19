// 保护开盘余额请求、领取状态、日志快照和幂等身份。
// 失败时应检查来源证据、金额边界和已应用意图的重复执行。
/** 针对显式期初余额声明的定向契约测试。 */
package org.sectorbourse.contracts.opening;
