// 用 ArchUnit 锁定离线规范哈希编码器的包边界：仅 offlinecycle 包可依赖它。
// 编码器保持包私有是实现细节，外部包导入即破坏 ABI 隔离，此规则在测试类路径之外扫描生产代码。

package org.sectorbourse.contracts.market.offlinecycle.probe;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/** 针对包私有离线规范编码器的外部包架构检查。 */
@AnalyzeClasses(packages = "org.sectorbourse", importOptions = ImportOption.DoNotIncludeTests.class)
class OfflineCanonicalHashBoundaryTest {
  /** 验证离线契约包之外没有生产代码导入该编码器。 */
  @ArchTest
  static final ArchRule CANONICAL_ENCODER_HAS_NO_EXTERNAL_DEPENDENCIES =
      noClasses()
          .that()
          .resideOutsideOfPackage("org.sectorbourse.contracts.market.offlinecycle")
          .should()
          .dependOnClassesThat()
          .haveFullyQualifiedName(
              "org.sectorbourse.contracts.market.offlinecycle.OfflineCanonicalHash");
}
