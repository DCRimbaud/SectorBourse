/*
 * 职责：独立于游戏的估值切片的依赖性和禁用边界门。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.valuation;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/** 独立于游戏的估值切片的依赖性和禁用边界门。 */
@AnalyzeClasses(packages = "org.sectorbourse", importOptions = ImportOption.DoNotIncludeTests.class)
class ValuationArchitectureTest {
  /** 估价合约仅取决于内向合约和 JDK 类型。 */
  @ArchTest
  static final ArchRule VALUATION_CONTRACTS_DO_NOT_DEPEND_OUTWARD =
      noClasses()
          .that()
          .resideInAPackage("org.sectorbourse.contracts.valuation..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.sectorbourse.modules..",
              "org.sectorbourse.adapters..",
              "org.sectorbourse.application..",
              "org.sectorbourse.domain..",
              "org.sectorbourse.ui..",
              "org.sectorbourse.bootstrap..",
              "org.sectorbourse.game..",
              "com.fs.starfarer..",
              "org.lwjgl..");

  /** 评估模块取决于合同而不是同级实施。 */
  @ArchTest
  static final ArchRule VALUATION_MODULE_DOES_NOT_DEPEND_ON_SIBLING_MODULES =
      noClasses()
          .that()
          .resideInAPackage("org.sectorbourse.modules.valuation..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.sectorbourse.modules.company..",
              "org.sectorbourse.modules.economy..",
              "org.sectorbourse.modules.equity..",
              "org.sectorbourse.modules.market..",
              "org.sectorbourse.modules.order..",
              "org.sectorbourse.modules.accounting..",
              "org.sectorbourse.modules.index..",
              "org.sectorbourse.modules.execution..",
              "org.sectorbourse.modules.participant..",
              "org.sectorbourse.modules.settlement..",
              "org.sectorbourse.adapters..",
              "org.sectorbourse.application..",
              "org.sectorbourse.domain..",
              "org.sectorbourse.ui..",
              "org.sectorbourse.bootstrap..",
              "org.sectorbourse.game..",
              "com.fs.starfarer..",
              "org.lwjgl..");
}
