/*
 * 职责：保护 tick 分配、参与者和回放逻辑的依赖方向。
 * 边界：禁止核心逻辑反向依赖 UI、适配器、存档实现或不拥有的兄弟模块。
 */
package org.sectorbourse.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * tick 分配、参与者和回放的依赖方向门禁。
 *
 * <p>测试阻止核心参与者与回放逻辑反向依赖 UI、适配器、存档实现或不拥有的兄弟模块。
 */
@AnalyzeClasses(packages = "org.sectorbourse", importOptions = ImportOption.DoNotIncludeTests.class)
class ParticipantReplayArchitectureTest {
  @ArchTest
  static final ArchRule TICK_ALLOCATION_MODULE_DEPENDS_ON_CONTRACTS_ONLY =
      classes()
          .that()
          .resideInAPackage("org.sectorbourse.modules.market.allocation..")
          .should()
          .onlyDependOnClassesThat()
          .resideInAnyPackage(
              "java..",
              "org.sectorbourse.contracts..",
              "org.sectorbourse.modules.market.allocation..")
          .allowEmptyShould(true);

  @ArchTest
  static final ArchRule PARTICIPANT_MODULE_DEPENDS_ON_CONTRACTS_ONLY =
      classes()
          .that()
          .resideInAPackage("org.sectorbourse.modules.participant..")
          .should()
          .onlyDependOnClassesThat()
          .resideInAnyPackage(
              "java..",
              "sxb.protocol..",
              "org.sectorbourse.contracts..",
              "org.sectorbourse.modules.participant..");

  @ArchTest
  static final ArchRule REPLAY_MODULE_DEPENDS_ON_CONTRACTS_ONLY =
      classes()
          .that()
          .resideInAPackage("org.sectorbourse.modules.market.replay..")
          .should()
          .onlyDependOnClassesThat()
          .resideInAnyPackage(
              "java..", "org.sectorbourse.contracts..", "org.sectorbourse.modules.market.replay..")
          .allowEmptyShould(true);

  @ArchTest
  static final ArchRule NEW_MODULES_HAVE_NO_UI_ADAPTER_OR_GAME_DEPENDENCY =
      noClasses()
          .that()
          .resideInAnyPackage(
              "org.sectorbourse.modules.market.allocation..",
              "org.sectorbourse.modules.participant..",
              "org.sectorbourse.modules.market.replay..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "..adapters..", "..ui..", "..bootstrap..", "com.fs.starfarer..", "org.lwjgl..");

  @ArchTest
  static final ArchRule NEW_MODULES_CREATE_NO_PERSISTENT_ORDER_OR_RESERVATION =
      noClasses()
          .that()
          .resideInAnyPackage(
              "org.sectorbourse.modules.market.allocation..",
              "org.sectorbourse.modules.participant..",
              "org.sectorbourse.modules.market.replay..")
          .should()
          .haveSimpleNameEndingWith("OrderV2")
          .orShould()
          .haveSimpleNameEndingWith("Reservation");
}
