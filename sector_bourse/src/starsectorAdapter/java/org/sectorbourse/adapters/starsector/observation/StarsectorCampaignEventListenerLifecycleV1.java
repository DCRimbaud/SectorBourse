/*
 * 职责：在 Sector listener 列表中建立唯一、仅属于当前 journal 的 Campaign listener。
 * 输入/输出：输入 SectorAPI 或可测试 registry port 与当前 journal；输出 ADDED/REUSED/REPAIRED。
 * 边界：按完整类名识别本模组 listener，不按接口类型误删第三方；不保留 MarketAPI 或舰队引用。
 * 失败语义：registry 读取/增删失败向调用方抛出，由游戏 adapter 记录短诊断并继续无 listener 运行。
 * 线程/生命周期：只允许 Campaign 主线程调用；同一 journal 原地复用，换会话时移除旧 listener 并创建新实例。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.adapters.starsector.observation;

import com.fs.starfarer.api.campaign.CampaignEventListener;
import com.fs.starfarer.api.campaign.SectorAPI;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Campaign listener 的单实例注册与按 journal 会话替换 owner。 */
public final class StarsectorCampaignEventListenerLifecycleV1 {
  private static final String LISTENER_CLASS_NAME =
      StarsectorCampaignEventJournalListenerV1.class.getName();

  private StarsectorCampaignEventListenerLifecycleV1() {}

  /**
   * 确保 sector 中恰好存在一个当前 listener，并绑定 journal。
   *
   * @param sector 当前战役 sector
   * @param journal 当前会话 journal
   * @return 注册结果
   */
  public static RegistrationResultV1 ensureRegistered(
      SectorAPI sector, StarsectorCampaignEventJournalV1 journal) {
    Objects.requireNonNull(sector, "sector");
    Objects.requireNonNull(journal, "journal");
    return ensureRegistered(new SectorRegistryPortV1(sector), journal);
  }

  /**
   * 从 sector 中移除全部本模组 Campaign listener。
   *
   * @param sector 当前战役 sector
   * @return 移除数量
   */
  public static int removeAll(SectorAPI sector) {
    Objects.requireNonNull(sector, "sector");
    return removeAll(new SectorRegistryPortV1(sector));
  }

  static RegistrationResultV1 ensureRegistered(
      RegistryPortV1 port, StarsectorCampaignEventJournalV1 journal) {
    Objects.requireNonNull(port, "port");
    Objects.requireNonNull(journal, "journal");
    List<Object> managed = managedListeners(port.listenersCopy());
    StarsectorCampaignEventJournalListenerV1 current = null;
    boolean repaired = false;
    for (Object listener : managed) {
      if (current == null
          && listener instanceof StarsectorCampaignEventJournalListenerV1
          && ((StarsectorCampaignEventJournalListenerV1) listener).isAttachedTo(journal)) {
        current = (StarsectorCampaignEventJournalListenerV1) listener;
        continue;
      }
      if (listener instanceof StarsectorCampaignEventJournalListenerV1) {
        ((StarsectorCampaignEventJournalListenerV1) listener).detach();
      }
      port.remove(listener);
      repaired = true;
    }
    if (current == null) {
      current = new StarsectorCampaignEventJournalListenerV1();
      port.add(current);
      current.attach(journal);
      return repaired ? RegistrationResultV1.REPAIRED : RegistrationResultV1.ADDED;
    }
    return repaired ? RegistrationResultV1.REPAIRED : RegistrationResultV1.REUSED;
  }

  static int removeAll(RegistryPortV1 port) {
    Objects.requireNonNull(port, "port");
    int removed = 0;
    for (Object listener : managedListeners(port.listenersCopy())) {
      if (listener instanceof StarsectorCampaignEventJournalListenerV1) {
        ((StarsectorCampaignEventJournalListenerV1) listener).detach();
      }
      port.remove(listener);
      removed++;
    }
    return removed;
  }

  private static List<Object> managedListeners(List<?> source) {
    Objects.requireNonNull(source, "listeners");
    List<Object> result = new ArrayList<Object>();
    for (Object listener : source) {
      if (listener != null && LISTENER_CLASS_NAME.equals(listener.getClass().getName())) {
        result.add(listener);
      }
    }
    return result;
  }

  /** 最小 registry port，便于离线验证重复注册、旧实例移除和 sink 重绑。 */
  public interface RegistryPortV1 {
    List<?> listenersCopy();

    void add(StarsectorCampaignEventJournalListenerV1 listener);

    void remove(Object listener);
  }

  /** 一次 ensure 操作的结果。 */
  public enum RegistrationResultV1 {
    ADDED,
    REUSED,
    REPAIRED
  }

  private static final class SectorRegistryPortV1 implements RegistryPortV1 {
    private final SectorAPI sector;

    private SectorRegistryPortV1(SectorAPI sector) {
      this.sector = sector;
    }

    @Override
    public List<?> listenersCopy() {
      List<Object> result = new ArrayList<Object>(sector.getAllListeners());
      List<CampaignEventListener> managed =
          sector.getListenerManager().getListeners(CampaignEventListener.class);
      if (managed != null) {
        for (CampaignEventListener listener : managed) {
          if (!containsIdentity(result, listener)) {
            result.add(listener);
          }
        }
      }
      return result;
    }

    @Override
    public void add(StarsectorCampaignEventJournalListenerV1 listener) {
      sector.addListener(listener);
    }

    @Override
    public void remove(Object listener) {
      Throwable sectorFailure = null;
      try {
        if (listener instanceof CampaignEventListener) {
          sector.removeListener((CampaignEventListener) listener);
        }
      } catch (RuntimeException | LinkageError failure) {
        sectorFailure = failure;
      }
      try {
        sector.getListenerManager().removeListener(listener);
      } catch (RuntimeException | LinkageError managerFailure) {
        if (sectorFailure != null) {
          managerFailure.addSuppressed(sectorFailure);
        }
        throw managerFailure;
      }
      // 旧类加载器实例可能无法转换到当前接口；只要 manager 移除成功就不需要升级失败。
    }

    private static boolean containsIdentity(List<Object> listeners, Object candidate) {
      for (Object listener : listeners) {
        if (listener == candidate) {
          return true;
        }
      }
      return false;
    }
  }
}
