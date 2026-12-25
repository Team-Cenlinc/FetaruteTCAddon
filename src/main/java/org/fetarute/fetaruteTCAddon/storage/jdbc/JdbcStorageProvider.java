package org.fetarute.fetaruteTCAddon.storage.jdbc;

import javax.sql.DataSource;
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
import org.fetarute.fetaruteTCAddon.storage.api.StorageTransactionManager;
import org.fetarute.fetaruteTCAddon.storage.dialect.SqlDialect;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcCompanyMemberInviteRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcCompanyMemberRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcCompanyRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcConsistPlanRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcControlZoneRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcDriveTaskRecordRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcHudLineBindingRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcHudTemplateRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcInspectorDepotRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcLicenseRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcLineRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcOperatorRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcPassportRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcPendingCallRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcPidsBulletinRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcPidsScreenRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcPlayerIdentityRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcPortalLinkRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcRailComponentCautionRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcRailEdgeOverrideRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcRailEdgeRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcRailGraphSnapshotRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcRailInterlockingSnapshotRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcRailNodeRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcRailPendingRebuildCellRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcRouteRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcRouteStopRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcStationGroupRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcStationRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcTimetablePlanRepository;
import org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcTimetableRepository;
import org.fetarute.fetaruteTCAddon.utils.LoggerManager;

/**
 * JDBC 实现的 StorageProvider，负责暴露各类 JDBC 仓库与事务能力。
 *
 * <p>若某类仓库尚未实现，将抛出未实现的 StorageException。
 */
public final class JdbcStorageProvider implements StorageProvider {

  private final DataSource dataSource;
  private final SqlDialect dialect;
  private final StorageTransactionManager transactionManager;
  private final PlayerIdentityRepository playerIdentityRepository;
  private final CompanyRepository companyRepository;
  private final CompanyMemberRepository companyMemberRepository;
  private final CompanyMemberInviteRepository companyMemberInviteRepository;
  private final OperatorRepository operatorRepository;
  private final LineRepository lineRepository;
  private final StationRepository stationRepository;
  private final StationGroupRepository stationGroupRepository;
  private final ControlZoneRepository controlZoneRepository;
  private final RouteRepository routeRepository;
  private final RouteStopRepository routeStopRepository;
  private final RailNodeRepository railNodeRepository;
  private final RailNodeRepository railSnapshotNodeRepository;
  private final RailPendingRebuildCellRepository railPendingRebuildCellRepository;
  private final RailEdgeRepository railEdgeRepository;
  private final RailEdgeOverrideRepository railEdgeOverrideRepository;
  private final RailComponentCautionRepository railComponentCautionRepository;
  private final RailGraphSnapshotRepository railGraphSnapshotRepository;
  private final RailInterlockingSnapshotRepository railInterlockingSnapshotRepository;
  private final OperatorHistoryRepository history;
  private final PassportRepository passports;
  private final InspectorDepotRepository inspectorDepotRepository;
  private final DriveTaskRecordRepository driveTaskRecordRepository;
  private final LicenseRepository licenseRepository;
  private final PortalLinkRepository portalLinkRepository;
  private final TimetableRepository timetableRepository;
  private final HudTemplateRepository hudTemplateRepository;
  private final ConsistPlanRepository consistPlanRepository;
  private final TimetablePlanRepository timetablePlanRepository;
  private final HudLineBindingRepository hudLineBindingRepository;
  private final PidsScreenRepository pidsScreenRepository;
  private final PidsBulletinRepository pidsBulletinRepository;
  private final PendingCallRepository pendingCallRepository;

  public JdbcStorageProvider(
      DataSource dataSource, SqlDialect dialect, String tablePrefix, LoggerManager logger) {
    this.dataSource = dataSource;
    this.dialect = dialect;
    this.transactionManager = new JdbcStorageTransactionManager(dataSource);
    this.playerIdentityRepository =
        new JdbcPlayerIdentityRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.companyRepository =
        new JdbcCompanyRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.companyMemberRepository =
        new JdbcCompanyMemberRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.companyMemberInviteRepository =
        new JdbcCompanyMemberInviteRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.operatorRepository =
        new JdbcOperatorRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.lineRepository = new JdbcLineRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.stationRepository =
        new JdbcStationRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.stationGroupRepository =
        new JdbcStationGroupRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.controlZoneRepository =
        new JdbcControlZoneRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.routeRepository = new JdbcRouteRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.routeStopRepository =
        new JdbcRouteStopRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.railNodeRepository =
        new JdbcRailNodeRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.railSnapshotNodeRepository =
        new JdbcRailNodeRepository(
            dataSource,
            dialect,
            tablePrefix,
            JdbcRailNodeRepository.SNAPSHOT_NODES_TABLE,
            logger::debug);
    this.railPendingRebuildCellRepository =
        new JdbcRailPendingRebuildCellRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.railEdgeRepository =
        new JdbcRailEdgeRepository(dataSource, dialect, tablePrefix, logger::warn);
    this.railEdgeOverrideRepository =
        new JdbcRailEdgeOverrideRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.railComponentCautionRepository =
        new JdbcRailComponentCautionRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.railGraphSnapshotRepository =
        new JdbcRailGraphSnapshotRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.railInterlockingSnapshotRepository =
        new JdbcRailInterlockingSnapshotRepository(dataSource, dialect, tablePrefix, logger::warn);
    this.history =
        new org.fetarute.fetaruteTCAddon.storage.jdbc.repository.JdbcOperatorHistoryRepository(
            dataSource, dialect, tablePrefix, logger::debug);
    this.passports = new JdbcPassportRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.driveTaskRecordRepository =
        new JdbcDriveTaskRecordRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.inspectorDepotRepository =
        new JdbcInspectorDepotRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.licenseRepository =
        new JdbcLicenseRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.portalLinkRepository =
        new JdbcPortalLinkRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.timetableRepository =
        new JdbcTimetableRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.hudTemplateRepository =
        new JdbcHudTemplateRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.consistPlanRepository =
        new JdbcConsistPlanRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.timetablePlanRepository =
        new JdbcTimetablePlanRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.hudLineBindingRepository =
        new JdbcHudLineBindingRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.pidsScreenRepository =
        new JdbcPidsScreenRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.pidsBulletinRepository =
        new JdbcPidsBulletinRepository(dataSource, dialect, tablePrefix, logger::debug);
    this.pendingCallRepository =
        new JdbcPendingCallRepository(dataSource, dialect, tablePrefix, logger::debug);
  }

