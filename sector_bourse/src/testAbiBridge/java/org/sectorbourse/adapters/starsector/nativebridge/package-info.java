/*
 * 职责：标记仅测试使用的 ABI 原生桥实现包，避免其进入生产 JAR。
 * 边界：只服务离线契约测试，不读取游戏状态或正式存档。
 * 失败语义：测试未提供原生库时由测试替身按显式错误关闭，不静默伪造成功。
 */
/** 仅用于离线 ABI 契约测试的同名原生桥实现。 */
package org.sectorbourse.adapters.starsector.nativebridge;
