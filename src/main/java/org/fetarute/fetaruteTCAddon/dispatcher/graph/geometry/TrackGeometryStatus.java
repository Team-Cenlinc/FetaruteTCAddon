package org.fetarute.fetaruteTCAddon.dispatcher.graph.geometry;

/** 几何认证状态；只有 VERIFIED 可以撤掉认证封锁，其余状态都不能授予通行。 */
public enum TrackGeometryStatus {
  WAITING,
  VERIFIED,
  MISSING,
  CHANGED,
  UNREADABLE
}
