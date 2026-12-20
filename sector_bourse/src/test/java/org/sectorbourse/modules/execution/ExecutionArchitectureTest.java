/*
 * 职责：用于分阶段账本和执行切片的显式依赖方向门。
 * 边界：测试使用确定性内存夹具，覆盖成功、失败和边界路径，不访问正式存档或游戏进程。
 */
package org.sectorbourse.modules.execution;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/** 用于分阶段账本和执行切片的显式依赖方向门。 */
@AnalyzeClasses(packages = "org.sectorbourse", importOptions = ImportOption.DoNotIncludeTests.class)
class ExecutionArchitectureTest {
  /** 执行合约仍然是纯粹的合约数据和端口。 */
  @ArchTest
  static final ArchRule EXECUTION_CONTRACTS_DO_NOT_DEPEND_OUTWARD =
      noClasses()
          .that()
          .resideInAPackage("org.sectorbourse.contracts.execution..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.sectorbourse.modules..",
              "org.sectorbourse.adapters..",
              "org.sectorbourse.ui..",
              "org.sectorbourse.bootstrap..");

  /** 纯粹的规划器仅依赖于适配器和组合的内部。 */
  @ArchTest
  static final ArchRule EXECUTION_MODULE_DOES_NOT_DEPEND_OUTWARD =
      noClasses()
          .that()
          .resideInAPackage("org.sectorbourse.modules.execution..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.sectorbourse.adapters..",
              "org.sectorbourse.ui..",
              "org.sectorbourse.bootstrap..")
          .allowEmptyShould(true);

  /** 会计分期不得吸收市场或执行模块的内部因素。 */
  @ArchTest
  static final ArchRule ACCOUNTING_STAGING_DOES_NOT_READ_SIBLING_MODULES =
      noClasses()
          .that()
          .resideInAPackage("org.sectorbourse.modules.accounting..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.sectorbourse.modules.market..",
              "org.sectorbourse.modules.execution..",
              "org.sectorbourse.adapters..",
              "org.sectorbourse.ui..",
              "org.sectorbourse.bootstrap..");
}
