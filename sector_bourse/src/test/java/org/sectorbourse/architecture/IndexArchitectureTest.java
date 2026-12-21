/*
 * 职责：固定 PXCI index 契约向内和模块不依赖具体兄弟服务的架构边界。
 * 边界：规则只扫描生产类，测试不启动市场或读取游戏 API。
 */
package org.sectorbourse.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * 与游戏无关的 PXCI 指数切片的依赖和禁用边界门禁。
 *
 * <p>测试固定契约只向内依赖、index 模块不得依赖具体兄弟服务，防止禁用入口重新耦合外围实现。
 */
@AnalyzeClasses(packages = "org.sectorbourse", importOptions = ImportOption.DoNotIncludeTests.class)
class IndexArchitectureTest {
  /** 指数契约必须保持只向内依赖。 */
  @ArchTest
  static final ArchRule INDEX_CONTRACTS_DO_NOT_DEPEND_OUTWARD =
      noClasses()
          .that()
          .resideInAPackage("org.sectorbourse.contracts.index..")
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
              "org.lwjgl..")
          .allowEmptyShould(true);

  /** 指数模块只能依赖窄契约，不能依赖具体兄弟服务。 */
  @ArchTest
  static final ArchRule INDEX_MODULE_DOES_NOT_DEPEND_OUTWARD =
      noClasses()
          .that()
          .resideInAPackage("org.sectorbourse.modules.index..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.sectorbourse.modules.company..",
              "org.sectorbourse.modules.accounting..",
              "org.sectorbourse.modules.order..",
              "org.sectorbourse.modules.equity..",
              "org.sectorbourse.modules.execution..",
              "org.sectorbourse.modules.market..",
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
