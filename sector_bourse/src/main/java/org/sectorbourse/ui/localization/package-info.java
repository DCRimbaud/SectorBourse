/*
 * 职责：承载 UI locale 规范化、资源目录、解析结果和严格资源加载器。
 * 边界：只依赖 JDK 与稳定键，不读取业务状态，不参与存档和业务哈希。
 */
/**
 * 纯本地化资源、区域规范化与逐键回退。
 *
 * <p>本包只依赖 JDK 和稳定 UI 键，不读取业务状态，也不参与业务哈希。
 */
package org.sectorbourse.ui.localization;
