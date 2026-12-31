/*
 * 职责：承载市场数据集采集、训练样本落盘与诊断遥测适配。
 * 边界：采集只记录已提交观察值；显式开关关闭时不重写或清空既有数据。
 * 失败语义：写入失败向调用方显式报告，不把半写文件当作完整训练批次。
 */
/** Starsector 训练数据与诊断遥测适配层。 */
package org.sectorbourse.adapters.starsector.telemetry;
