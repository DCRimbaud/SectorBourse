/*
 * 测试职责：约束 core runtime 与游戏、UI、adapter 实现的依赖方向。
 * 边界：只做静态架构断言，不构造实际游戏或存档环境。
 */
package org.sectorbourse.bootstrap.runtime;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/** 证明核心会话 runtime 不依赖游戏、UI 或特定 adapter。 */
@AnalyzeClasses(
    packages = "org.sectorbourse.bootstrap.runtime",
    importOptions = ImportOption.DoNotIncludeTests.class)
class CoreSessionRuntimeArchitectureTest {
  /** 核心 runtime 必须与游戏和 UI 包保持独立。 */
  @ArchTest
  static final ArchRule CORE_RUNTIME_DOES_NOT_DEPEND_ON_GAME_OR_UI =
      noClasses()
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "com.fs.starfarer..",
              "org.lwjgl..",
              "org.sectorbourse.ui..",
              "org.sectorbourse.adapters.starsector..");
}
