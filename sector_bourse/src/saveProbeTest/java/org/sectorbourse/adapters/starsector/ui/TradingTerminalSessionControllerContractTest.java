/*
 * 职责：锁定交易终端入口与粗粒度会话控制器的组合边界以及热路径常量约束。
 * 边界：只读取反射元数据，不初始化对话框、游戏全局对象、OpenGL 或运行时。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.ui.ButtonAPI;
import com.fs.starfarer.api.ui.CustomPanelAPI;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.ui.PositionAPI;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import java.awt.Color;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.uireadmodel.CompanyCatalogMigrationUiPort;

class TradingTerminalSessionControllerContractTest {
  @Test
  void pluginComposesOneControllerInsteadOfOwningProvidersOrSessionState() {
    Field[] pluginFields = TradingTerminalDialogPlugin.class.getDeclaredFields();
    long controllerFields =
        Arrays.stream(pluginFields)
            .filter(field -> field.getType() == TradingTerminalSessionController.class)
            .count();
    assertEquals(1L, controllerFields);
    Field controller =
        Arrays.stream(pluginFields)
            .filter(field -> field.getType() == TradingTerminalSessionController.class)
            .findFirst()
            .orElseThrow();
    assertTrue(Modifier.isFinal(controller.getModifiers()));
    assertTrue(Modifier.isPrivate(controller.getModifiers()));

    assertFalse(
        Arrays.stream(pluginFields)
            .map(Field::getType)
            .anyMatch(
                type ->
                    type == TerminalSnapshotProvider.class
                        || type == TradingSessionProvider.class
                        || type == TradingCommandProvider.class
                        || type == PersistenceStatusProvider.class
                        || type == CompanyCatalogMigrationUiPort.class
                        || type == TerminalUiRuntimeLog.class));
  }

  @Test
  void pluginHasNoMutableStaticColorState() {
    assertFalse(
        Arrays.stream(TradingTerminalDialogPlugin.class.getDeclaredFields())
            .anyMatch(
                field ->
                    Modifier.isStatic(field.getModifiers())
                        && !Modifier.isFinal(field.getModifiers())
                        && Color.class.isAssignableFrom(field.getType())));
  }

  @Test
  void controllerOwnsSessionStateWithoutRetainedGameUiObjects() {
    assertFalse(
        InteractionDialogPlugin.class.isAssignableFrom(TradingTerminalSessionController.class));
    Field[] controllerFields = TradingTerminalSessionController.class.getDeclaredFields();
    assertFalse(
        Arrays.stream(controllerFields)
            .anyMatch(field -> field.getType() == TradingTerminalDialogPlugin.class));
    Set<Class<?>> retainedUiTypes =
        Set.of(
            UiRoot.class,
            LabelAPI.class,
            ButtonAPI.class,
            CustomPanelAPI.class,
            PositionAPI.class,
            TooltipMakerAPI.class,
            InputEventAPI.class);
    assertFalse(
        Arrays.stream(controllerFields)
            .map(Field::getType)
            .anyMatch(
                type ->
                    retainedUiTypes.stream()
                        .anyMatch(forbidden -> forbidden.isAssignableFrom(type))));
  }
}
