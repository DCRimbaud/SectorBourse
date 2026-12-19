/**
 * 测试职责：验证公司目录股票主键迁移影响只读、稳定且覆盖所有 persisted owner。
 *
 * <p>边界：只使用内存 runtime 夹具，不读取 UI、Starsector 或正式存档。
 */
package org.sectorbourse.application.company;
