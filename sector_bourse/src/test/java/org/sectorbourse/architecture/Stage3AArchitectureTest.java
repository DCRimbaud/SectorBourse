/*
 * 职责：固定账户、订单、交易应用和估值投影的依赖向内规则。
 * 边界：订单模块不得依赖 UI、适配器、游戏 API 或存档实现。
 */
package org.sectorbourse.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * Stage 3A 现金订单切片的依赖方向门禁。
 *
 * <p>测试固定账户、订单、交易应用和估值投影只能向内依赖，并禁止订单模块引入 UI、适配器、游戏 API 或存档实现。
 */
@AnalyzeClasses(packages = "org.sectorbourse", importOptions = ImportOption.DoNotIncludeTests.class)
class Stage3AArchitectureTest {
  /** 账户契约必须保持只向内依赖。 */
  @ArchTest
  static final ArchRule ACCOUNT_CONTRACTS_DO_NOT_DEPEND_OUTWARD =
      noClasses()
          .that()
          .resideInAPackage("org.sectorbourse.contracts.account..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.sectorbourse.modules..",
              "org.sectorbourse.adapters..",
              "org.sectorbourse.ui..",
              "org.sectorbourse.bootstrap..",
              "com.fs.starfarer..")
          .allowEmptyShould(true);

  /** 订单契约必须保持只向内依赖。 */
  @ArchTest
  static final ArchRule ORDER_CONTRACTS_DO_NOT_DEPEND_OUTWARD =
      noClasses()
          .that()
          .resideInAPackage("org.sectorbourse.contracts.order..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.sectorbourse.modules..",
              "org.sectorbourse.adapters..",
              "org.sectorbourse.ui..",
              "org.sectorbourse.bootstrap..",
              "com.fs.starfarer..");

  /** 交易应用只能依赖向内契约。 */
  @ArchTest
  static final ArchRule TRADING_APPLICATION_DOES_NOT_DEPEND_OUTWARD =
      noClasses()
          .that()
          .resideInAPackage("org.sectorbourse.application.trading..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.sectorbourse.modules..",
              "org.sectorbourse.adapters..",
              "org.sectorbourse.ui..",
              "org.sectorbourse.bootstrap..",
              "com.fs.starfarer..",
              "org.lwjgl..");

  /** 订单模块不得依赖 UI、适配器、游戏 API 或存档 API。 */
  @ArchTest
  static final ArchRule ORDER_MODULE_DOES_NOT_DEPEND_OUTWARD =
      noClasses()
          .that()
          .resideInAPackage("org.sectorbourse.modules.order..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.sectorbourse.adapters..",
              "org.sectorbourse.ui..",
              "org.sectorbourse.bootstrap..",
              "com.fs.starfarer..",
              "org.lwjgl..")
          .allowEmptyShould(true);

  /** 会计估值模块只能依赖向内契约和自身投影。 */
  @ArchTest
  static final ArchRule ACCOUNTING_MODULE_DOES_NOT_DEPEND_OUTWARD =
      noClasses()
          .that()
          .resideInAPackage("org.sectorbourse.modules.accounting..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.sectorbourse.adapters..",
              "org.sectorbourse.application.trading..",
              "org.sectorbourse.modules.order..",
              "org.sectorbourse.ui..",
              "org.sectorbourse.bootstrap..",
              "com.fs.starfarer..",
              "org.lwjgl..");
}
