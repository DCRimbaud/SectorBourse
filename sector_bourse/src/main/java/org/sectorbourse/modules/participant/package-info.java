/*
 * 职责：承载市场参与者日初引导协议与无状态传输端口。
 * 边界：只透传 typed 请求/响应，不缓存参与者状态或执行撮合。
 * 失败语义：未绑定原生调用或响应格式不符时失败关闭。
 */
/** 市场参与者引导模块。 */
package org.sectorbourse.modules.participant;
