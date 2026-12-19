/*
 * 职责：把 Starsector 实时经济对象只读转换为项目不可变快照和分类输入。
 * 边界：所有观察在战役主线程完成，快照不持有游戏 API 引用，也不形成第二业务状态。
 */
/** 将 Starsector 实时经济对象只读转换为项目不可变快照。 */
package org.sectorbourse.adapters.starsector.observation;
