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
  /** 旧估值服务包不得重新出现生产实现。 */
  @ArchTest
  static final ArchRule OLD_VALUATION_BUSINESS_PACKAGE_IS_REMOVED =
      noClasses()
          .that()
          .resideInAnyPackage(
              "org.sectorbourse.modules.valuation..", "org.sectorbourse.contracts.valuation..")
          .should()
          .haveSimpleNameEndingWith("V1")
          .allowEmptyShould(true);
}
