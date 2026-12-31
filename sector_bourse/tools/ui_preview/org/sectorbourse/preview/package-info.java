/*
 * 职责：承载离线 UI 预览渲染、场景目录与生产数据链夹具。
 * 边界：复用生产 retained 组件与共享布局规则，不读取游戏进程或正式存档。
 * 失败语义：预览缺项或文本越界时由预览证据门禁显式失败，不回退到另一套布局。
 */
/** Sector Bourse 离线 UI 预览与夹具。 */
package org.sectorbourse.preview;
