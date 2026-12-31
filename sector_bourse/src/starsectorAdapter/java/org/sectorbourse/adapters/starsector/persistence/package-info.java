/*
 * 职责：承载 Starsector 存档键、只读快照仓储与战役启动恢复适配。
 * 边界：只通过显式宿主端口读写当前战役；不直接修改账务或市场权威状态。
 * 失败语义：键缺失、快照损坏或版本不兼容时按调用方契约关闭，不生成伪造状态。
 */
/** Starsector 持久化适配层。 */
package org.sectorbourse.adapters.starsector.persistence;
