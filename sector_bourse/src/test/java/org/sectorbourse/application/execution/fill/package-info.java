/**
 * 测试职责：验证应用层 staged fill 协调器、成功闭包和跨 owner 失败补偿。
 *
 * <p>边界：使用进程内故障注入，不模拟真实进程终止或物理 Save 原子性。
 */
package org.sectorbourse.application.execution.fill;