  public DataSource dataSource() {
    return dataSource;
  }

  public SqlDialect dialect() {
    return dialect;
  }

  @Override
  public PlayerIdentityRepository playerIdentities() {
    return playerIdentityRepository;
  }

  @Override
  public CompanyRepository companies() {
    return companyRepository;
  }

  @Override
  public CompanyMemberRepository companyMembers() {
    return companyMemberRepository;
  }

  @Override
  public CompanyMemberInviteRepository companyMemberInvites() {
    return companyMemberInviteRepository;
  }

  @Override
  public OperatorRepository operators() {
    return operatorRepository;
  }

  @Override
  public LineRepository lines() {
    return lineRepository;
  }

  @Override
  public StationRepository stations() {
    return stationRepository;
  }

  @Override
  public StationGroupRepository stationGroups() {
    return stationGroupRepository;
  }

  @Override
  public ControlZoneRepository controlZones() {
    return controlZoneRepository;
  }

  @Override
  public RouteRepository routes() {
    return routeRepository;
  }

  @Override
  public RouteStopRepository routeStops() {
    return routeStopRepository;
  }

  @Override
  public RailNodeRepository railNodes() {
    return railNodeRepository;
  }

  @Override
  public RailNodeRepository railSnapshotNodes() {
    return railSnapshotNodeRepository;
  }

  @Override
  public RailPendingRebuildCellRepository railPendingRebuildCells() {
    return railPendingRebuildCellRepository;
  }

  @Override
  public RailEdgeRepository railEdges() {
    return railEdgeRepository;
  }

  @Override
  public RailEdgeOverrideRepository railEdgeOverrides() {
    return railEdgeOverrideRepository;
  }

  @Override
  public RailComponentCautionRepository railComponentCautions() {
    return railComponentCautionRepository;
  }

  @Override
  public RailGraphSnapshotRepository railGraphSnapshots() {
    return railGraphSnapshotRepository;
  }

  @Override
  public RailInterlockingSnapshotRepository railInterlockingSnapshots() {
    return railInterlockingSnapshotRepository;
  }

  @Override
  public OperatorHistoryRepository operatorHistory() {
    return history;
  }

  @Override
  public PassportRepository passports() {
    return passports;
  }

  @Override
  public DriveTaskRecordRepository driveTaskRecords() {
    return driveTaskRecordRepository;
  }

  @Override
  public LicenseRepository licenses() {
    return licenseRepository;
  }

  @Override
  public PortalLinkRepository portalLinks() {
    return portalLinkRepository;
  }

  @Override
  public TimetableRepository timetables() {
    return timetableRepository;
  }

  @Override
  public TimetablePlanRepository timetablePlans() {
    return timetablePlanRepository;
  }

  @Override
  public HudTemplateRepository hudTemplates() {
    return hudTemplateRepository;
  }

  @Override
  public ConsistPlanRepository consistPlans() {
    return consistPlanRepository;
  }

  @Override
  public HudLineBindingRepository hudLineBindings() {
    return hudLineBindingRepository;
  }

  @Override
  public PidsScreenRepository pidsScreens() {
    return pidsScreenRepository;
  }

  @Override
  public PidsBulletinRepository pidsBulletins() {
    return pidsBulletinRepository;
  }

  @Override
  public PendingCallRepository pendingCalls() {
    return pendingCallRepository;
  }

  @Override
  public StorageTransactionManager transactionManager() {
    return transactionManager;
  }

  @Override
  public void close() {
    if (dataSource instanceof AutoCloseable closeable) {
      try {
        closeable.close();
      } catch (Exception ex) {
        throw new StorageException("关闭数据源失败", ex);
      }
    }
  }

  @Override
  public InspectorDepotRepository inspectorDepots() {
    return inspectorDepotRepository;
  }
}
