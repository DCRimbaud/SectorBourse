/*
 * 职责：依赖性门使股票风险计算独立于演示和平台。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.risk;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/** 依赖性门使股票风险计算独立于演示和平台。 */
@AnalyzeClasses(packages = "org.sectorbourse", importOptions = ImportOption.DoNotIncludeTests.class)
class RiskArchitectureTest {
  /** 风险合约可能仅取决于内向合约和 JDK 类型。 */
  @ArchTest
  static final ArchRule RISK_CONTRACTS_DO_NOT_DEPEND_OUTWARD =
      noClasses()
          .that()
          .resideInAPackage("org.sectorbourse.contracts.risk..")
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

  /** 纯风险模块不得依赖于同级实现或外部层。 */
  @ArchTest
  static final ArchRule RISK_MODULE_DOES_NOT_DEPEND_OUTWARD =
      noClasses()
          .that()
          .resideInAPackage("org.sectorbourse.modules.risk..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.sectorbourse.modules.accounting..",
              "org.sectorbourse.modules.company..",
              "org.sectorbourse.modules.economy..",
              "org.sectorbourse.modules.equity..",
              "org.sectorbourse.modules.execution..",
              "org.sectorbourse.modules.index..",
              "org.sectorbourse.modules.market..",
              "org.sectorbourse.modules.order..",
              "org.sectorbourse.modules.participant..",
              "org.sectorbourse.modules.save..",
              "org.sectorbourse.modules.settlement..",
              "org.sectorbourse.modules.valuation..",
              "org.sectorbourse.adapters..",
              "org.sectorbourse.application..",
              "org.sectorbourse.domain..",
              "org.sectorbourse.ui..",
              "org.sectorbourse.bootstrap..",
              "org.sectorbourse.game..",
              "com.fs.starfarer..",
              "org.lwjgl..")
          .allowEmptyShould(true);
}
