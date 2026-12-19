/*
 * 职责：守住 uireadmodel 只依赖 contracts 与 JDK、不得反向依赖 adapter/modules/bootstrap/game API 的边界。
 * 失败诊断：优先检查新增 import 是否把读模型拉入业务写入层或游戏实现。
 * 最近修改：2026-12-08 09:17:19 +08:00
 */
package org.sectorbourse.uireadmodel;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/** UI 读模型层的依赖门禁。 */
@AnalyzeClasses(
    packages = "org.sectorbourse.uireadmodel",
    importOptions = ImportOption.DoNotIncludeTests.class)
class UiReadModelArchitectureTest {
  /** 读模型不得依赖写业务、适配器、bootstrap 或游戏实现。 */
  @ArchTest
  static final ArchRule UI_READ_MODEL_STAYS_ABOVE_IMPLEMENTATIONS =
      noClasses()
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.sectorbourse.application..",
              "org.sectorbourse.bootstrap..",
              "org.sectorbourse.domain..",
              "org.sectorbourse.modules..",
              "org.sectorbourse.adapters..",
              "com.fs.starfarer..",
              "org.lwjgl..",
              "org.luoxb..",
              "org.boxutil..",
              "shaderLib..");
}
