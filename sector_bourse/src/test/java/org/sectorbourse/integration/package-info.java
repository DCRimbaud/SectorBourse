/*
 * 职责：组合旧版兼容、钱包、账本和 StateStore 的离线 Stage 1 门禁。
 * 边界：只使用可丢弃内存夹具，不定义生产存档格式、不写旧版键或修改玩家存档。
 */
/**
 * 组合已提交 Stage 1 组件的离线端到端门禁。
 *
 * <p>测试只使用可丢弃的内存夹具，不定义生产存档格式、不写旧版状态键、不访问 Starsector 安装目录， 也不修改玩家存档。
 */
package org.sectorbourse.integration;
