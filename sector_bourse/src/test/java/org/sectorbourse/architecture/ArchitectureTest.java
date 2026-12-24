/*
 * 职责：验证全仓依赖向内、模块所有权和禁止运行时副作用，并用负例夹具证明规则会拒绝违规。
 * 边界：只分析字节码，不启动游戏或访问存档；规则失败表示包边界或组合所有权发生漂移。
 */
package org.sectorbourse.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import org.junit.jupiter.api.Test;
import org.sectorbourse.archfixtures.adapters.AdapterModuleDependencyFixture;
import org.sectorbourse.archfixtures.consumer.AssemblyDependencyFixture;
import org.sectorbourse.archfixtures.contracts.ContractOutwardDependencyFixture;
import org.sectorbourse.archfixtures.modules.alpha.CrossModuleDependencyFixture;
import org.sectorbourse.archfixtures.modules.alpha.ModuleOutwardDependencyFixture;

/**
 * 全局架构门禁，固定依赖向内、模块所有权和禁止的运行时副作用。
 *
 * <p>正向规则扫描生产包，负例夹具故意制造跨模块、契约向外、组合遗漏和不稳定接口依赖，必须被同一规则 判为违规。测试不启动游戏、不读写存档；失败表示包边界、组合注册或运行时副作用契约发生漂移。
 */
