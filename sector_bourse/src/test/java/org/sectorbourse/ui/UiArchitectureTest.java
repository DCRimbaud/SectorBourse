/*
 * 职责：守住纯 UI 层不得依赖内核、适配器、bootstrap 或游戏 API 的边界。
 * 失败诊断：先检查新增 import、构造参数和类型签名是否把呈现层拉向外层实现。
 */
package org.sectorbourse.ui;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/** 纯 UI 观察层的依赖门禁。 */
@AnalyzeClasses(
    packages = "org.sectorbourse.ui",
    importOptions = ImportOption.DoNotIncludeTests.class)
class UiArchitectureTest {
  /** UI 模型和端口不得依赖业务内核、适配器、bootstrap 或游戏 API。 */
  @ArchTest
  static final ArchRule UI_DOES_NOT_DEPEND_ON_KERNEL_ADAPTER_OR_GAME =
      noClasses()
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.sectorbourse.application..",
              "org.sectorbourse.bootstrap..",
              "org.sectorbourse.contracts..",
              "org.sectorbourse.domain..",
              "org.sectorbourse.modules..",
              "org.sectorbourse.adapters..",
              "com.fs.starfarer..",
              "org.lwjgl..",
              "org.luoxb..",
              "org.boxutil..",
              "shaderLib..");
}
