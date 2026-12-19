/**
 * 内存 fill-staged commit 适配器与组合 runtime。
 *
 * <p>包内适配器在协调器最终阶段前保持候选私有，校验不透明候选引用身份，并在组合为单个 fill 聚合时共享调用方持有的变更屏障。公开 runtime 是唯一受支持组装与提交
 * façade；Stage 3 提交需要 生命周期签发的 authority permit，候选生命周期操作和 lot 证据旁路不属于公开接口。已提交 mark 适配器只暴露从当前已提交
 * runtime 状态重建的 clean mark，校验对象证据并提供统一已提交市场时钟； 绝不接受可执行订单价格或 UI 值。
 */
package org.sectorbourse.adapters.persistence.memory.execution;
