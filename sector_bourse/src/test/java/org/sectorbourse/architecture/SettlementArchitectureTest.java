/*
 * 职责：保护 NPC 终止结算契约和模块只依赖窄契约的边界。
 * 边界：不得重新引入具体兄弟服务、游戏 API 或外围适配器依赖。
 */
package org.sectorbourse.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * 与游戏无关的 NPC 终止结算切片依赖门禁。
 *
 * <p>测试固定结算契约和模块只依赖窄契约，不重新引入具体兄弟服务、游戏 API 或外围适配器。
 */
@AnalyzeClasses(packages = "org.sectorbourse", importOptions = ImportOption.DoNotIncludeTests.class)
class SettlementArchitectureTest {
  /** 结算契约必须保持只向内依赖。 */
  @ArchTest
  static final ArchRule SETTLEMENT_CONTRACTS_DO_NOT_DEPEND_OUTWARD =
      noClasses()
          .that()
          .resideInAPackage("org.sectorbourse.contracts.settlement..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.sectorbourse.modules..",
              "org.sectorbourse.adapters..",
              "org.sectorbourse.application..",
              "org.sectorbourse.ui..",
              "org.sectorbourse.bootstrap..",
              "com.fs.starfarer..",
              "org.lwjgl..");

  /** 结算模块依赖契约，而不是具体兄弟服务。 */
  @ArchTest
  static final ArchRule SETTLEMENT_MODULE_DOES_NOT_DEPEND_ON_SIBLING_MODULES =
      noClasses()
          .that()
          .resideInAPackage("org.sectorbourse.modules.settlement..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.sectorbourse.modules.company..",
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
