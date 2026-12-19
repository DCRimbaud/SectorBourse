/*
 * 职责：使用确定性假货和现有内存账本进行离线钱包传奇测试。 这些测试从不读取 Starsector 安装、正式保存、舰队钱包、UI 或网络。 故障注入仅限于此测试包下的包私有适配器。
 * 边界：钱包 saga 拥有 intent、journal 和补偿权威；外部钱包写入必须幂等，未知结果不得自动重试。
 */
/**
 * 使用确定性假货和现有内存账本进行离线钱包传奇测试。
 *
 * <p>这些测试从不读取 Starsector 安装、正式保存、舰队钱包、UI 或网络。 故障注入仅限于此测试包下的包私有适配器。
 */
package org.sectorbourse.modules.accounting.wallet;
