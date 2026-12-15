package org.rbxslicer.browser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.time.Duration;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import com.fasterxml.jackson.databind.JsonNode;
import org.rbxslicer.project.data.ProjectMetadata;
import org.rbxslicer.printer.definition.PrinterDefinitionLibrary;
import org.rbxslicer.printer.DiscoveredPrinter;
import org.rbxslicer.mesh.MeshBounds;
import org.rbxslicer.mesh.MeshTransform;
import org.rbxslicer.mesh.StlMeshReader;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import org.rbxslicer.material.MaterialLibraryManager;
import org.rbxslicer.workflow.SliceJob;
import org.rbxslicer.workflow.SliceOutcome;
import org.rbxslicer.workflow.SlicePhase;
import org.rbxslicer.workflow.SliceStatus;
import org.rbxslicer.workflow.SliceWorkflow;
import org.rbxslicer.printer.manager.PrinterSubsystem;
import org.rbxslicer.printer.manager.PrintingPreferences;
import org.rbxslicer.printer.manager.RegisteredPrinter;
import org.rbxslicer.printer.protocol.domain.EEPROMState;
import org.rbxslicer.printer.state.HeadState;
import org.rbxslicer.printer.state.PrinterState;
import org.rbxslicer.printer.state.ReelState;
import org.rbxslicer.printhead.PrintHeadLibraryManager;
import org.rbxslicer.printprofile.PrintProfileLibraryManager;
import org.rbxslicer.printer.definition.RbxPrinter;
import org.rbxslicer.project.RbxProject;
import org.rbxslicer.project.api.IProject;
import org.rbxslicer.project.api.IProjectFactory;
import org.rbxslicer.project.api.IProjectModel;
import org.rbxslicer.project.api.IProjectReader;
import org.rbxslicer.project.data.GcodeMaterialRecord;
import org.rbxslicer.project.data.GcodeSettingsData;
import org.rbxslicer.project.data.ModelTransformData;
import org.rbxslicer.project.data.ProfileRef;
import org.rbxslicer.project.manager.ProjectManager;
import org.rbxslicer.project.manager.ProjectSession;
import org.rbxslicer.project.manager.ProjectSummary;
import org.rbxslicer.settings.ArrangePreferences;
import org.rbxslicer.settings.NotificationPreferences.Event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Mocks every constructor collaborator ({@link ProjectManager}, {@link PrinterPanelCoordinator},
 * {@link PrinterSubsystem}) rather than wiring real instances — {@link RegisteredPrinter}'s
 * constructors are package-private to {@code org.rbxslicer.printer.manager} (same constraint
 * {@link PrinterPanelCoordinatorTest} works around), and this shape sidesteps the cross-package
 * test-constructor friction the {@code PrinterSubsystemTest} precedent already documents.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ProjectCoordinatorTest
{
	@Mock private ProjectManager projectManager;
	@Mock private PrinterPanelCoordinator panelCoordinator;
	@Mock private PrinterSubsystem subsystem;
	@Mock private RegisteredPrinter printer;
	@Mock private IProject project;
	@Mock private IProjectFactory projectFactory;
	@Mock private PrinterState printerState;
	@Mock private SliceWorkflow sliceWorkflow;
	@Mock private MaterialLibraryManager materialLibrary;
	@Mock private PrintingPreferences printingPreferences;
	@Mock private ArrangePreferences arrangePreferences;
	@Mock private IProjectReader projectReader;
	@Mock private NotificationCoordinator notifications;

	/** The real bundled library: every bundled head has draft/normal/fine. */
	private final PrintProfileLibraryManager profileLibrary = new PrintProfileLibraryManager(null);

	private ProjectCoordinator coordinator;

	/** One real session (so one real project thread) per project the test makes active. */
	private final java.util.Map<IProject, ProjectSession> sessions = new java.util.IdentityHashMap<>();

	private ProjectSession sessionOf(IProject p)
	{
		return sessions.computeIfAbsent(p, key ->
				new ProjectSession(new ProjectSummary("printer-a", Path.of("/tmp/a.rbxproj"), "name", null), key));
	}

	/** Makes {@code p} the active printer's active project. */
	private void activate(IProject p)
	{
		when(projectManager.getActiveSession(printer)).thenReturn(sessionOf(p));
	}
	private final List<String> pushes = new ArrayList<>();

	@BeforeEach
	void setUp()
	{
		when(printer.getIdentity()).thenReturn("printer-a");
		when(panelCoordinator.activePrinter()).thenReturn(Optional.of(printer));

		coordinator = new ProjectCoordinator(projectManager, panelCoordinator, subsystem, profileLibrary, projectFactory,
				sliceWorkflow, materialLibrary, printingPreferences, arrangePreferences, projectReader,
				notifications, 4);
		coordinator.setStateSink(pushes::add);
		coordinator.start();
	}

	private static ProjectSummary summary(String path)
	{
		return new ProjectSummary("printer-a", Path.of(path), "name", null);
	}

	@Test
	void start_registersActivePrinterPrinterSetAndPrinterStateListeners()
	{
		verify(panelCoordinator).addActivePrinterListener(any());
		verify(subsystem).addPrinterChangeListener(any());
		verify(panelCoordinator).addPrinterStateListener(any());
	}

	@Test
	void stop_unregistersAllListeners()
	{
		coordinator.stop();

		verify(panelCoordinator).removeActivePrinterListener(any());
		verify(subsystem).removePrinterChangeListener(any());
		verify(panelCoordinator).removePrinterStateListener(any());
	}

	@Test
	void setActiveProject_resolvesSummaryByPath_andActivatesIt()
	{
		ProjectSummary summary = summary("/tmp/a.rbxproj");
		when(projectManager.getProjectsForPrinter(printer)).thenReturn(List.of(summary));

		coordinator.setActiveProject("/tmp/a.rbxproj");

		verify(projectManager).setActiveProject(printer, summary);
		assertThat(pushes).isNotEmpty();
	}

	@Test
	void setActiveProject_unknownPath_throws()
	{
		when(projectManager.getProjectsForPrinter(printer)).thenReturn(List.of());

		assertThatThrownBy(() -> coordinator.setActiveProject("/tmp/missing.rbxproj"))
				.isInstanceOf(NoSuchElementException.class);
	}

	@Test
	void setActiveProject_noActivePrinter_throws()
	{
		when(panelCoordinator.activePrinter()).thenReturn(Optional.empty());

		assertThatThrownBy(() -> coordinator.setActiveProject("/tmp/a.rbxproj"))
				.isInstanceOf(NoSuchElementException.class);
	}

	@Test
	void createProject_activatesTheNewProject_ratherThanClosingIt() throws IOException
	{
		when(projectManager.createProject(printer, "My Project")).thenReturn(sessionOf(project));

		coordinator.createProject(Path.of("/tmp/new.rbxproj"), "My Project");

		verify(projectManager).saveProjectAs(sessionOf(project), Path.of("/tmp/new.rbxproj"), printer);
		verify(projectManager).setActiveProject(printer, sessionOf(project));
		verify(projectManager, never()).closeProject(any(ProjectSession.class));
	}

	@Test
	void openProject_registersAndActivatesTheProject()
	{
		Path path = Path.of("/tmp/existing.rbxproj");
		ProjectSummary summary = new ProjectSummary("printer-a", path, "Existing", null);
		when(projectManager.registerExistingProject(path, printer)).thenReturn(true);
		when(projectManager.getProjectsForPrinter(printer)).thenReturn(List.of(summary));

		coordinator.openProject(path, null);

		verify(projectManager).setActiveProject(printer, summary);
	}

	@Test
	void openProject_alreadyOpenOnAnotherPrinter_switchesThereInsteadOfOpeningAgain()
	{
		Path path = Path.of("/tmp/existing.rbxproj");
		ProjectSummary summary = new ProjectSummary("printer-b", path, "Existing", null);
		RegisteredPrinter other = mock(RegisteredPrinter.class);
		when(other.getIdentity()).thenReturn("printer-b");
		when(projectManager.findProject(path)).thenReturn(Optional.of(summary));
		when(panelCoordinator.findByIdentity("printer-b")).thenReturn(Optional.of(other));

		assertThat(coordinator.openProject(path, new ProjectCoordinator.OpenTarget.Current())).isEmpty();

		verify(projectManager).setActiveProject(other, summary);
		verify(panelCoordinator).selectPrinter("printer-b");
		verify(projectManager, never()).registerExistingProject(any(), any());
		assertThat(pushes).isNotEmpty();
	}

	@Test
	void openProject_listedOnlyOnAnUntrackedPrinter_opensOnTheActiveOne()
	{
		Path path = Path.of("/tmp/existing.rbxproj");
		ProjectSummary summary = new ProjectSummary("printer-a", path, "Existing", null);
		when(projectManager.findProject(path))
				.thenReturn(Optional.of(new ProjectSummary("printer-gone", path, "Existing", null)));
		when(projectManager.registerExistingProject(path, printer)).thenReturn(true);
		when(projectManager.getProjectsForPrinter(printer)).thenReturn(List.of(summary));

		coordinator.openProject(path, null);

		verify(projectManager).registerExistingProject(path, printer);
		verify(projectManager).setActiveProject(printer, summary);
	}

	@Test
	void openProject_unreadableArchive_throwsAndNeverActivates()
	{
		Path path = Path.of("/tmp/broken.rbxproj");
		when(projectManager.registerExistingProject(path, printer)).thenReturn(false);

		assertThatThrownBy(() -> coordinator.openProject(path, null))
				.isInstanceOf(IllegalArgumentException.class);
		verify(projectManager, never()).setActiveProject(eq(printer), any(ProjectSummary.class));
	}

	// -------------------------------------------------------------------------
	// Opening a project last used on another printer model
	// -------------------------------------------------------------------------

	private static final Path OTHER_MODEL = Path.of("/tmp/pro.rbxproj");

	private static final PrinterDefinitionLibrary DEFINITIONS = new PrinterDefinitionLibrary();

	private static RbxPrinter model(String id)
	{
		return DEFINITIONS.findByModel(id).orElseThrow();
	}

	private void givenPrinterModel(RegisteredPrinter p, String identity, String modelId)
	{
		DiscoveredPrinter discovered = mock(DiscoveredPrinter.class);
		when(p.getIdentity()).thenReturn(identity);
		when(p.getDiscoveredPrinter()).thenReturn(discovered);
		when(p.getDefinition()).thenReturn(Optional.of(model(modelId)));
		when(subsystem.printerModels()).thenReturn(DEFINITIONS.getAll().stream().toList());
	}

	/** An archive recorded against {@code modelId}, openable on {@code target}. */
	private void givenArchive(String modelId, RegisteredPrinter target)
	{
		when(projectReader.readMetadata(OTHER_MODEL)).thenReturn(Optional.of(new ProjectMetadata(2, "Vase", null, modelId,
				new ProfileRef("RBX01-DM", "normal"), null, null)));
		ProjectSummary summary = new ProjectSummary(target.getIdentity(), OTHER_MODEL, "Vase", null);
		when(projectManager.registerExistingProject(OTHER_MODEL, target)).thenReturn(true);
		when(projectManager.getProjectsForPrinter(target)).thenReturn(List.of(summary));
		when(projectManager.setActiveProject(target, summary)).thenReturn(sessionOf(project));
		when(project.getPrinterModelId()).thenReturn(modelId);
		when(project.getProjectPath()).thenReturn(OTHER_MODEL);
	}

	@Test
	void openProject_onTheSameModel_opensWithoutAskingOrRewritingTheFile() throws IOException
	{
		givenPrinterModel(printer, "printer-a", "RBX01");
		givenArchive("rbx01", printer);

		assertThat(coordinator.openProject(OTHER_MODEL, null)).isEmpty();

		verify(project, never()).setPrinterModelId(any());
		verify(projectManager, never()).saveProject(any());
	}

	@Test
	void openProject_onAnotherModel_asksAndChangesNothing()
	{
		givenPrinterModel(printer, "printer-a", "RBX01");
		RegisteredPrinter pro = mock(RegisteredPrinter.class);
		givenPrinterModel(pro, "printer-pro", "RBX10");
		when(subsystem.registeredPrinters()).thenReturn(List.of(printer, pro));
		givenArchive("RBX10", printer);

		ProjectCoordinator.PrinterChoice choice = coordinator.openProject(OTHER_MODEL, null).orElseThrow();

		assertThat(choice.currentPrinter().identity()).isEqualTo("printer-a");
		assertThat(choice.matchingPrinters()).extracting(ProjectCoordinator.ChoicePrinter::identity)
				.containsExactly("printer-pro");
		assertThat(choice.canCreateVirtual()).isFalse();
		verify(projectManager, never()).registerExistingProject(any(), any());
	}

	@Test
	void openProject_withNoActivePrinter_offersAVirtualPrinterOfTheProjectsModel()
	{
		givenPrinterModel(printer, "printer-a", "RBX01");
		givenArchive("RBX10", printer);
		when(panelCoordinator.activePrinter()).thenReturn(Optional.empty());

		ProjectCoordinator.PrinterChoice choice = coordinator.openProject(OTHER_MODEL, null).orElseThrow();

		assertThat(choice.currentPrinter()).isNull();
		assertThat(choice.canCreateVirtual()).isTrue();
		assertThat(choice.modelName()).isEqualTo(model("RBX10").getName());
	}

	@Test
	void openProject_onTheCurrentPrinterAnyway_recordsItsModelInTheFile() throws IOException
	{
		givenPrinterModel(printer, "printer-a", "RBX01");
		givenArchive("RBX10", printer);

		assertThat(coordinator.openProject(OTHER_MODEL, new ProjectCoordinator.OpenTarget.Current())).isEmpty();

		verify(project).setPrinterModelId("RBX01");
		verify(projectManager).saveProject(sessionOf(project));
	}

	@Test
	void openProject_onAChosenPrinter_selectsItAndOpensThere()
	{
		RegisteredPrinter pro = mock(RegisteredPrinter.class);
		givenPrinterModel(pro, "printer-pro", "RBX10");
		givenArchive("RBX10", pro);
		when(panelCoordinator.activePrinter()).thenReturn(Optional.of(pro));

		coordinator.openProject(OTHER_MODEL, new ProjectCoordinator.OpenTarget.Printer("printer-pro"));

		verify(panelCoordinator).selectPrinter("printer-pro");
		verify(projectManager).registerExistingProject(OTHER_MODEL, pro);
	}

	@Test
	void openProject_onANewVirtualPrinter_buildsItFromTheCachedSlice_evenIfAMaterialIsUnusable()
	{
		RegisteredPrinter created = mock(RegisteredPrinter.class);
		givenPrinterModel(created, "VP1", "RBX10");
		givenArchive("RBX10", created);
		when(projectReader.readGcodeSettings(OTHER_MODEL)).thenReturn(Optional.of(cachedSlice("2026-01-01T00:00:00Z")));
		when(subsystem.addVirtualPrinter("RBX10", "", "RBX01-DM")).thenReturn(created);
		doThrow(new IllegalArgumentException("Unknown material: pla-red"))
				.when(subsystem).setVirtualReel(created, 0, "pla-red", false);
		when(panelCoordinator.activePrinter()).thenReturn(Optional.of(created));

		coordinator.openProject(OTHER_MODEL, new ProjectCoordinator.OpenTarget.NewVirtual());

		verify(subsystem).setVirtualReel(created, 1, "pla-blue", false);
		verify(panelCoordinator).selectPrinter("VP1");
		verify(projectManager).registerExistingProject(OTHER_MODEL, created);
	}

	@Test
	void openProject_withNoRecordedModel_opensAndRecordsTheCurrentOne()
	{
		givenPrinterModel(printer, "printer-a", "RBX01");
		givenArchive(null, printer);

		assertThat(coordinator.openProject(OTHER_MODEL, null)).isEmpty();

		verify(project).setPrinterModelId("RBX01");
	}

	@Test
	void setActiveProject_recordsTheModelWithoutAsking() throws IOException
	{
		givenPrinterModel(printer, "printer-a", "RBX01");
		givenArchive("RBX10", printer);

		coordinator.setActiveProject(OTHER_MODEL.toString());

		verify(project).setPrinterModelId("RBX01");
		verify(projectManager).saveProject(sessionOf(project));
	}

	@Test
	void ejectingAPrinterWithAnActiveProject_clearsIt()
	{
		ArgumentCaptor<Runnable> captor = ArgumentCaptor.forClass(Runnable.class);
		verify(subsystem).addPrinterChangeListener(captor.capture());
		Runnable onPrinterSetChanged = captor.getValue();

		when(subsystem.registeredPrinters()).thenReturn(List.of()); // printer-a no longer tracked
		when(projectManager.activePrinterIds()).thenReturn(Set.of("printer-a"));

		onPrinterSetChanged.run();

		verify(projectManager).releasePrinter("printer-a");
	}

	@Test
	void printerSetChange_withNoActiveProjectsAffected_clearsNothing()
	{
		ArgumentCaptor<Runnable> captor = ArgumentCaptor.forClass(Runnable.class);
		verify(subsystem).addPrinterChangeListener(captor.capture());
		Runnable onPrinterSetChanged = captor.getValue();

		when(subsystem.registeredPrinters()).thenReturn(List.of(printer)); // still tracked
		when(projectManager.activePrinterIds()).thenReturn(Set.of("printer-a"));

		onPrinterSetChanged.run();

		verify(projectManager, never()).releasePrinter(any());
	}

	// -------------------------------------------------------------------------
	// Print profile (Prepare view's Quality picker)
	// -------------------------------------------------------------------------

	private void fitHead(String typeCode)
	{
		when(printer.getState()).thenReturn(printerState);
		when(printerState.getHead()).thenReturn(new HeadState(EEPROMState.PROGRAMMED, typeCode, "uid", true, null));
	}

	private void withActiveProject(ProfileRef selected, Path path)
	{
		activate(project);
		when(project.getSelectedProfile()).thenReturn(selected);
		when(project.getProjectPath()).thenReturn(path);
	}

	private static List<String> optionIds(JsonNode json)
	{
		List<String> ids = new ArrayList<>();
		json.get("options").forEach(o -> ids.add(o.get("id").asText()));
		return ids;
	}

	/** Runs the active-printer listener — one real way a push (and so a reconcile) happens. */
	private void firePush()
	{
		ArgumentCaptor<Runnable> captor = ArgumentCaptor.forClass(Runnable.class);
		verify(panelCoordinator).addActivePrinterListener(captor.capture());
		captor.getValue().run();
	}

	@Test
	void printProfiles_offersTheFittedHeadsProfiles_withoutTheBaseProfile()
	{
		fitHead("RBX01-DM");
		withActiveProject(new ProfileRef("RBX01-DM", "fine"), null);

		JsonNode json = coordinator.printProfilesJson();

		assertThat(json.get("unavailable").isNull()).isTrue();
		assertThat(json.get("headType").asText()).isEqualTo("RBX01-DM");
		assertThat(optionIds(json)).containsExactlyInAnyOrder("draft", "normal", "fine");
		assertThat(json.get("selectedId").asText()).isEqualTo("fine");
	}

	@Test
	void printProfiles_saysWhyItIsUnavailable()
	{
		when(projectManager.getActiveSession(printer)).thenReturn(null);
		assertThat(coordinator.printProfilesJson().get("unavailable").asText()).isEqualTo("noProject");

		withActiveProject(null, null); // a project, but no programmed head
		assertThat(coordinator.printProfilesJson().get("unavailable").asText()).isEqualTo("noHead");

		fitHead("NOT-A-HEAD");
		assertThat(coordinator.printProfilesJson().get("unavailable").asText()).isEqualTo("noProfiles");

		when(panelCoordinator.activePrinter()).thenReturn(Optional.empty());
		assertThat(coordinator.printProfilesJson().get("unavailable").asText()).isEqualTo("noPrinter");
	}

	@Test
	void aHeadSwap_keepsTheSameQuality_andSavesTheProject() throws IOException
	{
		fitHead("RBXDV-S1"); // project still points at the previous head's "fine"
		withActiveProject(new ProfileRef("RBX01-DM", "fine"), Path.of("/tmp/a.rbxproj"));

		firePush();

		verify(project).setSelectedProfile(new ProfileRef("RBXDV-S1", "fine"));
		verify(projectManager).saveProject(sessionOf(project));
	}

	@Test
	void aHeadSwap_toAHeadLackingTheSelectedProfile_fallsBackToNormal() throws IOException
	{
		fitHead("RBXDV-S1");
		withActiveProject(new ProfileRef("RBX01-DM", "U123456789ABCDE"), Path.of("/tmp/a.rbxproj"));

		firePush();

		verify(project).setSelectedProfile(new ProfileRef("RBXDV-S1", "normal"));
	}

	@Test
	void aProjectWithNoSelectedProfile_getsNormalForTheFittedHead() throws IOException
	{
		fitHead("RBX01-DM");
		withActiveProject(null, Path.of("/tmp/a.rbxproj"));

		firePush();

		verify(project).setSelectedProfile(new ProfileRef("RBX01-DM", "normal"));
	}

	@Test
	void aSelectionAlreadyValidForTheHead_isLeftAloneAndNotSaved() throws IOException
	{
		fitHead("RBX01-DM");
		withActiveProject(new ProfileRef("RBX01-DM", "draft"), Path.of("/tmp/a.rbxproj"));

		firePush();

		verify(project, never()).setSelectedProfile(any());
		verify(projectManager, never()).saveProject(any());
	}

	@Test
	void anUnsavedProject_isReconciledInMemoryWithoutSaving() throws IOException
	{
		fitHead("RBX01-DM");
		withActiveProject(null, null);

		firePush();

		verify(project).setSelectedProfile(new ProfileRef("RBX01-DM", "normal"));
		verify(projectManager, never()).saveProject(any());
	}

	@Test
	void setPrintProfile_selectsAndSavesAProfileOfTheFittedHead() throws IOException
	{
		fitHead("RBX01-DM");
		withActiveProject(new ProfileRef("RBX01-DM", "normal"), Path.of("/tmp/a.rbxproj"));

		coordinator.setPrintProfile("fine");

		verify(project).setSelectedProfile(new ProfileRef("RBX01-DM", "fine"));
		verify(projectManager).saveProject(sessionOf(project));
		assertThat(pushes).isNotEmpty();
	}

	@Test
	void setPrintProfile_rejectsAProfileTheFittedHeadDoesNotHave()
	{
		fitHead("RBX01-DM");
		withActiveProject(new ProfileRef("RBX01-DM", "normal"), null);

		assertThatThrownBy(() -> coordinator.setPrintProfile("nope"))
				.isInstanceOf(IllegalArgumentException.class);
		verify(project, never()).setSelectedProfile(any());
	}

	@Test
	void setPrintProfile_withoutAProject_orAHead_failsDistinctly()
	{
		when(projectManager.getActiveSession(printer)).thenReturn(null);
		assertThatThrownBy(() -> coordinator.setPrintProfile("fine")).isInstanceOf(NoSuchElementException.class);

		withActiveProject(null, null);
		assertThatThrownBy(() -> coordinator.setPrintProfile("fine")).isInstanceOf(IllegalStateException.class);
	}

	// -------------------------------------------------------------------------
	// Print setting overrides (Prepare view's Print settings panel)
	// -------------------------------------------------------------------------

	/** A real in-memory project (not the mock) so overrides round-trip through its getter/setter. */
	private RbxProject withRealProject(String headType, String profileId, Path path)
	{
		RbxProject real = new RbxProject();
		real.setSelectedProfile(new ProfileRef(headType, profileId));
		real.setProjectPath(path);
		activate(real);
		return real;
	}

	private void fitHeadWithDefinition(String typeCode)
	{
		when(printer.getState()).thenReturn(printerState);
		when(printerState.getHead()).thenReturn(new HeadState(EEPROMState.PROGRAMMED, typeCode, "uid", true,
				new PrintHeadLibraryManager(null).findById(typeCode).orElseThrow()));
	}

	@Test
	void printProfiles_carriesEachOverridableSettingWithItsValueAndTheProfilesOwn()
	{
		fitHeadWithDefinition("RBX01-DM");
		RbxProject real = withRealProject("RBX01-DM", "draft", null);
		real.setSettingOverrides(Map.of("layer_height", 0.15));

		JsonNode settings = coordinator.printProfilesJson().get("settings");

		assertThat(settings.get("layer_height").get("value").asDouble()).isEqualTo(0.15);
		assertThat(settings.get("layer_height").get("profileValue").asDouble()).isEqualTo(0.3); // draft
		assertThat(settings.get("infill_sparse_density").get("value").asDouble()).isEqualTo(20.0); // draft
		// the bundled profiles never set support_enable — the profile value is Cura's own default
		assertThat(settings.get("support_enable").get("profileValue").asBoolean()).isFalse();
		assertThat(settings.get("smooth_spiralized_contours").get("profileValue").asBoolean()).isTrue();
		assertThat(settings.get("wall_line_count").get("value").isInt()).isTrue();
		assertThat(settings.get("adhesion_type").get("value").asText()).isEqualTo("skirt");
	}

	@Test
	void printProfiles_reportsTheFittedHeadsNozzles()
	{
		fitHeadWithDefinition("RBX01-DM");
		withRealProject("RBX01-DM", "normal", null);

		JsonNode json = coordinator.printProfilesJson();

		assertThat(json.get("nozzleCount").asInt()).isEqualTo(2);
		assertThat(json.get("wallNozzleDiameter").asDouble()).isEqualTo(0.4, within(1e-6));
	}

	@Test
	void printProfiles_offersTheWallNozzleOnlyOnASingleMaterialHeadWithTwoNozzleSizes()
	{
		fitHeadWithDefinition("RBX01-SM");
		withRealProject("RBX01-SM", "normal", null);
		JsonNode single = coordinator.printProfilesJson().get("wallNozzles");
		assertThat(single).hasSize(2);
		assertThat(single.get(0).asDouble()).isEqualTo(0.3, within(1e-6));
		assertThat(single.get(1).asDouble()).isEqualTo(0.8, within(1e-6));

		// two nozzles, but on two extruders — each model picks its own, so there is no wall nozzle to choose
		fitHeadWithDefinition("RBX01-DM");
		withRealProject("RBX01-DM", "normal", null);
		assertThat(coordinator.printProfilesJson().get("wallNozzles")).isEmpty();

		fitHeadWithDefinition("RBXDV-S3");
		withRealProject("RBXDV-S3", "normal", null);
		assertThat(coordinator.printProfilesJson().get("wallNozzles")).isEmpty();
	}

	@Test
	void printProfiles_withAHeadDefinitionUnknown_hasNoWallNozzleDiameter()
	{
		fitHead("RBX01-DM"); // programmed, but no resolved definition
		withRealProject("RBX01-DM", "normal", null);

		JsonNode json = coordinator.printProfilesJson();

		assertThat(json.get("nozzleCount").asInt()).isZero();
		assertThat(json.get("wallNozzleDiameter").isNull()).isTrue();
		assertThat(json.has("settings")).isTrue();
	}

	@Test
	void printProfiles_withNoSelectedProfileForTheHead_hasNoSettings()
	{
		fitHead("RBX01-DM");
		withActiveProject(null, null);

		assertThat(coordinator.printProfilesJson().has("settings")).isFalse();
	}

	@Test
	void setPrintSettings_storesTheOverrides_savesAndPushes() throws IOException
	{
		fitHead("RBX01-DM");
		RbxProject real = withRealProject("RBX01-DM", "draft", Path.of("/tmp/a.rbxproj"));

		coordinator.setPrintSettings(Map.of("layer_height", 0.15, "infill_sparse_density", 45, "support_enable", true, "ironing_enabled", true));

		assertThat(real.getSettingOverrides())
				.containsEntry("layer_height", 0.15)
				.containsEntry("infill_sparse_density", 45.0) // a JSON 45 is stored as the float Cura expects
				.containsEntry("support_enable", true)
				.containsEntry("ironing_enabled", true)
				.hasSize(4);
		verify(projectManager).saveProject(sessionOf(real));
		assertThat(pushes).isNotEmpty();
		assertThat(pushes.get(pushes.size() - 1)).contains("\"layer_height\":{\"value\":0.15,\"profileValue\":0.3,\"overridden\":true}");
	}

	@Test
	void setPrintSettings_dropsAValueEqualToTheProfilesOwn() throws IOException
	{
		fitHead("RBX01-DM");
		RbxProject real = withRealProject("RBX01-DM", "normal", Path.of("/tmp/a.rbxproj"));
		real.setSettingOverrides(Map.of("infill_sparse_density", 45.0));

		// normal's infill is 30.0; an int 30 from JSON must still count as equal
		coordinator.setPrintSettings(Map.of("infill_sparse_density", 30));

		assertThat(real.getSettingOverrides()).isEmpty();
	}

	@Test
	void setPrintSettings_withANullValue_clearsThatOverrideOnly()
	{
		fitHead("RBX01-DM");
		RbxProject real = withRealProject("RBX01-DM", "normal", null);
		real.setSettingOverrides(Map.of("layer_height", 0.15, "support_enable", true));
		Map<String, Object> clear = new LinkedHashMap<>();
		clear.put("layer_height", null);

		coordinator.setPrintSettings(clear);

		assertThat(real.getSettingOverrides()).containsOnlyKeys("support_enable");
	}

	/** Every bundled profile carries brim_line_count 0, so brim alone would print nothing. */
	@Test
	void setPrintSettings_choosingBrim_alsoSetsTheDefaultBrimLines()
	{
		fitHead("RBX01-DM");
		RbxProject real = withRealProject("RBX01-DM", "normal", null);

		coordinator.setPrintSettings(Map.of("adhesion_type", "brim"));

		assertThat(real.getSettingOverrides())
				.containsEntry("adhesion_type", "brim")
				.containsEntry("brim_line_count", 5)
				.hasSize(2);
		assertThat(pushes.get(pushes.size() - 1)).contains("\"brim_line_count\":{\"value\":5,\"profileValue\":0,\"overridden\":true}");
	}

	@Test
	void setPrintSettings_leavingBrim_dropsTheBrimLines()
	{
		fitHead("RBX01-DM");
		RbxProject real = withRealProject("RBX01-DM", "normal", null);
		coordinator.setPrintSettings(Map.of("adhesion_type", "brim"));

		coordinator.setPrintSettings(Map.of("adhesion_type", "raft"));
		assertThat(real.getSettingOverrides()).containsOnlyKeys("adhesion_type");

		coordinator.setPrintSettings(Map.of("adhesion_type", "brim"));
		Map<String, Object> reset = new LinkedHashMap<>();
		reset.put("adhesion_type", null); // what "Reset all" and the adhesion reset send
		coordinator.setPrintSettings(reset);
		assertThat(real.getSettingOverrides()).isEmpty();
	}

	@Test
	void setPrintSettings_choosingTheCoarseWallNozzle_isKeptOnlyWhileSpiralizing()
	{
		fitHeadWithDefinition("RBX01-SM");
		RbxProject real = withRealProject("RBX01-SM", "normal", null);

		coordinator.setPrintSettings(Map.of("magic_spiralize", true, "wall_extruder_nr", 1));
		assertThat(real.getSettingOverrides())
				.containsEntry("magic_spiralize", true)
				.containsEntry("wall_extruder_nr", 1);
		assertThat(coordinator.printProfilesJson().get("wallNozzleDiameter").asDouble()).isEqualTo(0.8, within(1e-6));

		// spiralize off: a leftover override would print only the walls on the coarse nozzle
		coordinator.setPrintSettings(Map.of("magic_spiralize", false));
		assertThat(real.getSettingOverrides()).isEmpty();
	}

	@Test
	void setPrintSettings_choosingAWallNozzle_setsTheLineWidthToSuitIt()
	{
		fitHeadWithDefinition("RBX01-SM");
		RbxProject real = withRealProject("RBX01-SM", "normal", null);

		// the profile's 0.35 mm line is for the fine nozzle; the coarse one gets its own diameter
		coordinator.setPrintSettings(Map.of("magic_spiralize", true, "wall_extruder_nr", 1));
		assertThat(real.getSettingOverrides()).containsEntry("wall_extruder_nr", 1);
		assertThat((double) real.getSettingOverrides().get("wall_line_width")).isEqualTo(0.8, within(1e-9));

		// back to the profile's nozzle: both overrides go, and the width is the profile's again
		coordinator.setPrintSettings(Map.of("wall_extruder_nr", 0));
		assertThat(real.getSettingOverrides()).doesNotContainKeys("wall_extruder_nr", "wall_line_width");

		// a width sent with the nozzle wins over the default
		coordinator.setPrintSettings(Map.of("wall_extruder_nr", 1, "wall_line_width", 0.6));
		assertThat((double) real.getSettingOverrides().get("wall_line_width")).isEqualTo(0.6, within(1e-9));

		// spiralize off takes the nozzle's width with it
		coordinator.setPrintSettings(Map.of("magic_spiralize", false));
		assertThat(real.getSettingOverrides()).doesNotContainKeys("wall_extruder_nr", "wall_line_width");
	}

	@Test
	void setPrintSettings_aWallNozzleTheHeadDoesNotHave_isRejected()
	{
		fitHeadWithDefinition("RBXDV-S3"); // one nozzle
		RbxProject real = withRealProject("RBXDV-S3", "normal", null);

		assertThatThrownBy(() -> coordinator.setPrintSettings(Map.of("wall_extruder_nr", 1)))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("wall_extruder_nr");
		assertThat(real.getSettingOverrides()).isEmpty();
	}

	@Test
	void setPrintSettings_anExplicitBrimLineCount_winsOverTheDefault()
	{
		fitHead("RBX01-DM");
		RbxProject real = withRealProject("RBX01-DM", "normal", null);

		coordinator.setPrintSettings(Map.of("adhesion_type", "brim", "brim_line_count", 8));

		assertThat(real.getSettingOverrides()).containsEntry("brim_line_count", 8);
		assertThatThrownBy(() -> coordinator.setPrintSettings(Map.of("brim_line_count", 9)))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void setPrintSettings_rejectsAKeyThatIsNotOverridable()
	{
		fitHead("RBX01-DM");
		RbxProject real = withRealProject("RBX01-DM", "normal", null);

		assertThatThrownBy(() -> coordinator.setPrintSettings(Map.of("machine_nozzle_size", 0.8)))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("machine_nozzle_size");
		Map<String, Object> clearUnknown = new LinkedHashMap<>();
		clearUnknown.put("bogus", null); // clearing an unknown key is still a caller bug
		assertThatThrownBy(() -> coordinator.setPrintSettings(clearUnknown))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("bogus");
		assertThat(real.getSettingOverrides()).isEmpty();
	}

	@Test
	void setPrintSettings_rejectsWrongTypesAndOutOfRangeValues()
	{
		fitHead("RBX01-DM");
		RbxProject real = withRealProject("RBX01-DM", "normal", null);

		for (Map<String, Object> bad : List.of(
				Map.<String, Object>of("layer_height", 0.01),            // below the slider's range
				Map.<String, Object>of("layer_height", 5),               // above it
				Map.<String, Object>of("layer_height", "0.2"),           // not a number
				Map.<String, Object>of("infill_sparse_density", 101),
				Map.<String, Object>of("wall_line_count", 2.5),          // not whole
				Map.<String, Object>of("wall_line_count", 0),
				Map.<String, Object>of("support_enable", 1),            // not a boolean
				Map.<String, Object>of("ironing_enabled", "yes"),        // not a boolean
				Map.<String, Object>of("support_structure", "grid"),     // neither normal nor tree
				Map.<String, Object>of("adhesion_type", "glue")))
			assertThatThrownBy(() -> coordinator.setPrintSettings(bad))
					.as(bad.toString())
					.isInstanceOf(IllegalArgumentException.class);
		assertThat(real.getSettingOverrides()).isEmpty();
	}

	@Test
	void setPrintSettings_isAllOrNothing() throws IOException
	{
		fitHead("RBX01-DM");
		RbxProject real = withRealProject("RBX01-DM", "normal", Path.of("/tmp/a.rbxproj"));
		Map<String, Object> mixed = new LinkedHashMap<>();
		mixed.put("layer_height", 0.15); // valid
		mixed.put("infill_sparse_density", 500); // not

		assertThatThrownBy(() -> coordinator.setPrintSettings(mixed)).isInstanceOf(IllegalArgumentException.class);

		assertThat(real.getSettingOverrides()).isEmpty();
		verify(projectManager, never()).saveProject(any());
	}

	@Test
	void setPrintSettings_whenTheSaveFails_restoresThePreviousOverrides() throws IOException
	{
		fitHead("RBX01-DM");
		RbxProject real = withRealProject("RBX01-DM", "normal", Path.of("/tmp/a.rbxproj"));
		real.setSettingOverrides(Map.of("support_enable", true));
		doThrow(new IOException("disk full")).when(projectManager).saveProject(sessionOf(real));

		assertThatThrownBy(() -> coordinator.setPrintSettings(Map.of("layer_height", 0.15)))
				.isInstanceOf(UncheckedIOException.class);

		assertThat(real.getSettingOverrides()).containsOnlyKeys("support_enable");
	}

	@Test
	void setPrintSettings_withoutAProject_orAHead_failsDistinctly()
	{
		when(projectManager.getActiveSession(printer)).thenReturn(null);
		assertThatThrownBy(() -> coordinator.setPrintSettings(Map.of("layer_height", 0.15)))
				.isInstanceOf(NoSuchElementException.class);

		withRealProject("RBX01-DM", "normal", null); // a project, but no programmed head
		assertThatThrownBy(() -> coordinator.setPrintSettings(Map.of("layer_height", 0.15)))
				.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void aSettingCuraDerivesFromAnOverriddenOne_followsItWithoutBeingOverriddenItself() throws IOException
	{
		fitHead("RBX01-DM");
		RbxProject real = withRealProject("RBX01-DM", "normal", Path.of("/tmp/a.rbxproj"));

		coordinator.setPrintSettings(Map.of("speed_topbottom", 45));

		var settings = coordinator.printProfilesJson().get("settings");
		assertThat(settings.get("speed_topbottom").get("overridden").asBoolean()).isTrue();
		// speed_ironing is two thirds of speed_topbottom in Cura, and nothing overrides it
		var ironing = settings.get("speed_ironing");
		assertThat(ironing.get("overridden").asBoolean()).isFalse();
		assertThat(ironing.get("value").asDouble()).isEqualTo(45.0 * 20 / 30, org.assertj.core.api.Assertions.within(1e-9));
		assertThat(ironing.get("profileValue").asDouble()).isNotEqualTo(ironing.get("value").asDouble());
		assertThat(real.getSettingOverrides()).containsOnlyKeys("speed_topbottom");
	}

	@Test
	void setPrintSettings_aValueEqualToTheDerivedProfileValue_isNotStoredAsAnOverride() throws IOException
	{
		fitHead("RBX01-DM");
		RbxProject real = withRealProject("RBX01-DM", "normal", Path.of("/tmp/a.rbxproj"));
		double derived = coordinator.printProfilesJson().get("settings").get("speed_support_infill").get("profileValue").asDouble();

		coordinator.setPrintSettings(Map.of("speed_support_infill", derived));

		assertThat(real.getSettingOverrides()).isEmpty();
	}

	@Test
	void setPrintSettings_anAdvancedSetting_isStoredPushedAndClearable() throws IOException
	{
		fitHead("RBX01-DM");
		RbxProject real = withRealProject("RBX01-DM", "normal", Path.of("/tmp/a.rbxproj"));

		coordinator.setPrintSettings(Map.of("speed_infill", 45, "top_layers", 5, "z_seam_type", "random", "bridge_settings_enabled", false));

		assertThat(real.getSettingOverrides())
				.containsEntry("speed_infill", 45.0)
				.containsEntry("top_layers", 5)
				.containsEntry("z_seam_type", "random")
				.containsEntry("bridge_settings_enabled", false);
		var settings = coordinator.printProfilesJson().get("settings");
		assertThat(settings.get("speed_infill").get("value").asDouble()).isEqualTo(45.0);
		assertThat(settings.get("speed_infill").get("profileValue").asDouble()).isNotEqualTo(45.0);

		Map<String, Object> clear = new LinkedHashMap<>();
		clear.put("speed_infill", null);
		clear.put("top_layers", null);
		coordinator.setPrintSettings(clear);

		assertThat(real.getSettingOverrides()).doesNotContainKeys("speed_infill", "top_layers");
		assertThat(coordinator.printProfilesJson().get("settings").get("speed_infill").get("value").asDouble())
				.isEqualTo(coordinator.printProfilesJson().get("settings").get("speed_infill").get("profileValue").asDouble());
	}

	@Test
	void setPrintSettings_rejectsAnAdvancedSettingOutOfRangeOrOffItsChoices() throws IOException
	{
		fitHead("RBX01-DM");
		RbxProject real = withRealProject("RBX01-DM", "normal", null);

		for (Map<String, Object> bad : List.of(
				Map.<String, Object>of("speed_infill", 0),               // below 1 mm/s
				Map.<String, Object>of("speed_infill", 500),
				Map.<String, Object>of("top_layers", 2.5),               // not whole
				Map.<String, Object>of("support_angle", 120),
				Map.<String, Object>of("z_seam_type", "bogus"),
				Map.<String, Object>of("infill_pattern", "hilbert"),
				Map.<String, Object>of("skin_monotonic", "yes"),
				Map.<String, Object>of("speed_print", 40)))             // a parent: not on the whitelist
			assertThatThrownBy(() -> coordinator.setPrintSettings(bad))
					.as(bad.toString())
					.isInstanceOf(IllegalArgumentException.class);
		assertThat(real.getSettingOverrides()).isEmpty();
	}

	@Test
	void setPrintProfile_clearsTheOverrides() throws IOException
	{
		fitHead("RBX01-DM");
		RbxProject real = withRealProject("RBX01-DM", "normal", Path.of("/tmp/a.rbxproj"));
		real.setSettingOverrides(Map.of("layer_height", 0.15, "speed_infill", 45.0));

		coordinator.setPrintProfile("fine");

		assertThat(real.getSettingOverrides()).isEmpty();
		assertThat(real.getSelectedProfile()).isEqualTo(new ProfileRef("RBX01-DM", "fine"));
	}

	@Test
	void aHeadSwap_clearsTheOverrides_becauseTheyWereMadeForTheOldHead() throws IOException
	{
		fitHead("RBXDV-S1");
		RbxProject real = withRealProject("RBX01-DM", "fine", Path.of("/tmp/a.rbxproj"));
		real.setSettingOverrides(Map.of("wall_line_width", 0.45));

		firePush();

		assertThat(real.getSelectedProfile()).isEqualTo(new ProfileRef("RBXDV-S1", "fine"));
		assertThat(real.getSettingOverrides()).isEmpty();
	}

	@Test
	void aPushWithAnUnchangedHeadAndProfile_keepsTheOverrides() throws IOException
	{
		fitHead("RBX01-DM");
		RbxProject real = withRealProject("RBX01-DM", "fine", Path.of("/tmp/a.rbxproj"));
		real.setSettingOverrides(Map.of("wall_line_width", 0.45));

		firePush();

		assertThat(real.getSettingOverrides()).containsEntry("wall_line_width", 0.45);
		verify(projectManager, never()).saveProject(any());
	}

	/**
	 * The real {@code PrinterPanelCoordinator#selectPrinter} is {@code synchronized} and runs the
	 * active-printer listeners while holding its monitor, and {@code activePrinter()} takes the
	 * same monitor. The listener's work on a project's thread must therefore never call back into
	 * it, or selecting a printer deadlocks the app.
	 */
	@Test
	void selectingAPrinter_whileItsCoordinatorLockIsHeld_doesNotDeadlock()
	{
		Object lock = new Object();
		when(panelCoordinator.activePrinter()).thenAnswer(inv -> {
			synchronized (lock)
			{
				return Optional.of(printer);
			}
		});
		ArgumentCaptor<Runnable> captor = ArgumentCaptor.forClass(Runnable.class);
		verify(panelCoordinator).addActivePrinterListener(captor.capture());

		assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
			synchronized (lock)
			{
				captor.getValue().run();
			}
		});
		assertThat(pushes).isNotEmpty();
	}

	/** One triangle spanning x 0..10, y 0..10, z 5..15 — centre (5, 5), lowest point z = 5. */
	private static Path writeTriangle(Path dir) throws IOException
	{
		return Files.writeString(dir.resolve("tri.stl"), """
				solid tri
				facet normal 0 0 1
				outer loop
				vertex 0 0 5
				vertex 10 0 5
				vertex 0 10 15
				endloop
				endfacet
				endsolid tri
				""");
	}

	private void activeSavedProject(IProjectModel created)
	{
		activate(project);
		when(project.getProjectPath()).thenReturn(Path.of("/tmp/p.rbxproj"));
		when(projectFactory.createModel(any(), any())).thenReturn(created);
		List<IProjectModel> models = new ArrayList<>();
		when(project.getTopLevelModels()).thenReturn(models);
		doAnswer(i -> models.add(i.getArgument(0))).when(project).addModel(any());
	}

	private ReelState reel(boolean present)
	{
		ReelState reel = mock(ReelState.class);
		when(reel.getEepromState()).thenReturn(present ? EEPROMState.PROGRAMMED : EEPROMState.NOT_PRESENT);
		return reel;
	}

	private void addModelWithReels(Path dir, boolean reel0, boolean reel1, int expectedExtruder) throws IOException
	{
		IProjectModel created = mock(IProjectModel.class);
		activeSavedProject(created);
		when(printer.getState()).thenReturn(printerState);
		ReelState r0 = reel(reel0);
		ReelState r1 = reel(reel1);
		when(printerState.getReel0()).thenReturn(r0);
		when(printerState.getReel1()).thenReturn(r1);

		coordinator.addModelFromFile(writeTriangle(dir), "tri");

		verify(created).setExtruder(expectedExtruder);
	}

	@Test
	void addModelFromFile_defaultsToReel0WhenPresent(@TempDir Path dir) throws IOException
	{
		addModelWithReels(dir, true, true, 0);
	}

	@Test
	void addModelFromFile_defaultsToReel1WhenOnlyItIsPresent(@TempDir Path dir) throws IOException
	{
		addModelWithReels(dir, false, true, 1);
	}

	@Test
	void addModelFromFile_defaultsToExtruder0WhenNoReelIsPresent(@TempDir Path dir) throws IOException
	{
		addModelWithReels(dir, false, false, 0);
	}

	@Test
	void addModelFromFile_centresOnThePrintVolumeAndRestsOnTheBed(@TempDir Path dir) throws IOException
	{
		RbxPrinter definition = mock(RbxPrinter.class);
		when(definition.getPrintVolumeWidthMm()).thenReturn(210);
		when(definition.getPrintVolumeDepthMm()).thenReturn(150);
		when(printer.getDefinition()).thenReturn(Optional.of(definition));
		IProjectModel created = mock(IProjectModel.class);
		activeSavedProject(created);

		int index = coordinator.addModelFromFile(writeTriangle(dir), "tri");

		ArgumentCaptor<ModelTransformData> placed = ArgumentCaptor.forClass(ModelTransformData.class);
		verify(created).applyTransform(placed.capture());
		assertThat(placed.getValue().x).isEqualTo(100.0); // 210/2 - 5
		assertThat(placed.getValue().y).isEqualTo(70.0);  // 150/2 - 5
		assertThat(placed.getValue().z).isEqualTo(-5.0);  // lowest point lands on z = 0
		assertThat(placed.getValue().xScale).isEqualTo(1.0);
		assertThat(index).isZero();
		verify(projectManager).saveProject(sessionOf(project));
		assertThat(pushes).isNotEmpty();
	}

	@Test
	void addModelFromFile_unreadableMesh_changesNothing(@TempDir Path dir) throws IOException
	{
		activeSavedProject(mock(IProjectModel.class));
		Path bad = Files.writeString(dir.resolve("bad.stl"), "not a mesh");

		assertThatThrownBy(() -> coordinator.addModelFromFile(bad, "bad"))
				.isInstanceOf(IllegalArgumentException.class);

		verify(project, never()).addModel(any());
		verify(projectManager, never()).saveProject(any());
	}

	@Test
	void addModelFromFile_withoutAnActiveProject_throws(@TempDir Path dir) throws IOException
	{
		when(projectManager.getActiveSession(printer)).thenReturn(null);
		Path file = writeTriangle(dir);

		assertThatThrownBy(() -> coordinator.addModelFromFile(file, "tri"))
				.isInstanceOf(NoSuchElementException.class);
	}

	@Test
	void addModelFromFile_toAnUnsavedProject_isRefused(@TempDir Path dir) throws IOException
	{
		activate(project);
		when(project.getProjectPath()).thenReturn(null);
		Path file = writeTriangle(dir);

		assertThatThrownBy(() -> coordinator.addModelFromFile(file, "tri"))
				.isInstanceOf(IllegalStateException.class);
		verify(project, never()).addModel(any());
	}

	@Test
	void exportModelSource_prefersTheStillExistingSourceFile(@TempDir Path dir) throws IOException
	{
		IProjectModel model = mock(IProjectModel.class);
		Path source = writeTriangle(dir);
		when(model.getSourcePath()).thenReturn(source);
		activate(project);
		when(project.getTopLevelModels()).thenReturn(List.of(model));

		ProjectCoordinator.ExportedSource exported = coordinator.exportModelSource(0);

		assertThat(exported.path()).isEqualTo(source);
		assertThat(exported.temporary()).isFalse();
	}

	@Test
	void exportModelSource_fallsBackToTheArchiveCopy() throws IOException
	{
		IProjectModel model = mock(IProjectModel.class);
		when(model.getSourcePath()).thenReturn(Path.of("/gone/part.stl"));
		when(model.getRbxprojEntryPath()).thenReturn("models/ab12cd34-part.stl");
		when(model.openContent()).thenReturn(new java.io.ByteArrayInputStream("solid".getBytes()));
		activate(project);
		when(project.getTopLevelModels()).thenReturn(List.of(model));

		ProjectCoordinator.ExportedSource exported = coordinator.exportModelSource(0);
		try
		{
			assertThat(exported.temporary()).isTrue();
			assertThat(exported.path().getFileName().toString()).isEqualTo("part.stl");
			assertThat(Files.readString(exported.path())).isEqualTo("solid");
		}
		finally
		{
			Files.deleteIfExists(exported.path());
			Files.deleteIfExists(exported.path().getParent());
		}
	}

	@Test
	void exportModelSource_unknownIndex_throws()
	{
		activate(project);
		when(project.getTopLevelModels()).thenReturn(List.of());

		assertThatThrownBy(() -> coordinator.exportModelSource(3)).isInstanceOf(NoSuchElementException.class);
	}

	@Test
	void readProjectMesh_returnsPackedVerticesForAStoredLeaf_andNullForUnknown(@TempDir Path dir) throws IOException
	{
		IProjectModel leaf = mock(IProjectModel.class);
		when(leaf.getRbxprojEntryPath()).thenReturn("models/ab12cd34-tri.stl");
		when(leaf.getLeafModels()).thenReturn(Set.of(leaf));
		Path file = writeTriangle(dir);
		when(leaf.openContent()).thenAnswer(i -> Files.newInputStream(file));
		activate(project);
		when(project.getTopLevelModels()).thenReturn(List.of(leaf));

		assertThat(coordinator.readProjectMesh("models/ab12cd34-tri.stl")).hasSize(9 * 4);
		assertThat(coordinator.readProjectMesh("models/other.stl")).isNull();
	}

	/** A stored, saved, placed leaf at top-level index 0 whose content is {@link #writeTriangle}'s mesh. */
	private IProjectModel placedLeaf(Path dir, ModelTransformData placement) throws IOException
	{
		IProjectModel leaf = mock(IProjectModel.class);
		when(leaf.getModelName()).thenReturn("tri");
		when(leaf.getRbxprojEntryPath()).thenReturn("models/ab12cd34-tri.stl");
		when(leaf.getChildren()).thenReturn(List.of());
		when(leaf.getTransform()).thenReturn(placement);
		Path file = writeTriangle(dir);
		when(leaf.openContent()).thenAnswer(i -> Files.newInputStream(file));
		activate(project);
		when(project.getProjectPath()).thenReturn(Path.of("/tmp/p.rbxproj"));
		when(project.getTopLevelModels()).thenReturn(List.of(leaf));
		return leaf;
	}

	private static MeshBounds worldBounds(Path stl, ModelTransformData t) throws IOException
	{
		try (var in = Files.newInputStream(stl))
		{
			return MeshBounds.of(MeshTransform.apply(StlMeshReader.read(in), t).vertices());
		}
	}

	@Test
	void setModelExtruder_assignsAndSaves(@TempDir Path dir) throws IOException
	{
		IProjectModel leaf = placedLeaf(dir, new ModelTransformData(0, 0, 0, 1, 1, 1, 0, 0, 0));

		coordinator.setModelExtruder(0, 1);

		verify(leaf).setExtruder(1);
		verify(projectManager).saveProject(sessionOf(project));
		assertThat(pushes).isNotEmpty();
	}

	@Test
	void setModelExtruder_rejectsAnExtruderTheMachineDoesNotHave(@TempDir Path dir) throws IOException
	{
		IProjectModel leaf = placedLeaf(dir, new ModelTransformData(0, 0, 0, 1, 1, 1, 0, 0, 0));

		assertThatThrownBy(() -> coordinator.setModelExtruder(0, 2)).isInstanceOf(IllegalArgumentException.class);

		verify(leaf, never()).setExtruder(anyInt());
		verify(projectManager, never()).saveProject(any());
	}

	@Test
	void setModelExtruder_unknownModel_throws(@TempDir Path dir) throws IOException
	{
		placedLeaf(dir, new ModelTransformData(0, 0, 0, 1, 1, 1, 0, 0, 0));

		assertThatThrownBy(() -> coordinator.setModelExtruder(5, 0)).isInstanceOf(NoSuchElementException.class);
	}

	@Test
	void removeModel_dropsOnlyThatModelAndSaves(@TempDir Path dir) throws IOException
	{
		IProjectModel first = placedLeaf(dir, new ModelTransformData(0, 0, 0, 1, 1, 1, 0, 0, 0));
		IProjectModel second = mock(IProjectModel.class);
		List<IProjectModel> models = new ArrayList<>(List.of(first, second));
		when(project.getTopLevelModels()).thenReturn(models);

		coordinator.removeModel(0);

		assertThat(models).containsExactly(second);
		verify(projectManager).saveProject(sessionOf(project));
		assertThat(pushes).isNotEmpty();
	}

	@Test
	void removeModel_unknownModel_throwsAndSavesNothing(@TempDir Path dir) throws IOException
	{
		IProjectModel leaf = placedLeaf(dir, new ModelTransformData(0, 0, 0, 1, 1, 1, 0, 0, 0));
		List<IProjectModel> models = new ArrayList<>(List.of(leaf));
		when(project.getTopLevelModels()).thenReturn(models);

		assertThatThrownBy(() -> coordinator.removeModel(5)).isInstanceOf(NoSuchElementException.class);

		assertThat(models).containsExactly(leaf);
		verify(projectManager, never()).saveProject(any());
	}

	@Test
	void setModelScale_growsTheModelInPlace_keepingItsBottomCentreOnTheBed(@TempDir Path dir) throws IOException
	{
		// Turned and offset, so the anchor must be measured in world space, not read off x/y/z.
		ModelTransformData before = new ModelTransformData(100, 70, -5, 1, 1, 1, 30, 0, 0);
		IProjectModel leaf = placedLeaf(dir, before);

		coordinator.setModelScale(0, 2.0);

		ArgumentCaptor<ModelTransformData> applied = ArgumentCaptor.forClass(ModelTransformData.class);
		verify(leaf).applyTransform(applied.capture());
		ModelTransformData after = applied.getValue();
		assertThat(after.xScale).isEqualTo(2.0);
		assertThat(after.yScale).isEqualTo(2.0);
		assertThat(after.zScale).isEqualTo(2.0);
		assertThat(after.rotationTurn).isEqualTo(30.0);

		Path stl = dir.resolve("tri.stl");
		MeshBounds b = worldBounds(stl, before);
		MeshBounds a = worldBounds(stl, after);
		assertThat((a.minX() + a.maxX()) / 2.0).isCloseTo((b.minX() + b.maxX()) / 2.0, within(1e-3));
		assertThat((a.minY() + a.maxY()) / 2.0).isCloseTo((b.minY() + b.maxY()) / 2.0, within(1e-3));
		assertThat((double) a.minZ()).isCloseTo(b.minZ(), within(1e-3));
		assertThat(a.width() * a.width() + a.depth() * a.depth())
				.isGreaterThan(b.width() * b.width() + b.depth() * b.depth());
		verify(projectManager).saveProject(sessionOf(project));
	}

	@Test
	void setModelPlacement_putsTheWorldBottomCentreWhereAsked_andKeepsScale(@TempDir Path dir) throws IOException
	{
		ModelTransformData before = new ModelTransformData(10, 20, 0, 2, 2, 2, 0, 0, 0);
		IProjectModel leaf = placedLeaf(dir, before);

		coordinator.setModelPlacement(0, 105, 80, 3, 40, 25, -10);

		ArgumentCaptor<ModelTransformData> applied = ArgumentCaptor.forClass(ModelTransformData.class);
		verify(leaf).applyTransform(applied.capture());
		ModelTransformData after = applied.getValue();
		assertThat(after.xScale).isEqualTo(2.0);
		assertThat(after.rotationTurn).isEqualTo(40.0);
		assertThat(after.rotationLean).isEqualTo(25.0);
		assertThat(after.rotationTwist).isEqualTo(-10.0);

		MeshBounds b = worldBounds(dir.resolve("tri.stl"), after);
		assertThat((b.minX() + b.maxX()) / 2.0).isCloseTo(105.0, within(1e-3));
		assertThat((b.minY() + b.maxY()) / 2.0).isCloseTo(80.0, within(1e-3));
		assertThat((double) b.minZ()).isCloseTo(3.0, within(1e-3));
		verify(projectManager).saveProject(sessionOf(project));
	}

	@Test
	void setModelPlacement_rotatingInPlace_keepsTheBottomCentreFixed(@TempDir Path dir) throws IOException
	{
		ModelTransformData before = new ModelTransformData(100, 70, 0, 1, 1, 1, 0, 0, 0);
		IProjectModel leaf = placedLeaf(dir, before);
		MeshBounds b0 = worldBounds(dir.resolve("tri.stl"), before);
		double cx = (b0.minX() + b0.maxX()) / 2.0;
		double cy = (b0.minY() + b0.maxY()) / 2.0;

		coordinator.setModelPlacement(0, cx, cy, b0.minZ(), 90, 0, 0);

		ArgumentCaptor<ModelTransformData> applied = ArgumentCaptor.forClass(ModelTransformData.class);
		verify(leaf).applyTransform(applied.capture());
		MeshBounds b1 = worldBounds(dir.resolve("tri.stl"), applied.getValue());
		assertThat((b1.minX() + b1.maxX()) / 2.0).isCloseTo(cx, within(1e-3));
		assertThat((b1.minY() + b1.maxY()) / 2.0).isCloseTo(cy, within(1e-3));
		assertThat((double) b1.minZ()).isCloseTo(b0.minZ(), within(1e-3));
	}

	private void withPrintVolume(int width, int depth, int height)
	{
		withPrintVolume(width, depth, height, null);
	}

	/** {@code headTypeCode} is the fitted head (its Z reduction shortens the build volume), or {@code null} for none resolved. */
	private void withPrintVolume(int width, int depth, int height, String headTypeCode)
	{
		when(printer.getState()).thenReturn(printerState);
		when(printerState.getHead()).thenReturn(new HeadState(EEPROMState.PROGRAMMED, headTypeCode, "uid", true,
				headTypeCode == null ? null : new PrintHeadLibraryManager(null).findById(headTypeCode).orElseThrow()));
		RbxPrinter definition = mock(RbxPrinter.class);
		when(definition.getPrintVolumeWidthMm()).thenReturn(width);
		when(definition.getPrintVolumeDepthMm()).thenReturn(depth);
		when(definition.getPrintVolumeHeightMm()).thenReturn(height);
		when(printer.getDefinition()).thenReturn(Optional.of(definition));
	}

	private ModelTransformData appliedTo(IProjectModel leaf)
	{
		ArgumentCaptor<ModelTransformData> applied = ArgumentCaptor.forClass(ModelTransformData.class);
		verify(leaf).applyTransform(applied.capture());
		return applied.getValue();
	}

	@Test
	void setModelPlacement_clampsAModelThatWouldLeaveThePrintVolume(@TempDir Path dir) throws IOException
	{
		withPrintVolume(100, 60, 50);
		IProjectModel leaf = placedLeaf(dir, new ModelTransformData(0, 0, 0, 1, 1, 1, 0, 0, 0));

		coordinator.setModelPlacement(0, 999, -999, 999, 0, 0, 0);

		MeshBounds b = worldBounds(dir.resolve("tri.stl"), appliedTo(leaf));
		assertThat((double) b.maxX()).isCloseTo(100.0, within(1e-3)); // against the right wall
		assertThat((double) b.minY()).isCloseTo(0.0, within(1e-3)); // against the front wall
		assertThat((double) b.maxZ()).isCloseTo(50.0, within(1e-3)); // against the ceiling
	}

	/** RBXDV-S1 prints 4 mm lower; a slice refuses anything above that, so the clamp must agree. */
	@Test
	void setModelPlacement_clampsToTheBuildVolume_whichTheHeadsZReductionShortens(@TempDir Path dir) throws IOException
	{
		withPrintVolume(100, 60, 50, "RBXDV-S1");
		IProjectModel leaf = placedLeaf(dir, new ModelTransformData(0, 0, 0, 1, 1, 1, 0, 0, 0));

		coordinator.setModelPlacement(0, 40, 30, 999, 0, 0, 0);

		assertThat((double) worldBounds(dir.resolve("tri.stl"), appliedTo(leaf)).maxZ()).isCloseTo(46.0, within(1e-3));
	}

	@Test
	void setModelPlacement_aHeadWithNoZReduction_reachesTheFullHeight(@TempDir Path dir) throws IOException
	{
		withPrintVolume(100, 60, 50, "RBX01-SM");
		IProjectModel leaf = placedLeaf(dir, new ModelTransformData(0, 0, 0, 1, 1, 1, 0, 0, 0));

		coordinator.setModelPlacement(0, 40, 30, 999, 0, 0, 0);

		assertThat((double) worldBounds(dir.resolve("tri.stl"), appliedTo(leaf)).maxZ()).isCloseTo(50.0, within(1e-3));
	}

	@Test
	void setModelPlacement_leavesAPlacementInsideThePrintVolumeAlone(@TempDir Path dir) throws IOException
	{
		withPrintVolume(100, 60, 50);
		IProjectModel leaf = placedLeaf(dir, new ModelTransformData(0, 0, 0, 1, 1, 1, 0, 0, 0));

		coordinator.setModelPlacement(0, 40, 30, 3, 0, 0, 0);

		MeshBounds b = worldBounds(dir.resolve("tri.stl"), appliedTo(leaf));
		assertThat((b.minX() + b.maxX()) / 2.0).isCloseTo(40.0, within(1e-3));
		assertThat((b.minY() + b.maxY()) / 2.0).isCloseTo(30.0, within(1e-3));
		assertThat((double) b.minZ()).isCloseTo(3.0, within(1e-3));
	}

	@Test
	void setModelPlacement_rotatingAgainstAWall_shiftsTheModelBackInside(@TempDir Path dir) throws IOException
	{
		withPrintVolume(100, 60, 50);
		// 10 mm wide, flush with the right wall; a 45 degree turn widens it to ~14 mm.
		IProjectModel leaf = placedLeaf(dir, new ModelTransformData(0, 0, 0, 1, 1, 1, 0, 0, 0));

		coordinator.setModelPlacement(0, 95, 30, 0, 45, 0, 0);

		MeshBounds b = worldBounds(dir.resolve("tri.stl"), appliedTo(leaf));
		assertThat((double) b.maxX()).isCloseTo(100.0, within(1e-3));
		assertThat(b.maxX() - b.minX()).isGreaterThan(12f);
	}

	@Test
	void setModelPlacement_aModelLongerThanTheVolume_isCentredOnThatAxisAndLockedToTheBedInZ(@TempDir Path dir) throws IOException
	{
		withPrintVolume(8, 60, 5); // the 10 x 10 x 10 mm triangle fits neither width nor height
		IProjectModel leaf = placedLeaf(dir, new ModelTransformData(0, 0, 0, 1, 1, 1, 0, 0, 0));

		coordinator.setModelPlacement(0, 7, 30, 3, 0, 0, 0);

		MeshBounds b = worldBounds(dir.resolve("tri.stl"), appliedTo(leaf));
		assertThat((b.minX() + b.maxX()) / 2.0).isCloseTo(4.0, within(1e-3));
		assertThat((double) b.minZ()).isCloseTo(0.0, within(1e-3));
	}

	@Test
	void setModelScale_growingAgainstAWall_shiftsTheModelBackInside(@TempDir Path dir) throws IOException
	{
		withPrintVolume(100, 60, 50);
		IProjectModel leaf = placedLeaf(dir, new ModelTransformData(90, 25, 0, 1, 1, 1, 0, 0, 0)); // x 90..100

		coordinator.setModelScale(0, 2.0);

		MeshBounds b = worldBounds(dir.resolve("tri.stl"), appliedTo(leaf));
		assertThat((double) b.maxX()).isCloseTo(100.0, within(1e-3));
		assertThat(b.minX()).isGreaterThanOrEqualTo(0f);
		assertThat((double) b.minZ()).isGreaterThanOrEqualTo(-1e-3);
		assertThat((double) b.maxZ()).isLessThanOrEqualTo(50.0 + 1e-3);
	}

	@Test
	void setModelPlacement_rejectsBelowBedNonFiniteAndOutOfRangeAngles(@TempDir Path dir) throws IOException
	{
		IProjectModel leaf = placedLeaf(dir, new ModelTransformData(0, 0, 0, 1, 1, 1, 0, 0, 0));

		assertThatThrownBy(() -> coordinator.setModelPlacement(0, 0, 0, -1, 0, 0, 0)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> coordinator.setModelPlacement(0, Double.NaN, 0, 0, 0, 0, 0)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> coordinator.setModelPlacement(0, 0, 0, 0, 181, 0, 0)).isInstanceOf(IllegalArgumentException.class);

		verify(leaf, never()).applyTransform(any());
		verify(projectManager, never()).saveProject(any());
	}

	@Test
	void setModelScale_rejectsAFactorOutsideTheToolbarRange(@TempDir Path dir) throws IOException
	{
		IProjectModel leaf = placedLeaf(dir, new ModelTransformData(0, 0, 0, 1, 1, 1, 0, 0, 0));

		assertThatThrownBy(() -> coordinator.setModelScale(0, 0.05)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> coordinator.setModelScale(0, 11)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> coordinator.setModelScale(0, Double.NaN)).isInstanceOf(IllegalArgumentException.class);

		verify(leaf, never()).applyTransform(any());
		verify(projectManager, never()).saveProject(any());
	}

	// ---- slice ----

	@Test
	void slice_withNoActivePrinter_throwsNoSuchElement()
	{
		when(panelCoordinator.activePrinter()).thenReturn(Optional.empty());

		assertThatThrownBy(() -> coordinator.slice()).isInstanceOf(NoSuchElementException.class);
	}

	@Test
	void slice_ofUnsavedProject_failsWithIllegalStateAndNeverRunsTheWorkflow()
	{
		activate(project);
		when(project.getProjectPath()).thenReturn(null);

		assertThatThrownBy(() -> coordinator.slice().get())
				.hasCauseInstanceOf(IllegalStateException.class)
				.hasMessageContaining("Save the project");
		verify(sliceWorkflow, never()).run(any(), any(), any());
	}

	@Test
	void slice_ofProjectWithNoModels_failsWithIllegalState()
	{
		activate(project);
		when(project.getProjectPath()).thenReturn(Path.of("/tmp/a.rbxproj"));
		when(project.getTopLevelModels()).thenReturn(List.of());

		assertThatThrownBy(() -> coordinator.slice().get())
				.hasCauseInstanceOf(IllegalStateException.class)
				.hasMessageContaining("Add a model");
	}

	/** A fitted E extruder whose reel's material resolves — what {@code PrintContext} needs before it will slice. */
	private void givenLoadedMaterial()
	{
		ReelState reel = mock(ReelState.class);
		when(reel.getFilamentId()).thenReturn("pla");
		when(printerState.getReel0()).thenReturn(reel);
		when(printerState.isExtruderEPresent()).thenReturn(true);
		when(materialLibrary.findById("pla")).thenReturn(Optional.of(mock(org.rbxslicer.material.RbxMaterial.class)));
	}

	/** Stubs the printer well enough for {@code PrintContext}, and makes {@code live} slice-ready at {@code rbxproj}. */
	private IProject givenSliceable(IProject live, Path rbxproj)
	{
		when(live.getProjectPath()).thenReturn(rbxproj);
		when(live.getTopLevelModels()).thenReturn(List.of(mock(IProjectModel.class)));
		HeadState headState = mock(HeadState.class);
		when(headState.getHead()).thenReturn(Optional.of(mock(org.rbxslicer.printhead.RbxPrintHead.class)));
		when(printerState.getHead()).thenReturn(headState);
		when(printer.getState()).thenReturn(printerState);
		givenLoadedMaterial();
		when(printer.getDefinition()).thenReturn(Optional.of(mock(RbxPrinter.class)));
		org.rbxslicer.printer.DiscoveredPrinter discovered = mock(org.rbxslicer.printer.DiscoveredPrinter.class);
		when(discovered.getModel()).thenReturn("RBX01");
		when(printer.getDiscoveredPrinter()).thenReturn(discovered);
		// The workflow is handed a fresh copy of the saved archive, never the live project.
		IProject copy = mock(IProject.class);
		when(projectReader.read(rbxproj)).thenReturn(copy);
		return copy;
	}

	@Test
	void slice_afterAFailedPrecondition_allowsTheNextSlice() throws Exception
	{
		Path rbxproj = Path.of("/tmp/a.rbxproj");
		activate(project);
		IProject copy = givenSliceable(project, rbxproj);
		when(project.getProjectPath()).thenReturn(null); // not saved yet
		SliceOutcome outcome = SliceOutcome.cancelled(SlicePhase.SLICE);
		when(sliceWorkflow.run(any(), any(), any())).thenReturn(outcome);

		assertThatThrownBy(() -> coordinator.slice().get()).hasCauseInstanceOf(IllegalStateException.class);
		assertThat(sessionOf(project).isSlicing()).isFalse();

		when(project.getProjectPath()).thenReturn(rbxproj);
		assertThat(coordinator.slice().get()).isSameAs(outcome);
	}

	@Test
	void slice_runsTheWorkflowOnACopyOfTheSavedProject_pushesProgress_andPassesTheOutcomeThrough() throws Exception
	{
		Path rbxproj = Path.of("/tmp/a.rbxproj");
		activate(project);
		IProject copy = givenSliceable(project, rbxproj);

		SliceOutcome outcome = SliceOutcome.cancelled(SlicePhase.SLICE);
		ArgumentCaptor<SliceJob> job = ArgumentCaptor.forClass(SliceJob.class);
		when(sliceWorkflow.run(job.capture(), any(), any())).thenAnswer(invocation ->
		{
			invocation.<java.util.function.DoubleConsumer>getArgument(2).accept(0.42);
			return outcome;
		});

		assertThat(coordinator.slice().get()).isSameAs(outcome);

		verify(projectManager).saveProject(sessionOf(project)); // flushed before the copy is read
		assertThat(job.getValue().project()).isSameAs(copy).isNotSameAs(project);
		assertThat(job.getValue().rbxprojPath()).isEqualTo(rbxproj);
		assertThat(job.getValue().force()).isFalse();
		String id = sessionOf(project).getId();
		assertThat(pushes).anyMatch(p -> p.contains("\"" + id + "\":{\"phase\":\"SLICE\",\"progress\":0.42}"));
		assertThat(pushes).last().asString().contains("\"slices\":{}");
		assertThat(sessionOf(project).isSlicing()).isFalse();
	}

	private void verifySliceNotification(Event event, String tone, String title, String body)
	{
		verify(notifications).post(eq(event), eq(tone), isNull(), eq(title), eq(body), eq("RBX-01"),
				eq("printer-a"), eq(sessionOf(project).getId()));
	}

	private void givenASliceableProjectOnPrinterNamedRbx01() throws Exception
	{
		activate(project);
		givenSliceable(project, Path.of("/tmp/a.rbxproj"));
		when(printer.getDiscoveredPrinter().getFriendlyName()).thenReturn("RBX-01");
	}

	@Test
	void aSliceThatSucceeds_tellsTheUserItIsReadyToPreview() throws Exception
	{
		givenASliceableProjectOnPrinterNamedRbx01();
		when(sliceWorkflow.run(any(), any(), any()))
				.thenReturn(new SliceOutcome(SliceStatus.SUCCEEDED, null, "done", null, null));

		coordinator.slice().get();

		verifySliceNotification(Event.SLICE_FINISHED, "success", "Slice finished", "name is ready to preview.");
	}

	@Test
	void aSliceThatFails_tellsTheUserWhy() throws Exception
	{
		givenASliceableProjectOnPrinterNamedRbx01();
		when(sliceWorkflow.run(any(), any(), any())).thenReturn(SliceOutcome.failed(SlicePhase.SLICE, "CuraEngine exited with 1"));

		coordinator.slice().get();

		verifySliceNotification(Event.SLICE_FAILED, "danger", "Slice failed", "name — CuraEngine exited with 1");
	}

	@Test
	void aSliceThatThrows_isAFailureToo() throws Exception
	{
		givenASliceableProjectOnPrinterNamedRbx01();
		when(sliceWorkflow.run(any(), any(), any())).thenThrow(new IllegalStateException("disk full"));

		assertThatThrownBy(() -> coordinator.slice().get()).hasCauseInstanceOf(IllegalStateException.class);

		verifySliceNotification(Event.SLICE_FAILED, "danger", "Slice failed", "name — disk full");
	}

	@Test
	void aCancelledSlice_andOneThatWasAlreadyUpToDate_sayNothing() throws Exception
	{
		givenASliceableProjectOnPrinterNamedRbx01();
		when(sliceWorkflow.run(any(), any(), any()))
				.thenReturn(SliceOutcome.cancelled(SlicePhase.SLICE))
				.thenReturn(SliceOutcome.notStale(null));

		coordinator.slice().get();
		coordinator.slice().get();

		verify(notifications, never()).post(any(), any(), any(), any(), any(), any(), any(), any());
	}

	@Test
	void twoProjectsSliceAtOnce_whileAThirdIsStillEditable_andEachCancelsOnItsOwn() throws Exception
	{
		IProject projectA = mock(IProject.class);
		IProject projectB = mock(IProject.class);
		IProject projectC = mock(IProject.class);
		givenSliceable(projectA, Path.of("/tmp/a.rbxproj"));
		when(projectA.getTopLevelModels()).thenReturn(new ArrayList<>(List.of(mock(IProjectModel.class))));
		givenSliceable(projectB, Path.of("/tmp/b.rbxproj"));
		IProjectModel modelC = mock(IProjectModel.class);
		when(projectC.getTopLevelModels()).thenReturn(new ArrayList<>(List.of(modelC)));
		when(projectC.getProjectPath()).thenReturn(Path.of("/tmp/c.rbxproj"));
		ProjectSession a = sessionOf(projectA);
		ProjectSession b = sessionOf(projectB);
		when(projectManager.getSession(a.getId())).thenReturn(a);
		when(projectManager.getSession(b.getId())).thenReturn(b);
		when(subsystem.registeredPrinters()).thenReturn(List.of(printer));

		java.util.concurrent.CountDownLatch bothRunning = new java.util.concurrent.CountDownLatch(2);
		java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
		Map<Path, java.util.function.BooleanSupplier> cancelFlags = new java.util.concurrent.ConcurrentHashMap<>();
		when(sliceWorkflow.run(any(), any(), any())).thenAnswer(invocation ->
		{
			SliceJob job = invocation.getArgument(0);
			cancelFlags.put(job.rbxprojPath(), invocation.getArgument(1));
			bothRunning.countDown();
			release.await(30, java.util.concurrent.TimeUnit.SECONDS);
			boolean cancelled = invocation.<java.util.function.BooleanSupplier>getArgument(1).getAsBoolean();
			return cancelled ? SliceOutcome.cancelled(SlicePhase.SLICE) : SliceOutcome.failed(SlicePhase.SLICE, "ran to the end");
		});

		var sliceA = coordinator.slice(a.getId());
		var sliceB = coordinator.slice(b.getId());
		assertThat(bothRunning.await(10, java.util.concurrent.TimeUnit.SECONDS))
				.as("both slices are running at the same time").isTrue();
		assertThat(coordinator.slicesJson().size()).isEqualTo(2);

		// A third project is untouched by the two slices: its edit completes while they are both blocked.
		activate(projectC);
		assertTimeoutPreemptively(Duration.ofSeconds(5), () -> coordinator.removeModel(0));
		assertThat(projectC.getTopLevelModels()).isEmpty();

		// A slicing project refuses edits, without queueing them.
		activate(projectA);
		assertThatThrownBy(() -> coordinator.removeModel(0)).isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("being sliced");
		assertThat(projectA.getTopLevelModels()).hasSize(1);
		assertThatThrownBy(() -> coordinator.slice(a.getId())).isInstanceOf(IllegalStateException.class);

		// Cancelling one slice leaves the other alone.
		coordinator.cancelSlice(a.getId());
		assertThat(cancelFlags.get(Path.of("/tmp/a.rbxproj")).getAsBoolean()).isTrue();
		assertThat(cancelFlags.get(Path.of("/tmp/b.rbxproj")).getAsBoolean()).isFalse();

		release.countDown();
		assertThat(sliceA.get(10, java.util.concurrent.TimeUnit.SECONDS).status()).isEqualTo(SliceStatus.CANCELLED);
		assertThat(sliceB.get(10, java.util.concurrent.TimeUnit.SECONDS).status()).isEqualTo(SliceStatus.FAILED);
		assertThat(coordinator.slicesJson().size()).isZero();

		// Once its slice is over, A takes edits again.
		coordinator.removeModel(0);
		assertThat(projectA.getTopLevelModels()).isEmpty();
	}

	private static GcodeSettingsData cachedSlice(String slicedAt)
	{
		return new GcodeSettingsData(1, slicedAt, "RBX01", "RBX01-DM", "normal", "digest", "hash",
				List.of(new GcodeMaterialRecord("pla-red", "PLA Red", "Robox", org.rbxslicer.material.MaterialType.PLA, "FF0000", null),
						new GcodeMaterialRecord("pla-blue", "PLA Blue", "Robox", org.rbxslicer.material.MaterialType.PLA, "0000FF", null)),
				true, null);
	}

	private void givenSavedActiveProject(Path rbxproj)
	{
		activate(project);
		when(project.getProjectPath()).thenReturn(rbxproj);
		HeadState headState = mock(HeadState.class);
		when(headState.getHead()).thenReturn(Optional.of(mock(org.rbxslicer.printhead.RbxPrintHead.class)));
		when(printerState.getHead()).thenReturn(headState);
		when(printer.getState()).thenReturn(printerState);
		givenLoadedMaterial();
		when(printer.getDefinition()).thenReturn(Optional.of(mock(RbxPrinter.class)));
		org.rbxslicer.printer.DiscoveredPrinter discovered = mock(org.rbxslicer.printer.DiscoveredPrinter.class);
		when(discovered.getModel()).thenReturn("RBX01");
		when(printer.getDiscoveredPrinter()).thenReturn(discovered);
	}

	@Test
	void sliceStatus_isNullUntilTheProjectHasBeenSliced()
	{
		givenSavedActiveProject(Path.of("/tmp/a.rbxproj"));
		when(projectReader.readGcodeSettings(any())).thenReturn(Optional.empty());

		assertThat(coordinator.sliceStatusJson().isNull()).isTrue();
	}

	@Test
	void sliceStatus_reportsWhenItWasSlicedAndWhetherTheWorkflowJudgesItStale()
	{
		Path rbxproj = Path.of("/tmp/a.rbxproj");
		givenSavedActiveProject(rbxproj);
		when(projectReader.readGcodeSettings(rbxproj)).thenReturn(Optional.of(cachedSlice("2026-10-17T10:00:00Z")));

		when(sliceWorkflow.isStale(eq(project), eq(rbxproj), any())).thenReturn(false);
		JsonNode fresh = coordinator.sliceStatusJson();
		assertThat(fresh.get("slicedAt").asText()).isEqualTo("2026-10-17T10:00:00Z");
		assertThat(fresh.get("stale").asBoolean()).isFalse();

		when(sliceWorkflow.isStale(eq(project), eq(rbxproj), any())).thenReturn(true);
		assertThat(coordinator.sliceStatusJson().get("stale").asBoolean()).isTrue();
	}

	@Test
	void sliceStatus_ridesEveryProjectPushSoAnEditFlipsTheBanner()
	{
		Path rbxproj = Path.of("/tmp/a.rbxproj");
		givenSavedActiveProject(rbxproj);
		when(projectReader.readGcodeSettings(rbxproj)).thenReturn(Optional.of(cachedSlice("t1")));
		when(sliceWorkflow.isStale(any(), any(), any())).thenReturn(true);

		ArgumentCaptor<Runnable> onActivePrinterChanged = ArgumentCaptor.forClass(Runnable.class);
		verify(panelCoordinator).addActivePrinterListener(onActivePrinterChanged.capture());
		onActivePrinterChanged.getValue().run();

		assertThat(pushes).last().asString().contains("\"sliceStatus\":{\"slicedAt\":\"t1\",\"stale\":true}");
	}

	@Test
	void sliceStatus_countsAnUnjudgeablePrinterAsStale()
	{
		Path rbxproj = Path.of("/tmp/a.rbxproj");
		givenSavedActiveProject(rbxproj);
		when(printer.getDefinition()).thenReturn(Optional.empty());
		when(projectReader.readGcodeSettings(rbxproj)).thenReturn(Optional.of(cachedSlice("t1")));

		assertThat(coordinator.sliceStatusJson().get("stale").asBoolean()).isTrue();
	}

	@Test
	void slicePreview_parsesTheCachedGcodeOncePerSliceAndServesBothSummaryAndBuffers(@TempDir Path tempDir) throws Exception
	{
		Path rbxproj = Path.of("/tmp/a.rbxproj");
		givenSavedActiveProject(rbxproj);
		Path extracted = tempDir.resolve("a-output.gcode");
		try (java.io.InputStream in = getClass().getResourceAsStream("/gcode/cura_2_colour_dice_robox.gcode");
				java.io.InputStream stats = getClass().getResourceAsStream("/gcode/cura_2_colour_dice.statistics"))
		{
			Files.write(extracted, in.readAllBytes());
			Files.write(extracted, stats.readAllBytes(), java.nio.file.StandardOpenOption.APPEND);
		}
		when(projectReader.readGcodeSettings(rbxproj)).thenReturn(Optional.of(cachedSlice("t1")));
		when(projectReader.readGcode(rbxproj)).thenAnswer(i -> Optional.of(extracted));

		com.fasterxml.jackson.databind.node.ObjectNode preview = coordinator.slicePreviewJson();

		assertThat(preview.get("slicedAt").asText()).isEqualTo("t1");
		assertThat(preview.get("layers")).hasSize(50);
		assertThat(preview.get("layers").get(49).get("z").asDouble()).isEqualTo(15.0);
		assertThat(preview.get("layers").get(0).get("seconds").asDouble()).isGreaterThan(0);
		assertThat(preview.get("extrusionsUrl").asText()).startsWith("app://slice-preview/extrusions?rev=");
		// both extruders were used: each reel carries its cached material's identity, length and weight
		assertThat(preview.get("reels")).hasSize(2);
		assertThat(preview.get("reels").get(0).get("name").asText()).isEqualTo("PLA Red");
		assertThat(preview.get("reels").get(0).get("colourHex").asText()).isEqualTo("FF0000");
		assertThat(preview.get("reels").get(1).get("name").asText()).isEqualTo("PLA Blue");
		// the dual-material head's tool 0 prints through extruder D (the second reel), tool 1 through E
		assertThat(preview.get("nozzles").get(0).get("extruder").asInt()).isEqualTo(1);
		assertThat(preview.get("nozzles").get(1).get("extruder").asInt()).isEqualTo(0);
		assertThat(preview.get("reels").get(0).get("lengthM").asDouble()).isGreaterThan(0.5);
		assertThat(preview.get("reels").get(0).get("grams").asDouble()).isGreaterThan(1.0);

		byte[] extrusions = coordinator.readSlicePreviewBuffer("extrusions");
		byte[] travels = coordinator.readSlicePreviewBuffer("travels");
		int extrusionCount = extrusions.length / (GcodeToolpath.EXTRUSION_STRIDE * Float.BYTES);
		assertThat(extrusions.length).isEqualTo(extrusionCount * GcodeToolpath.EXTRUSION_STRIDE * Float.BYTES);
		assertThat(preview.get("layers").get(49).get("extrusionEnd").asInt()).isEqualTo(extrusionCount);
		assertThat(travels.length % (GcodeToolpath.TRAVEL_STRIDE * Float.BYTES)).isZero();
		assertThat(preview.get("layers").get(49).get("travelEnd").asInt())
				.isEqualTo(travels.length / (GcodeToolpath.TRAVEL_STRIDE * Float.BYTES));

		// the playback clock: two floats per segment, and the print ends when the estimate says it does
		byte[] timeline = coordinator.readSlicePreviewBuffer("timeline");
		assertThat(timeline.length).isEqualTo(2 * Float.BYTES * (extrusions.length / (GcodeToolpath.EXTRUSION_STRIDE * Float.BYTES)
				+ travels.length / (GcodeToolpath.TRAVEL_STRIDE * Float.BYTES)));
		assertThat(preview.get("timelineUrl").asText()).startsWith("app://slice-preview/timeline?rev=");
		assertThat(preview.get("duration").asDouble()).isCloseTo(preview.get("predictedDuration").asDouble(),
				org.assertj.core.data.Offset.offset(1e-6));
		assertThat(preview.get("waits").get(0).get("kind").asText()).isEqualTo("homing");

		verify(projectReader, times(1)).readGcode(rbxproj); // one parse served all four reads
		assertThat(Files.exists(extracted)).isFalse(); // the extracted copy is not left behind
	}

	@Test
	void slicePreview_isNotFoundForAProjectThatWasNeverSliced_andItsBuffersAreNull()
	{
		Path rbxproj = Path.of("/tmp/a.rbxproj");
		givenSavedActiveProject(rbxproj);
		when(projectReader.readGcodeSettings(rbxproj)).thenReturn(Optional.empty());

		assertThatThrownBy(() -> coordinator.slicePreviewJson()).isInstanceOf(NoSuchElementException.class);
		assertThat(coordinator.readSlicePreviewBuffer("extrusions")).isNull();
	}

	@Test
	void slice_carriesTheSafetyFeaturesPreferenceIntoThePrintContext() throws Exception
	{
		activate(project);
		givenSliceable(project, Path.of("/tmp/a.rbxproj"));
		ArgumentCaptor<SliceJob> job = ArgumentCaptor.forClass(SliceJob.class);
		when(sliceWorkflow.run(job.capture(), any(), any())).thenReturn(SliceOutcome.cancelled(SlicePhase.SLICE));

		when(printingPreferences.isSafetyFeaturesEnabled()).thenReturn(true);
		coordinator.slice().get();
		when(printingPreferences.isSafetyFeaturesEnabled()).thenReturn(false);
		coordinator.slice().get();

		assertThat(job.getAllValues()).extracting(j -> j.printContext().safetyFeaturesRequired())
				.containsExactly(true, false);
	}

	@Test
	void cancelSlice_reachesTheWorkflowsIsCancelledCheck() throws Exception
	{
		activate(project);
		givenSliceable(project, Path.of("/tmp/a.rbxproj"));

		when(sliceWorkflow.run(any(), any(), any())).thenAnswer(invocation ->
		{
			coordinator.cancelSlice();
			boolean cancelled = invocation.<java.util.function.BooleanSupplier>getArgument(1).getAsBoolean();
			return cancelled ? SliceOutcome.cancelled(SlicePhase.SLICE) : SliceOutcome.failed(SlicePhase.SLICE, "not cancelled");
		});

		assertThat(coordinator.slice().get().status()).isEqualTo(SliceStatus.CANCELLED);
	}

	// -------------------------------------------------------------------------
	// Printing a cached slice
	// -------------------------------------------------------------------------

	/** The keys legacy's Root deserialises a job's statistics from — nothing else may be sent (unknown ones are refused). */
	private static final List<String> LEGACY_STATISTICS_KEYS = List.of("printedWithHeadID", "printedWithHeadType",
			"requiresMaterial1", "requiresMaterial2", "printJobID", "projectName", "profileName", "layerHeight",
			"numberOfLines", "eVolumeUsed", "dVolumeUsed", "layerNumberToLineNumber",
			"layerNumberToPredictedDuration_E_FeedrateDependent", "layerNumberToPredictedDuration_D_FeedrateDependent",
			"layerNumberToPredictedDuration_FeedrateIndependent", "predictedDuration", "lineNumberOfFirstExtrusion",
			"projectPath");

	/** A real post-processed slice with its statistics appended, as the workflow leaves it, stamped with a 16-character job id. */
	private Path extractedSlice(Path directory, String extraLine) throws IOException
	{
		Path extracted = directory.resolve("output.gcode");
		try (java.io.InputStream in = getClass().getResourceAsStream("/gcode/cura_2_colour_dice_robox.gcode");
				java.io.InputStream stats = getClass().getResourceAsStream("/gcode/cura_2_colour_dice.statistics"))
		{
			String statistics = new String(stats.readAllBytes(), java.nio.charset.StandardCharsets.ISO_8859_1)
					.replace("\"GOLDEN-cura_2_colour_dice\"", "\"1234567890123456\"");
			Files.write(extracted, in.readAllBytes());
			if (extraLine != null)
				Files.writeString(extracted, extraLine + "\n", java.nio.file.StandardOpenOption.APPEND);
			Files.writeString(extracted, statistics, java.nio.charset.StandardCharsets.ISO_8859_1,
					java.nio.file.StandardOpenOption.APPEND);
		}
		return extracted;
	}

	private void givenASlicedProject(Path rbxproj, Path extracted, boolean stale) throws IOException
	{
		givenSavedActiveProject(rbxproj);
		when(project.getProjectName()).thenReturn("My project");
		when(projectReader.readGcodeSettings(rbxproj)).thenReturn(Optional.of(cachedSlice("t1")));
		// every extraction is a fresh copy at the same path: the parse for display deletes its own
		byte[] content = Files.readAllBytes(extracted);
		when(projectReader.readGcode(rbxproj)).thenAnswer(i ->
		{
			Files.write(extracted, content);
			return Optional.of(extracted);
		});
		when(sliceWorkflow.isStale(eq(project), eq(rbxproj), any())).thenReturn(stale);
	}

	@Test
	void printableSlice_handsBackTheCachedSliceWithTheStatisticsAsLegacyRootExpectsThem(@TempDir Path tempDir) throws Exception
	{
		Path rbxproj = Path.of("/tmp/a.rbxproj");
		Path extracted = extractedSlice(tempDir, null);
		givenASlicedProject(rbxproj, extracted, false);

		ProjectCoordinator.PrintableSlice slice = coordinator.printableSlice(null);

		assertThat(slice.printer()).isSameAs(printer);
		assertThat(slice.projectName()).isEqualTo("My project");
		assertThat(slice.gcode()).isEqualTo(extracted).exists();   // the caller deletes it once sent
		assertThat(slice.jobId()).isEqualTo("1234567890123456");
		assertThat(slice.numberOfLines()).isEqualTo(13974);
		// the parsed slice rides along, so the print can be followed on it
		assertThat(slice.toolpath().layers()).hasSize(50);
		assertThat(slice.slicedAt()).isEqualTo("t1");
		assertThat(coordinator.printableSlice(null).toolpath()).as("parsed once per slice").isSameAs(slice.toolpath());
		try (Stream<String> lines = Files.lines(extracted, java.nio.charset.StandardCharsets.ISO_8859_1))
		{
			assertThat(slice.fileLines()).isEqualTo((int) lines.count());
		}

		JsonNode statistics = new com.fasterxml.jackson.databind.ObjectMapper().readTree(slice.statisticsJson());
		assertThat(statistics.fieldNames()).toIterable().containsExactlyInAnyOrderElementsOf(LEGACY_STATISTICS_KEYS);
		assertThat(statistics.get("printJobID").asText()).isEqualTo("1234567890123456");
		assertThat(statistics.get("layerNumberToLineNumber").isArray()).isTrue();
		assertThat(statistics.get("layerNumberToPredictedDuration_FeedrateIndependent").isObject()).isTrue();
	}

	@Test
	void printableSlice_ofAStaleSlice_isRefusedWithoutExtractingAnything(@TempDir Path tempDir) throws Exception
	{
		Path rbxproj = Path.of("/tmp/a.rbxproj");
		givenASlicedProject(rbxproj, extractedSlice(tempDir, null), true);

		assertThatThrownBy(() -> coordinator.printableSlice(null))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("out of date");
		verify(projectReader, never()).readGcode(any());
	}

	@Test
	void printableSlice_ofAProjectThatWasNeverSliced_isRefused()
	{
		Path rbxproj = Path.of("/tmp/a.rbxproj");
		givenSavedActiveProject(rbxproj);
		when(projectReader.readGcodeSettings(rbxproj)).thenReturn(Optional.empty());

		assertThatThrownBy(() -> coordinator.printableSlice(null))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("not been sliced");
	}

	@Test
	void exportGcode_writesTheCachedSliceByteForByteAndLeavesNoTemporaryCopy(@TempDir Path tempDir) throws Exception
	{
		Path rbxproj = Path.of("/tmp/a.rbxproj");
		Path extracted = extractedSlice(tempDir, null);
		byte[] expected = Files.readAllBytes(extracted);
		givenASlicedProject(rbxproj, extracted, false);
		Path destination = tempDir.resolve("out").resolve("My project.gcode");
		Files.createDirectories(destination.getParent());
		Files.writeString(destination, "an older export");

		ProjectCoordinator.GcodeExportTarget target = coordinator.gcodeExportTarget(null);
		// the export goes by the concrete id, so it still finds the project once the dialog is closed
		when(projectManager.getSession(target.projectId())).thenReturn(sessionOf(project));
		when(subsystem.registeredPrinters()).thenReturn(List.of(printer));
		coordinator.exportGcode(target.projectId(), destination);

		assertThat(target.projectName()).isEqualTo("My project");
		assertThat(target.directory()).isEqualTo(rbxproj.toAbsolutePath().getParent());
		assertThat(destination).hasBinaryContent(expected);
		assertThat(extracted).as("the extracted copy was moved, not left behind").doesNotExist();
	}

	@Test
	void exportGcode_ofAStaleSlice_isRefusedBeforeAnythingIsWritten(@TempDir Path tempDir) throws Exception
	{
		Path rbxproj = Path.of("/tmp/a.rbxproj");
		givenASlicedProject(rbxproj, extractedSlice(tempDir, null), true);
		Path destination = tempDir.resolve("out.gcode");

		assertThatThrownBy(() -> coordinator.gcodeExportTarget(null))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("out of date");
		assertThatThrownBy(() -> coordinator.exportGcode(null, destination))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("out of date");
		assertThat(destination).doesNotExist();
		verify(projectReader, never()).readGcode(any());
	}

	@Test
	void exportGcode_ofAProjectThatWasNeverSliced_isRefused()
	{
		Path rbxproj = Path.of("/tmp/a.rbxproj");
		givenSavedActiveProject(rbxproj);
		when(projectReader.readGcodeSettings(rbxproj)).thenReturn(Optional.empty());

		assertThatThrownBy(() -> coordinator.gcodeExportTarget(null))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("not been sliced");
	}

	@Test
	void exportGcode_ofAProjectThatWasNeverSaved_isRefused()
	{
		givenSavedActiveProject(null);

		assertThatThrownBy(() -> coordinator.gcodeExportTarget(null))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("Save the project");
	}

	@Test
	void exportGcode_toAnUnwritableDestination_failsAndDeletesTheExtractedCopy(@TempDir Path tempDir) throws Exception
	{
		Path rbxproj = Path.of("/tmp/a.rbxproj");
		Path extracted = extractedSlice(tempDir, null);
		givenASlicedProject(rbxproj, extracted, false);

		assertThatThrownBy(() -> coordinator.exportGcode(null, tempDir.resolve("missing-folder").resolve("x.gcode")))
				.isInstanceOf(java.io.UncheckedIOException.class);
		assertThat(extracted).doesNotExist();
	}

	@Test
	void printableSlice_withAnUnexpandedMacroLine_isRefusedAndLeavesNoFileBehind(@TempDir Path tempDir) throws Exception
	{
		Path rbxproj = Path.of("/tmp/a.rbxproj");
		Path extracted = extractedSlice(tempDir, "Macro:before_print");
		givenASlicedProject(rbxproj, extracted, false);

		assertThatThrownBy(() -> coordinator.printableSlice(null))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("unexpanded macro");
		assertThat(extracted).doesNotExist();
	}

	@Test
	void printableSlice_whoseStatisticsCarryNoSixteenCharacterJobId_isRefused(@TempDir Path tempDir) throws Exception
	{
		Path rbxproj = Path.of("/tmp/a.rbxproj");
		Path extracted = tempDir.resolve("output.gcode");
		try (java.io.InputStream in = getClass().getResourceAsStream("/gcode/cura_2_colour_dice_robox.gcode");
				java.io.InputStream stats = getClass().getResourceAsStream("/gcode/cura_2_colour_dice.statistics"))
		{
			Files.write(extracted, in.readAllBytes());   // the fixture's own job id is 25 characters
			Files.write(extracted, stats.readAllBytes(), java.nio.file.StandardOpenOption.APPEND);
		}
		givenASlicedProject(rbxproj, extracted, false);

		assertThatThrownBy(() -> coordinator.printableSlice(null))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("print job id");
		assertThat(extracted).doesNotExist();
	}
}
