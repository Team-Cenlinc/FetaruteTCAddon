package org.fetarute.fetaruteTCAddon.storage.provider;

import java.lang.reflect.Proxy;
import org.fetarute.fetaruteTCAddon.call.repository.PendingCallRepository;
import org.fetarute.fetaruteTCAddon.company.repository.CompanyMemberInviteRepository;
import org.fetarute.fetaruteTCAddon.company.repository.CompanyMemberRepository;
import org.fetarute.fetaruteTCAddon.company.repository.CompanyRepository;
import org.fetarute.fetaruteTCAddon.company.repository.ControlZoneRepository;
import org.fetarute.fetaruteTCAddon.company.repository.LineRepository;
import org.fetarute.fetaruteTCAddon.company.repository.OperatorHistoryRepository;
import org.fetarute.fetaruteTCAddon.company.repository.OperatorRepository;
import org.fetarute.fetaruteTCAddon.company.repository.PlayerIdentityRepository;
import org.fetarute.fetaruteTCAddon.company.repository.RouteRepository;
import org.fetarute.fetaruteTCAddon.company.repository.RouteStopRepository;
import org.fetarute.fetaruteTCAddon.company.repository.StationGroupRepository;
import org.fetarute.fetaruteTCAddon.company.repository.StationRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.consist.ConsistPlanRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.portal.PortalLinkRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailComponentCautionRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailEdgeOverrideRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailEdgeRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailGraphSnapshotRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailInterlockingSnapshotRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailNodeRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.graph.repository.RailPendingRebuildCellRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.plan.TimetablePlanRepository;
import org.fetarute.fetaruteTCAddon.dispatcher.schedule.timetable.repository.TimetableRepository;
import org.fetarute.fetaruteTCAddon.display.pids.bulletin.repository.PidsBulletinRepository;
import org.fetarute.fetaruteTCAddon.display.pids.screen.repository.PidsScreenRepository;
import org.fetarute.fetaruteTCAddon.display.template.repository.HudLineBindingRepository;
import org.fetarute.fetaruteTCAddon.display.template.repository.HudTemplateRepository;
import org.fetarute.fetaruteTCAddon.drive.driver.record.DriveTaskRecordRepository;
import org.fetarute.fetaruteTCAddon.drive.license.LicenseRepository;
import org.fetarute.fetaruteTCAddon.inspector.InspectorDepotRepository;
import org.fetarute.fetaruteTCAddon.passport.PassportRepository;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;
import org.fetarute.fetaruteTCAddon.storage.api.StorageTransaction;
import org.fetarute.fetaruteTCAddon.storage.api.StorageTransactionManager;

/**
 * 后端尚未准备就绪时的占位 Provider，所有操作都会抛出 StorageException。
 *
 * <p>用于启动阶段或缺少实现时提示调用方“存储不可用”，防止误写到空实现。
 */
public final class UnavailableStorageProvider implements StorageProvider {

  private final String reason;

  public UnavailableStorageProvider(String reason) {
    this.reason = reason == null ? "存储后端尚未初始化" : reason;
  }

  private <T> T unsupported(Class<T> type) {
    Object proxy =
        Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] {type},
            (ignoredProxy, ignoredMethod, ignoredArgs) -> {
              throw new StorageException(reason);
            });
    return type.cast(proxy);
  }

  @Override
  public PlayerIdentityRepository playerIdentities() {
    return unsupported(PlayerIdentityRepository.class);
  }

  @Override
  public CompanyRepository companies() {
    return unsupported(CompanyRepository.class);
  }

  @Override
  public CompanyMemberRepository companyMembers() {
    return unsupported(CompanyMemberRepository.class);
  }

  @Override
  public CompanyMemberInviteRepository companyMemberInvites() {
    return unsupported(CompanyMemberInviteRepository.class);
  }

  @Override
  public OperatorRepository operators() {
    return unsupported(OperatorRepository.class);
  }

  @Override
  public LineRepository lines() {
    return unsupported(LineRepository.class);
  }

  @Override
  public StationRepository stations() {
    return unsupported(StationRepository.class);
  }

  @Override
  public StationGroupRepository stationGroups() {
    return unsupported(StationGroupRepository.class);
  }

  @Override
  public ControlZoneRepository controlZones() {
    return unsupported(ControlZoneRepository.class);
  }

  @Override
  public RouteRepository routes() {
    return unsupported(RouteRepository.class);
  }

  @Override
  public RouteStopRepository routeStops() {
    return unsupported(RouteStopRepository.class);
  }

  @Override
  public RailNodeRepository railNodes() {
    return unsupported(RailNodeRepository.class);
  }

  @Override
  public RailNodeRepository railSnapshotNodes() {
    return unsupported(RailNodeRepository.class);
  }

  @Override
  public RailPendingRebuildCellRepository railPendingRebuildCells() {
    return unsupported(RailPendingRebuildCellRepository.class);
  }

  @Override
  public RailEdgeRepository railEdges() {
    return unsupported(RailEdgeRepository.class);
  }

  @Override
  public RailEdgeOverrideRepository railEdgeOverrides() {
    return unsupported(RailEdgeOverrideRepository.class);
  }

  @Override
  public RailComponentCautionRepository railComponentCautions() {
    return unsupported(RailComponentCautionRepository.class);
  }

  @Override
  public RailGraphSnapshotRepository railGraphSnapshots() {
    return unsupported(RailGraphSnapshotRepository.class);
  }

  @Override
  public RailInterlockingSnapshotRepository railInterlockingSnapshots() {
    return unsupported(RailInterlockingSnapshotRepository.class);
  }

  @Override
  public OperatorHistoryRepository operatorHistory() {
    return unsupported(OperatorHistoryRepository.class);
  }

  @Override
  public PassportRepository passports() {
    return unsupported(PassportRepository.class);
  }

  @Override
  public DriveTaskRecordRepository driveTaskRecords() {
    return unsupported(DriveTaskRecordRepository.class);
  }

  @Override
  public LicenseRepository licenses() {
    return unsupported(LicenseRepository.class);
  }

  @Override
  public PortalLinkRepository portalLinks() {
    return unsupported(PortalLinkRepository.class);
  }

  @Override
  public TimetableRepository timetables() {
    return unsupported(TimetableRepository.class);
  }

  @Override
  public TimetablePlanRepository timetablePlans() {
    return unsupported(TimetablePlanRepository.class);
  }

  @Override
  public HudTemplateRepository hudTemplates() {
    return unsupported(HudTemplateRepository.class);
  }

  @Override
  public ConsistPlanRepository consistPlans() {
    return unsupported(ConsistPlanRepository.class);
  }

  @Override
  public PidsScreenRepository pidsScreens() {
    return unsupported(PidsScreenRepository.class);
  }

  @Override
  public PidsBulletinRepository pidsBulletins() {
    return unsupported(PidsBulletinRepository.class);
  }

  @Override
  public PendingCallRepository pendingCalls() {
    return unsupported(PendingCallRepository.class);
  }

  @Override
  public HudLineBindingRepository hudLineBindings() {
    return unsupported(HudLineBindingRepository.class);
  }

  @Override
  public StorageTransactionManager transactionManager() {
    return new StorageTransactionManager() {
      @Override
      public StorageTransaction begin() {
        throw new StorageException(reason);
      }
    };
  }

  @Override
  public void close() {
    // 占位实现无需释放资源
  }

  @Override
  public InspectorDepotRepository inspectorDepots() {
    return unsupported(InspectorDepotRepository.class);
  }
}
