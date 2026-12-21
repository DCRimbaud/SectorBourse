/*
 * 职责：在 Starsector 适配层把终端现金订单票据输入转发给无状态 Rust ABI134。
 * 边界：只做协议序列化、严格响应解析和既有订单 DTO 重建，不计算票据业务规则。
 */
/** 终端现金订单票据的 Rust 协议适配边界。 */
package org.sectorbourse.adapters.starsector.trading;
