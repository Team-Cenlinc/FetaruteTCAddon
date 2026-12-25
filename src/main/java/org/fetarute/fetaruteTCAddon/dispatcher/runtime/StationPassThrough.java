package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

/** 同步越站处理的作用域。越站仍需推进交路并向时刻表报告到发， 换模器和乘客观察者则必须知道本站没有实际停靠。作用域不跨调度任务。 */
public final class StationPassThrough {
  private static final ThreadLocal<Boolean> PASSING = new ThreadLocal<>();

  private StationPassThrough() {}

  /** 当前是否正在处理越站的到发回调。 */
  public static boolean active() {
    return Boolean.TRUE.equals(PASSING.get());
  }

  /** 在同一作用域中处理到达与发车，嵌套调用及异常退出均恢复外层状态。 */
  public static void run(Runnable stops) {
    if (active()) {
      stops.run();
      return;
    }
    PASSING.set(true);
    try {
      stops.run();
    } finally {
      PASSING.remove();
    }
  }
}
