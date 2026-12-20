/*
 * 职责：保护公司生命周期契约和公司模块的依赖方向。
 * 边界：禁止依赖 UI、游戏 API、适配器或兄弟模块实现。
 */
package org.sectorbourse.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * Stage 3B 公司生命周期切片的依赖和禁用边界门禁。
 *
 * <p>测试固定公司契约只向内依赖，并阻止公司模块引入 UI、游戏 API、适配器或兄弟模块实现。
 */
@AnalyzeClasses(packages = "org.sectorbourse", importOptions = ImportOption.DoNotIncludeTests.class)
class Stage3BArchitectureTest {
  /** 公司契约必须保持只向内依赖。 */
  @ArchTest
  static final ArchRule COMPANY_CONTRACTS_DO_NOT_DEPEND_OUTWARD =
      noClasses()
          .that()
          .resideInAPackage("org.sectorbourse.contracts.company..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.sectorbourse.modules..",
              "org.sectorbourse.adapters..",
              "org.sectorbourse.ui..",
              "org.sectorbourse.bootstrap..",
              "com.fs.starfarer..",
              "org.lwjgl..");

  /** 公司模块保持独立于 UI、游戏 API、适配器和兄弟模块。 */
  @ArchTest
  static final ArchRule COMPANY_MODULE_DOES_NOT_DEPEND_OUTWARD =
      noClasses()
          .that()
          .resideInAPackage("org.sectorbourse.modules.company..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.sectorbourse.modules.equity..",
              "org.sectorbourse.modules.accounting..",
              "org.sectorbourse.modules.order..",
              "org.sectorbourse.adapters..",
              "org.sectorbourse.application..",
              "org.sectorbourse.ui..",
              "org.sectorbourse.bootstrap..",
              "com.fs.starfarer..",
              "org.lwjgl..")
          .allowEmptyShould(true);
}