@AnalyzeClasses(packages = "org.sectorbourse", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {
  /** 从内部包名推导所属模块时使用的包前缀。 */
  private static final String MODULE_PACKAGE_PREFIX = "org.sectorbourse.modules.";

  /** 测试用跨模块负例前缀。 */
  private static final String FIXTURE_MODULE_PACKAGE_PREFIX =
      "org.sectorbourse.archfixtures.modules.";

  // Stage 0 层可能只有 package-info；规则先保持启用并允许空匹配，出现首个生产类后完整生效。
  @ArchTest
  static final ArchRule DOMAIN_IS_INDEPENDENT =
      noClasses()
          .that()
          .resideInAPackage("..domain..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "..application..",
              "..adapters..",
              "..ui..",
              "..bootstrap..",
              "com.fs.starfarer..",
              "org.lwjgl..",
              "java.io..",
              "java.nio..")
          .allowEmptyShould(true);

  @ArchTest
  static final ArchRule APPLICATION_DOES_NOT_DEPEND_OUTWARD =
      noClasses()
          .that()
          .resideInAPackage("..application..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "..adapters..",
              "..ui..",
              "..bootstrap..",
              "com.fs.starfarer..",
              "org.lwjgl..",
              "java.io..",
              "java.nio..")
          .allowEmptyShould(true);

  @ArchTest
  static final ArchRule CONTRACTS_DO_NOT_DEPEND_OUTWARD =
      noClasses()
          .that()
          .resideInAPackage("..contracts..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "..application..",
              "..domain..",
              "..adapters..",
              "..ui..",
              "..bootstrap..",
              "..modules..",
              "com.fs.starfarer..",
              "org.lwjgl..");

  @ArchTest
  static final ArchRule MODULES_DO_NOT_DEPEND_OUTWARD =
      noClasses()
          .that()
          .resideInAPackage("..modules..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage("..adapters..", "..ui..", "..bootstrap..", "com.fs.starfarer..");

  @ArchTest
  static final ArchRule ADAPTERS_DO_NOT_DEPEND_INWARD =
      noClasses()
          .that()
          .resideInAPackage("..adapters..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage("..ui..", "..bootstrap..", "..modules..")
          .allowEmptyShould(true);

  @ArchTest
  static final ArchRule UI_DOES_NOT_DEPEND_ON_ADAPTERS_OR_BOOTSTRAP =
      noClasses()
          .that()
          .resideInAPackage("..ui..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage("..adapters..", "..bootstrap..")
          .allowEmptyShould(true);

  @ArchTest
  static final ArchRule BOOTSTRAP_IS_THE_ONLY_COMPOSITION_ROOT =
      noClasses()
          .that()
          .resideOutsideOfPackage("..bootstrap..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("..bootstrap..");

  @ArchTest
  static final ArchRule MODULE_TYPES_ONLY_VISIBLE_TO_BOOTSTRAP_OR_MODULES =
      noClasses()
          .that()
          .resideOutsideOfPackage("..bootstrap..")
          .and()
          .resideOutsideOfPackage("..modules..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("org.sectorbourse.modules..");

  @ArchTest
  static final ArchRule CORE_LAYERS_DO_NOT_DEPEND_ON_MODULES =
      noClasses()
          .that()
          .resideInAnyPackage("..application..", "..domain..", "..contracts..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("org.sectorbourse.modules..");

  @ArchTest
  static final ArchRule MODULES_DO_NOT_READ_OTHER_MODULE_INTERNALS =
      classes()
          .that()
          .resideInAPackage("org.sectorbourse.modules..")
          .should(notReadOtherModuleInternals(MODULE_PACKAGE_PREFIX));

  @ArchTest
  static final ArchRule NO_CONSOLE_OUTPUT = noClasses().should().accessField(System.class, "out");

  @ArchTest
  static final ArchRule NO_CONSOLE_ERROR_OUTPUT =
      noClasses().should().accessField(System.class, "err");

  @ArchTest
  static final ArchRule NO_PRINT_STACK_TRACE =
      noClasses().should().callMethod(Throwable.class, "printStackTrace");

  @Test
  void contractsRuleRejectsConcreteModuleDependency() {
    JavaClasses fixtures =
        new ClassFileImporter().importPackagesOf(ContractOutwardDependencyFixture.class);

    assertThrows(AssertionError.class, () -> CONTRACTS_DO_NOT_DEPEND_OUTWARD.check(fixtures));
    assertThrows(AssertionError.class, () -> CORE_LAYERS_DO_NOT_DEPEND_ON_MODULES.check(fixtures));
  }

  @Test
  void modulesRuleRejectsUiDependency() {
    JavaClasses fixtures =
        new ClassFileImporter().importPackagesOf(ModuleOutwardDependencyFixture.class);

    assertThrows(AssertionError.class, () -> MODULES_DO_NOT_DEPEND_OUTWARD.check(fixtures));
  }

  @Test
  void adapterRuleRejectsConcreteModuleDependency() {
    JavaClasses fixtures =
        new ClassFileImporter().importPackagesOf(AdapterModuleDependencyFixture.class);

    assertThrows(AssertionError.class, () -> ADAPTERS_DO_NOT_DEPEND_INWARD.check(fixtures));
  }

  @Test
  void compositionRootRuleRejectsNonModuleNamedFactoryDependency() {
    JavaClasses fixtures =
        new ClassFileImporter().importPackagesOf(AssemblyDependencyFixture.class);

    assertThrows(
        AssertionError.class,
        () -> MODULE_TYPES_ONLY_VISIBLE_TO_BOOTSTRAP_OR_MODULES.check(fixtures));
  }

  @Test
  void crossModuleRuleRejectsSiblingDependency() {
    JavaClasses fixtures =
        new ClassFileImporter().importPackagesOf(CrossModuleDependencyFixture.class);
    ArchRule fixtureRule =
        classes()
            .that()
            .resideInAPackage("org.sectorbourse.archfixtures.modules..")
            .should(notReadOtherModuleInternals(FIXTURE_MODULE_PACKAGE_PREFIX));

    assertThrows(AssertionError.class, () -> fixtureRule.check(fixtures));
  }

  private static ArchCondition<JavaClass> notReadOtherModuleInternals(String packagePrefix) {
    return new ArchCondition<JavaClass>("not depend on another module's internal packages") {
      @Override
      public void check(JavaClass source, ConditionEvents events) {
        String sourceModule = moduleName(source.getPackageName(), packagePrefix);
        if (sourceModule == null) {
          return;
        }
        for (Dependency dependency : source.getDirectDependenciesFromSelf()) {
          JavaClass target = dependency.getTargetClass();
          String targetModule = moduleName(target.getPackageName(), packagePrefix);
          // "modules." 之后的包段就是显式所有权边界。
          if (targetModule != null && !sourceModule.equals(targetModule)) {
            events.add(
                SimpleConditionEvent.violated(
                    source,
                    source.getName() + " reads " + target.getName() + " across module boundaries"));
          }
        }
      }
    };
  }

  private static String moduleName(String packageName, String packagePrefix) {
    if (!packageName.startsWith(packagePrefix)) {
      return null;
    }
    String remainder = packageName.substring(packagePrefix.length());
    int separator = remainder.indexOf('.');
    return separator < 0 ? remainder : remainder.substring(0, separator);
  }
}
