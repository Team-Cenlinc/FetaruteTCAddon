package org.fetarute.fetaruteTCAddon.dispatcher.runtime.control;

import com.bergerkiller.bukkit.tc.properties.TrainProperties;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.bukkit.plugin.java.JavaPlugin;
import org.fetarute.fetaruteTCAddon.FetaruteTCAddon;

/**
 * 经插件实例转发的控制权。
 *
 * <p>执行层对象（控车执行器、TrainCarts 句柄）在很多地方临时创建，拿不到插件引用；这里第一次使用时找到插件，之后每次转发给它当前的控制权。
 * 找不到插件（单元测试、插件未启用）时一律视为自动运行；转发出现异常时也按自动运行处理，不让控制权问题把列车冻住。
 *
 * <p>正在调车（{@link ShuntingRegistry}）的列车与驾驶员接管同样算作人工控制，不经驾驶会话。
 */
final class PluginControlAuthority implements ControlAuthority {

  /** 与控制权入口一起绑定调车查询，避免首次共享准入才加载登记表。每次调用都查当前车名。 */
  private static final Predicate<String> SHUNTING = ShuntingRegistry::isShunting;

  static final PluginControlAuthority INSTANCE = new PluginControlAuthority();

  private volatile boolean resolved;
  private volatile Supplier<ControlAuthority> source;

  private PluginControlAuthority() {}

  private ControlAuthority delegate() {
    if (!resolved) {
      resolve();
    }
    Supplier<ControlAuthority> current = source;
    if (current == null) {
      return NONE;
    }
    ControlAuthority authority = current.get();
    return authority == null ? NONE : authority;
  }

  private synchronized void resolve() {
    if (resolved) {
      return;
    }
    try {
      JavaPlugin plugin = JavaPlugin.getProvidingPlugin(ControlAuthority.class);
      if (plugin instanceof FetaruteTCAddon addon) {
        source = addon::getControlAuthority;
      }
    } catch (RuntimeException | LinkageError ex) {
      source = null;
    }
    resolved = true;
  }

  /** 原有调度容错时可继续自动运行，附加试验则在找不到控制权或查询异常时让位。 */
  @Override
  public boolean permitsBrakeTrial(TrainProperties properties) {
    try {
      if (!resolved) {
        resolve();
      }
      var current = source;
      return current != null && current.get().permitsBrakeTrial(properties);
    } catch (RuntimeException | LinkageError unavailable) {
      return false;
    }
  }

  @Override
  public boolean holdsForSection(TrainProperties properties) {
    try {
      return delegate().holdsForSection(properties);
    } catch (RuntimeException | LinkageError unavailable) {
      return false;
    }
  }

  @Override
  public boolean isDriverControlled(TrainProperties properties) {
    try {
      return properties != null
          && (SHUNTING.test(properties.getTrainName())
              || delegate().isDriverControlled(properties));
    } catch (RuntimeException ex) {
      return false;
    }
  }

  @Override
  public boolean isDriverControlledName(String trainName) {
    try {
      return trainName != null
          && (SHUNTING.test(trainName) || delegate().isDriverControlledName(trainName));
    } catch (RuntimeException ex) {
      return false;
    }
  }

  @Override
  public Optional<DriverSignalPreview> driverPreview(TrainProperties properties) {
    try {
      return delegate().driverPreview(properties);
    } catch (RuntimeException ignored) {
      return Optional.empty();
    }
  }

  @Override
  public boolean needsAtoCurve(TrainProperties properties) {
    try {
      return delegate().needsAtoCurve(properties);
    } catch (RuntimeException ignored) {
      return false;
    }
  }

  @Override
  public void observeAtoCurve(
      TrainProperties properties,
      double limitBps,
      double accelBps2,
      SpeedEnvelope envelope,
      int ttlTicks) {
    try {
      delegate().observeAtoCurve(properties, limitBps, accelBps2, envelope, ttlTicks);
    } catch (RuntimeException ignored) {
      // 评分采样失败不得打断控车，旧样本随斜坡一起过期。
    }
  }

  @Override
  public void publish(TrainProperties properties, DriverDirective directive) {
    try {
      delegate().publish(properties, directive);
    } catch (RuntimeException ignored) {
      // 交给驾驶员失败时由驾驶侧的指令过期保护兜底。
    }
  }

  @Override
  public void interrupt(TrainProperties properties, DriverInterrupt interrupt) {
    try {
      delegate().interrupt(properties, interrupt);
    } catch (RuntimeException ignored) {
      // 同上。
    }
  }

  @Override
  public void requestHandback(String trainName, String reason) {
    try {
      delegate().requestHandback(trainName, reason);
    } catch (RuntimeException ignored) {
      // 同上。
    }
  }

  @Override
  public boolean driverOperatesDoors(TrainProperties properties) {
    try {
      return properties != null && delegate().driverOperatesDoors(properties);
    } catch (RuntimeException ex) {
      return false;
    }
  }

  @Override
  public boolean holdDeparture(TrainProperties properties) {
    try {
      return delegate().holdDeparture(properties);
    } catch (RuntimeException ex) {
      return false;
    }
  }

  @Override
  public boolean takeTurnback(TrainProperties properties) {
    try {
      return delegate().takeTurnback(properties);
    } catch (RuntimeException ex) {
      return false;
    }
  }

  @Override
  public boolean awaitingDriver(String trainName) {
    try {
      return delegate().awaitingDriver(trainName);
    } catch (RuntimeException ex) {
      return false;
    }
  }

  @Override
  public boolean awaitingTurnback(String trainName) {
    try {
      return delegate().awaitingTurnback(trainName);
    } catch (RuntimeException ex) {
      return false;
    }
  }

  @Override
  public boolean hasDriver(String trainName) {
    try {
      return delegate().hasDriver(trainName);
    } catch (RuntimeException ex) {
      return false;
    }
  }

  @Override
  public boolean guardOperatesDoors(TrainProperties properties) {
    try {
      return delegate().guardOperatesDoors(properties);
    } catch (RuntimeException ex) {
      return false;
    }
  }

  @Override
  public boolean holdForGuard(TrainProperties properties, boolean exitOpen) {
    try {
      return delegate().holdForGuard(properties, exitOpen);
    } catch (RuntimeException ex) {
      // 问不到车掌时不扣车：车掌那边的时限本来也会放行。
      return false;
    }
  }

  @Override
  public void stationStopStarted(TrainProperties properties) {
    try {
      delegate().stationStopStarted(properties);
    } catch (RuntimeException ignored) {
      // 通知不到只影响驾驶侧的发车确认计时，不影响停站本身。
    }
  }

  @Override
  public void beginStationStop(TrainProperties properties, DriverStationStop stop) {
    try {
      delegate().beginStationStop(properties, stop);
    } catch (RuntimeException ignored) {
      // 同上。
    }
  }
}
