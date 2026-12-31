/*
 * 职责：承载 Starsector 交易终端 UI 适配层的离线契约测试。
 * 边界：测试不启动游戏、不写入正式存档，只验证布局、日期格式化与只读契约。
 * 失败语义：契约不满足时直接失败，不跳过关键边界场景。
 */
/** Starsector UI 适配层测试。 */
package org.sectorbourse.adapters.starsector.ui;
