/*
 * 职责：承载隔离 Save API 形状测试，验证生产 Starsector StateStore 适配器。
 * 边界：只使用动态 SectorAPI 和丢弃式 Object map，不读取或修改游戏存档。
 */

/** Save API 形状测试包。 */
package org.sectorbourse.adapters.persistence.memory;
