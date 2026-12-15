package org.rbxslicer.browser;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Collections;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.rbxslicer.material.MaterialLibraryManager;
import org.rbxslicer.mesh.MeshBounds;
import org.rbxslicer.mesh.MeshSeparator;
import org.rbxslicer.mesh.MeshTransform;
import org.rbxslicer.mesh.ObjMeshReader;
import org.rbxslicer.mesh.ObjPart;
import org.rbxslicer.mesh.ObjPartJoiner;
import org.rbxslicer.mesh.StlMeshReader;
import org.rbxslicer.mesh.StepMeshReader;
import org.rbxslicer.mesh.StepPart;
import org.rbxslicer.mesh.StlMeshWriter;
import org.rbxslicer.mesh.TriangleMesh;
import org.rbxslicer.mesh.arrange.ArrangeItem;
import org.rbxslicer.mesh.arrange.ArrangeOptions;
import org.rbxslicer.mesh.arrange.ArrangeResult;
import org.rbxslicer.mesh.arrange.BedArranger;
import org.rbxslicer.postprocessor.stats.PrintJobStatistics;
import org.rbxslicer.printer.definition.RbxPrinter;
import org.rbxslicer.printer.manager.PrinterSubsystem;
import org.rbxslicer.printer.manager.PrintingPreferences;
import org.rbxslicer.printer.manager.RegisteredPrinter;
import org.rbxslicer.printer.protocol.domain.EEPROMState;
import org.rbxslicer.printer.state.HeadState;
import org.rbxslicer.printer.state.PrinterState;
import org.rbxslicer.printer.state.ReelState;
import org.rbxslicer.printprofile.PrintProfileEntry;
import org.rbxslicer.printhead.HeadType;
import org.rbxslicer.printhead.Nozzle;
import org.rbxslicer.printhead.RbxPrintHead;
import org.rbxslicer.printprofile.PrintProfileLibraryManager;
import org.rbxslicer.printprofile.ProfileValidator;
import org.rbxslicer.printprofile.RbxPrintProfile;
import org.rbxslicer.project.ProjectProfileCatalog;
import org.rbxslicer.project.api.IProject;
import org.rbxslicer.project.api.IProjectFactory;
import org.rbxslicer.project.api.IProjectModel;
import org.rbxslicer.project.api.ModelOriginal;
import org.rbxslicer.project.api.IProjectReader;
import org.rbxslicer.project.data.ProjectMetadata;
import org.rbxslicer.project.data.GcodeMaterialRecord;
import org.rbxslicer.project.data.GcodeSettingsData;
import org.rbxslicer.project.data.GroupOrigin;
import org.rbxslicer.project.data.ModelTransformData;
import org.rbxslicer.project.data.ProfileRef;
import org.rbxslicer.project.manager.ProjectManager;
import org.rbxslicer.project.manager.ProjectSession;
import org.rbxslicer.project.manager.ProjectSummary;

import org.rbxslicer.workflow.PrintContext;
import org.rbxslicer.workflow.SliceJob;
import org.rbxslicer.workflow.SliceOutcome;
import org.rbxslicer.workflow.SlicePhase;
import org.rbxslicer.workflow.SliceWorkflow;
import org.rbxslicer.settings.ArrangePreferences;
import org.rbxslicer.settings.NotificationPreferences.Event;
import org.rbxslicer.workflow.SliceStatus;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Bridges {@link ProjectManager} to the JS layer for the printers panel's projects section — the
 * {@code ProjectManager} counterpart of {@link PrinterPanelCoordinator}, and the only class in
 * this module that touches it. Its project list always follows
 * {@link PrinterPanelCoordinator}'s active selection ({@link #start()} subscribes to
 * {@link PrinterPanelCoordinator#addActivePrinterListener}), so nothing else needs to know
 * which printer is selected to keep this section in sync.
 *
 * <p><b>Open vs. active.</b> {@code ProjectManager} distinguishes a project that's merely
 * <i>open</i> (a registered {@code ProjectSummary} — {@link #createProject}/{@link #openProject}
 * both register one) from a printer's one <i>active</i> project (a fully loaded {@code IProject}
 * — see {@link ProjectManager}'s own "Open vs. active" Javadoc). {@link #createProject}/
 * {@link #openProject} both activate the project they add; {@link #setActiveProject} is how a
 * row click activates a different already-open one.
 *
 * <p><b>"Close" means "forget."</b> {@link #closeProject} removes a list entry and never touches
 * the {@code .rbxproj} file on disk — matching {@code CMD_CLOSE_LIBRARY}'s convention for model
 * libraries, not the design source's "close an open editor tab."
 *
 * <p><b>Eject teardown.</b> {@link PrinterPanelCoordinator#addActivePrinterListener} only fires
 * for the panel's own selection — ejecting a printer that isn't currently active never touches it,
 * yet that printer's active project (if any) still needs to be closed. {@link #start()} also
 * subscribes {@link #onPrinterSetChanged} directly to {@link PrinterSubsystem}'s own printer-set
 * change (the same source {@link PrinterPanelCoordinator} itself listens to) to catch that case.
 *
 * <p><b>Print profile.</b> The Prepare view's Quality picker edits the active project's
 * {@link IProject#getSelectedProfile()}, offering the profiles for the active printer's fitted
 * head ({@link ProjectProfileCatalog#forHead}). Every {@link #pushProjects} first reconciles that
 * selection against the fitted head ({@link #reconcileSelectedProfile}: keep the same id if the
 * head has it, else {@code normal}, else the first option) and saves the project if it changed;
 * a head swap is detected from the active printer's state ticks and pushes the same way.
 *
 * <p><b>Print setting overrides.</b> The Print settings panel's per-setting edits are the active
 * project's {@link IProject#getSettingOverrides()} — a sparse map layered over the selected
 * profile (see {@link PrintSettings} for the whitelist and {@link #setPrintSettings}). They are
 * head- and profile-specific, so picking another profile or a head swap clears them.
 *
 * <p><b>Models.</b> {@link #addModelFromFile} adds a mesh file to the active project, centred on
 * the printer's print volume and resting on the bed, and saves the archive. The push carries
 * {@code projectModels}: one entry per top-level <i>leaf</i> of the active project with its
 * placement and an {@code app://project-mesh/} URL (content-addressed by archive entry path, so
 * the UI can cache geometry by URL). Top-level groups are skipped — nothing in rbxslicer creates
 * them yet, and composing group transforms is out of scope.
 *
 * <p><b>Undo.</b> Every edit of a project's model tree (add, paste, delete, scale, placement, group,
 * ungroup, extruder, lock, Arrange) is one undo step: {@link #recordedEdit} captures the tree
 * ({@link ModelTreeSnapshot}) before the edit and keeps it in the project's {@link UndoHistory} only
 * if the edit succeeds. {@link #undo}/{@link #redo} swap the tree back and save. Stacks live in
 * memory for as long as the project is open ({@link #closeProject}, eject and app exit drop them),
 * and the push's {@code projectUndo} says whether either is available. Print profile and setting
 * overrides are not part of the tree and are not undone.
 *
 * <p><b>Slicing.</b> Each open project slices independently ({@link #slice}): the project's own
 * thread validates and saves it, then {@link SliceWorkflow} runs on a bounded shared pool
 * ({@link #SLICE_PARALLELISM} at once, the rest queue) against a fresh copy of the saved archive —
 * so the live project is never touched by the workflow, and the project's thread stays free. While
 * a project slices it refuses edits (409); every other project stays fully editable. Progress
 * reaches the UI as the push's {@code slices} map ({@code {<project id>: {phase, progress}}}, always
 * the whole map). Safety features follow {@link PrintingPreferences#isSafetyFeaturesEnabled()}
 * ({@link PrintContext#safetyFeaturesRequired()}).
 *
 * <p><b>Threading.</b> {@link ProjectManager} is only a registry; every {@link IProject} lives in a
 * {@link ProjectSession} with its own single thread, and all work on that project — edits, saves,
 * mesh and preview reads — is submitted there. The calling thread (CEF, {@code printer-io}) blocks
 * only on the one project it asked about, never on another project's slice or save. Code on a
 * project's thread must never call back into {@link PrinterPanelCoordinator}: its
 * {@code synchronized} {@code selectPrinter} runs the active-printer listeners (→
 * {@link #pushProjects}) while holding its monitor and waits on a project thread, so the active
 * printer is resolved on the calling thread and passed in. Commands act on the active printer's
 * active project unless they name a project id (slice, cancel, preview do).
 */
@Singleton
public class ProjectCoordinator extends APushCoordinator
{
	private static final Logger LOGGER = LogManager.getLogger();
	private static final ObjectMapper MAPPER = new ObjectMapper();

	/** Uniform scale bounds for {@link #setModelScale} (10%–1000%, matching the model toolbar). */
	private static final double MIN_MODEL_SCALE = 0.1;
	private static final double MAX_MODEL_SCALE = 10.0;

	/**
	 * The most separate pieces an import is split into. A mesh with more is almost certainly an
	 * unwelded "every triangle loose" export, not a set of parts anyone wants to pick one by one,
	 * so it stays a single model.
	 */
	static final int MAX_GROUP_PARTS = 64;

	private static final ModelTransformData IDENTITY_TRANSFORM = new ModelTransformData(0, 0, 0, 1, 1, 1, 0, 0, 0);

	/**
	 * How many projects may slice at once. Each slice is a native CuraEngine process (itself
	 * multi-threaded) plus the whole gcode in heap, so this is capped well below "one per open
	 * project"; override with {@code -Drbxslicer.slice.parallelism=N}.
	 */
	static final int SLICE_PARALLELISM = sliceParallelism();

	private static int sliceParallelism()
	{
		int fallback = Math.max(1, Runtime.getRuntime().availableProcessors() / 2);
		try
		{
			return Math.max(1, Integer.getInteger("rbxslicer.slice.parallelism", fallback));
		}
		catch (SecurityException e)
		{
			return fallback;
		}
	}

	private final ProjectManager projectManager;
	private final PrinterPanelCoordinator panelCoordinator;
	private final PrinterSubsystem subsystem;
	private final PrintProfileLibraryManager profileLibrary;
	private final IProjectFactory projectFactory;
	private final SliceWorkflow sliceWorkflow;
	private final MaterialLibraryManager materialLibrary;
	private final PrintingPreferences printingPreferences;
	private final ArrangePreferences arrangePreferences;
	private final IProjectReader projectReader;
	private final NotificationCoordinator notifications;

	/** The parsed gcode of one project's cached slice, keyed by where and when it was sliced. */
	private record CachedPreview(Path path, String slicedAt, GcodeToolpath toolpath, List<GcodeMaterialRecord> materials)
	{
	}

	/** Each project's last slice parsed for Preview, by {@link ProjectSession#getId()}; written only on that project's thread. */
	private final Map<String, CachedPreview> previews = new ConcurrentHashMap<>();

	/** The phase and fraction of every running slice, by {@link ProjectSession#getId()} — the push's {@code slices} field. */
	private final Map<String, ObjectNode> sliceProgress = new ConcurrentHashMap<>();

	/** Each project's undo/redo stacks, by {@link ProjectSession#getId()}; touched only on that project's thread. */
	private final Map<String, UndoHistory> histories = new ConcurrentHashMap<>();

	private final Runnable onActivePrinterChanged = this::pushProjects;
	private final Runnable onPrinterSetChanged = this::reconcileEjectedPrinters;
	private final BiConsumer<RegisteredPrinter, PrinterState> onPrinterState = this::onPrinterState;

	/** The active printer's fitted head type as of the last reconcile ({@code null} = none), so a
	 *  state tick only triggers work when the head actually changed. */
	private volatile String lastHeadType;

	/** Runs the slices — at most the pool size at once, the rest queue (see class Javadoc's
	 *  "Threading" section). Daemon, so a missed {@link #stop()} can never wedge JVM exit. */
	private final ExecutorService slicePool;

	@Inject
	public ProjectCoordinator(ProjectManager projectManager, PrinterPanelCoordinator panelCoordinator,
			PrinterSubsystem subsystem, PrintProfileLibraryManager profileLibrary, IProjectFactory projectFactory,
			SliceWorkflow sliceWorkflow, MaterialLibraryManager materialLibrary,
			PrintingPreferences printingPreferences, ArrangePreferences arrangePreferences, IProjectReader projectReader,
			NotificationCoordinator notifications)
	{
		this(projectManager, panelCoordinator, subsystem, profileLibrary, projectFactory, sliceWorkflow,
				materialLibrary, printingPreferences, arrangePreferences, projectReader, notifications,
				SLICE_PARALLELISM);
	}

	/** As the injected constructor, with an explicit number of slices that may run at once (tests pin it). */
	ProjectCoordinator(ProjectManager projectManager, PrinterPanelCoordinator panelCoordinator,
			PrinterSubsystem subsystem, PrintProfileLibraryManager profileLibrary, IProjectFactory projectFactory,
			SliceWorkflow sliceWorkflow, MaterialLibraryManager materialLibrary,
			PrintingPreferences printingPreferences, ArrangePreferences arrangePreferences, IProjectReader projectReader,
			NotificationCoordinator notifications, int sliceParallelism)
	{
		this.slicePool = Executors.newFixedThreadPool(sliceParallelism, new ThreadFactory()
		{
			private final AtomicInteger count = new AtomicInteger();

			@Override
			public Thread newThread(Runnable r)
			{
				Thread t = new Thread(r, "slice-" + count.incrementAndGet());
				t.setDaemon(true);
				return t;
			}
		});
		this.projectManager = projectManager;
		this.panelCoordinator = panelCoordinator;
		this.subsystem = subsystem;
		this.profileLibrary = profileLibrary;
		this.projectFactory = projectFactory;
		this.sliceWorkflow = sliceWorkflow;
		this.materialLibrary = materialLibrary;
		this.printingPreferences = printingPreferences;
		this.arrangePreferences = arrangePreferences;
		this.projectReader = projectReader;
		this.notifications = notifications;
	}

	/** Subscribes to the active-printer selection and the printer set itself (see the class
	 *  Javadoc's "Eject teardown" section). Call once, at app startup. */
	public void start()
	{
		panelCoordinator.addActivePrinterListener(onActivePrinterChanged);
		subsystem.addPrinterChangeListener(onPrinterSetChanged);
		panelCoordinator.addPrinterStateListener(onPrinterState);
		LOGGER.info("ProjectCoordinator started");
	}

	/** Unsubscribes, stops the slice pool and asks every running slice to stop. Call on window close. */
	public void stop()
	{
		panelCoordinator.removeActivePrinterListener(onActivePrinterChanged);
		subsystem.removePrinterChangeListener(onPrinterSetChanged);
		panelCoordinator.removePrinterStateListener(onPrinterState);
		slicePool.shutdown();
		for (ProjectSession session : projectManager.getLiveSessions())
			session.cancelSlice();
		LOGGER.info("ProjectCoordinator stopped");
	}

	/** The active printer's project list — {@code []} if none is selected or it has none. Each
	 *  row's own {@code active} flag names the printer's currently loaded project, if any. */
	public ArrayNode projectsArrayJson()
	{
		return panelCoordinator.activePrinter()
				.map(printer -> ProjectJson.projectsArray(projectsForPrinter(printer), activeSummaryFor(printer)))
				.orElseGet(() -> ProjectJson.projectsArray(List.of(), null));
	}

	/** The Quality picker's state for the active printer/project — see
	 *  {@link #printProfilesJsonFor}. */
	public ObjectNode printProfilesJson()
	{
		Optional<RegisteredPrinter> active = panelCoordinator.activePrinter();
		return readActive(active, project -> printProfilesJsonFor(active, project));
	}

	/**
	 * Selects a print profile on the active project and saves it. See
	 * {@link BridgeContract#CMD_SET_PRINT_PROFILE}.
	 *
	 * @throws NoSuchElementException   if no printer is active, or it has no active project
	 * @throws IllegalStateException    if no head is fitted
	 * @throws IllegalArgumentException if {@code id} isn't one of the fitted head's profiles
	 */
	public void setPrintProfile(String id)
	{
		RegisteredPrinter printer = panelCoordinator.activePrinter()
				.orElseThrow(() -> new NoSuchElementException("No printer selected"));
		ProjectSession session = requireActiveSession(printer);
		session.runEdit(project -> {
			String headType = headTypeOf(printer);
			if (headType == null)
				throw new IllegalStateException("No print head fitted");
			boolean offered = ProjectProfileCatalog.forHead(profileLibrary, project, headType).stream()
					.anyMatch(e -> e.getProfile().getId().equals(id));
			if (!offered)
				throw new IllegalArgumentException("Profile '" + id + "' is not available for head " + headType);
			project.setSelectedProfile(new ProfileRef(headType, id));
			project.setSettingOverrides(Map.of());
			try
			{
				saveIfPersisted(session, project);
			}
			catch (IOException e)
			{
				throw new UncheckedIOException(e);
			}
		});
		pushProjects();
	}

	/**
	 * Sets or clears overrides of the selected print profile's settings on the active project and
	 * saves. See {@link BridgeContract#CMD_SET_PRINT_SETTINGS}. A {@code null} value clears that
	 * override; a value equal to the profile's own is dropped rather than stored, so an override
	 * always means "differs from the profile". All-or-nothing: on any failure the project is left
	 * as it was.
	 *
	 * @throws NoSuchElementException   if no printer is active, or it has no active project
	 * @throws IllegalStateException    if no head is fitted or the selected profile can't be resolved
	 * @throws IllegalArgumentException if a key isn't overridable, a value is out of range, or the
	 *                                  profile with the overrides applied fails validation
	 */
	public void setPrintSettings(Map<String, Object> changes)
	{
		RegisteredPrinter printer = panelCoordinator.activePrinter()
				.orElseThrow(() -> new NoSuchElementException("No printer selected"));
		ProjectSession session = requireActiveSession(printer);
		session.runEdit(project -> {
			if (headTypeOf(printer) == null)
				throw new IllegalStateException("No print head fitted");
			RbxPrintProfile profile = ProjectProfileCatalog
					.resolveSelectedIgnoringOverrides(profileLibrary, project, project.getSelectedProfile())
					.orElseThrow(() -> new IllegalStateException("No print profile selected"));

			Map<String, Object> previous = project.getSettingOverrides();
			Map<String, Object> updated = new LinkedHashMap<>(previous);
			Map<String, Object> profileValues = PrintSettings.effectiveSettings(profile);
			for (Map.Entry<String, Object> change : changes.entrySet())
			{
				String key = change.getKey();
				if (change.getValue() == null)
				{
					PrintSettings.requireKnown(key);
					updated.remove(key);
					continue;
				}
				Object value = PrintSettings.normalise(key, change.getValue());
				if (PrintSettings.sameValue(value, profileValues.get(key)))
					updated.remove(key);
				else
					updated.put(key, value);
			}
			PrintSettings.syncBrimLines(profile, changes, updated);
			PrintSettings.syncWallNozzle(profile, changes, updated);
			PrintSettings.syncWallLineWidth(profile, changes, updated, nozzleDiametersOf(printer));

			ProfileValidator.ValidationResult validation =
				ProfileValidator.validate(ProjectProfileCatalog.applyOverrides(profile, updated));
			if (!validation.isValid())
				throw new IllegalArgumentException("Settings rejected: " + String.join("; ", validation.errors()));

			project.setSettingOverrides(updated);
			try
			{
				saveIfPersisted(session, project);
			}
			catch (IOException e)
			{
				project.setSettingOverrides(previous);
				throw new UncheckedIOException(e);
			}
		});
		pushProjects();
	}

	/**
	 * Assigns a top-level model of the active project to an extruder and saves. See
	 * {@link BridgeContract#CMD_SET_PROJECT_MODEL_EXTRUDER}.
	 *
	 * @throws NoSuchElementException   if no printer/project is active or {@code index} is not a model
	 * @throws IllegalArgumentException if {@code extruder} is not 0 or 1
	 */
	public void setModelExtruder(int index, int extruder)
	{
		setModelExtruder(index, null, extruder);
	}

	/**
	 * As {@link #setModelExtruder(int, int)}, but {@code path} (when not {@code null} or empty)
	 * names a node below the top-level model at {@code index}: the child positions to follow, one
	 * per level. With no path, or a path to a group, every leaf under the node is assigned.
	 *
	 * @throws NoSuchElementException   if no printer/project is active, or {@code index}/{@code path}
	 *                                  is not a model/node
	 * @throws IllegalArgumentException if {@code extruder} is not 0 or 1, or is 1 while the fitted
	 *                                  head has a single nozzle heater
	 */
	public void setModelExtruder(int index, List<Integer> path, int extruder)
	{
		if (extruder != 0 && extruder != 1)
			throw new IllegalArgumentException("extruder must be 0 or 1");
		Optional<RegisteredPrinter> printer = panelCoordinator.activePrinter();
		if (extruder == 1 && printer.map(p -> hasSingleHeaterHead(p.getState())).orElse(false))
			throw new IllegalArgumentException("The fitted head has one nozzle heater - only reel 1 can be used");
		ProjectSession session = requireActiveSession(printer);
		recordedRunEdit(session, project -> {
			IProjectModel node = nodeAt(topLevelModel(project, index), path);
			if (node.getChildren().isEmpty())
				node.setExtruder(extruder);
			else
				for (IProjectModel leaf : node.getLeafModels())
					leaf.setExtruder(extruder);
			saveQuietly(session, project);
		});
		pushProjects();
	}

	/**
	 * Removes a top-level model from the active project and saves. Later models' indices shift down
	 * by one. The model's stored mesh stays in the archive ({@code RbxprojWriter#write} never prunes
	 * it). See {@link BridgeContract#CMD_REMOVE_PROJECT_MODEL}.
	 *
	 * @throws NoSuchElementException if no printer/project is active or {@code index} is not a model
	 */
	public void removeModel(int index)
	{
		removeModel(index, null);
	}

	/**
	 * As {@link #removeModel(int)}, but {@code path} (when not {@code null} or empty) names a node
	 * below the top-level model at {@code index} to remove instead of the whole model. A group left
	 * with no children is removed in turn; one left with a single child is replaced by it where
	 * that loses nothing (see {@link #collapse}), so the project doesn't keep a group of one.
	 *
	 * @throws NoSuchElementException if no printer/project is active, or {@code index}/{@code path}
	 *                                is not a model/node
	 */
	public void removeModel(int index, List<Integer> path)
	{
		ProjectSession session = requireActiveSession(panelCoordinator.activePrinter());
		recordedRunEdit(session, project -> {
			List<IProjectModel> topLevel = project.getTopLevelModels();
			IProjectModel model = topLevelModel(project, index);
			if (path == null || path.isEmpty())
				topLevel.remove(model);
			else
				removeNode(topLevel, index, model, path);
			saveQuietly(session, project);
		});
		pushProjects();
	}

	private UndoHistory historyOf(ProjectSession session)
	{
		return histories.computeIfAbsent(session.getId(), id -> new UndoHistory());
	}

	/**
	 * Runs a model-tree edit on the project's thread as one undo step: the tree is captured first and
	 * kept only if {@code edit} returns normally, so a refused edit leaves nothing to undo.
	 * {@code worthRecording} can decline a step that changed nothing (e.g. an Arrange that placed no one).
	 */
	private <T> T recordedEdit(ProjectSession session, Function<IProject, T> edit, Predicate<T> worthRecording)
	{
		return session.<T>callEdit(project -> {
			ModelTreeSnapshot before = ModelTreeSnapshot.capture(project);
			T result = edit.apply(project);
			if (worthRecording.test(result))
				historyOf(session).record(before);
			return result;
		});
	}

	private <T> T recordedEdit(ProjectSession session, Function<IProject, T> edit)
	{
		return recordedEdit(session, edit, result -> true);
	}

	private void recordedRunEdit(ProjectSession session, Consumer<IProject> edit)
	{
		recordedEdit(session, project -> {
			edit.accept(project);
			return Boolean.TRUE;
		});
	}

	/**
	 * Undoes the active project's last model-tree edit (add, delete, scale, rotate, move, group,
	 * ungroup, extruder, lock, Arrange) and saves. See {@link BridgeContract#CMD_UNDO_PROJECT}.
	 *
	 * @return whether anything was undone ({@code false}: nothing to undo)
	 * @throws NoSuchElementException if no printer is active, or it has no active project
	 * @throws IllegalStateException  if the project is being sliced
	 */
	public boolean undo()
	{
		return stepHistory(true);
	}

	/**
	 * Redoes what {@link #undo()} undid, until the next edit. See {@link BridgeContract#CMD_REDO_PROJECT}.
	 *
	 * @return whether anything was redone ({@code false}: nothing to redo)
	 * @throws NoSuchElementException if no printer is active, or it has no active project
	 * @throws IllegalStateException  if the project is being sliced
	 */
	public boolean redo()
	{
		return stepHistory(false);
	}

	private boolean stepHistory(boolean undo)
	{
		ProjectSession session = requireActiveSession(panelCoordinator.activePrinter());
		boolean done = session.<Boolean>callEdit(project -> {
			UndoHistory history = historyOf(session);
			boolean stepped = undo ? history.undo(project) : history.redo(project);
			if (stepped)
				saveQuietly(session, project);
			return stepped;
		});
		if (done)
			pushProjects();
		return done;
	}

	/** How far, in mm along X and Y, a pasted model sits from the one it was copied from. */
	static final double PASTE_OFFSET_MM = 10.0;

	/**
	 * A copied model or group, independent of any project: a leaf carries its mesh {@code content}
	 * (file bytes, in a file named with {@code extension}) and the {@code original} file they were
	 * derived from, if any, a group its {@code origin}, {@code locked} flag and {@code children}.
	 */
	private record ClipNode(String name, int extruder, ModelTransformData transform, GroupOrigin origin, boolean locked,
			String extension, byte[] content, ClipOriginal original, int originalPart, List<ClipNode> children)
	{
		ClipNode withTransform(ModelTransformData placed)
		{
			return new ClipNode(name, extruder, placed, origin, locked, extension, content, original, originalPart, children);
		}
	}

	/** A copied {@link ModelOriginal}'s file; one instance is shared by every leaf derived from that file. */
	private record ClipOriginal(String fileName, byte[] content) {}

	/** What {@link #copyModel} last copied, for {@link #pasteModel}; app-wide, so it can go to another project. */
	private volatile ClipNode clipboard;

	/**
	 * Copies the active project's top-level model or group {@code index} to the model clipboard. The
	 * project is not changed. See {@link BridgeContract#CMD_COPY_PROJECT_MODEL}.
	 *
	 * @throws NoSuchElementException   if no printer/project is active or {@code index} is not a model
	 * @throws IllegalArgumentException if the model has no stored mesh
	 */
	public void copyModel(int index)
	{
		ProjectSession session = requireActiveSession(panelCoordinator.activePrinter());
		clipboard = session.<ClipNode>call(project -> {
			IProjectModel model = topLevelModel(project, index);
			requireStored(model, "copied");
			return clipOf(model, new HashMap<>());
		});
	}

	/** @param originals the original files read so far, so siblings of one file share its bytes */
	private static ClipNode clipOf(IProjectModel node, Map<Object, ClipOriginal> originals)
	{
		if (!node.getChildren().isEmpty())
			return new ClipNode(node.getModelName(), node.getExtruder(), node.getTransform(), node.getGroupOrigin(),
					node.isLocked(), null, null, null, 0,
					node.getChildren().stream().map(child -> clipOf(child, originals)).toList());
		try (InputStream in = node.openContent())
		{
			ModelOriginal original = node.getOriginal();
			return new ClipNode(node.getModelName(), node.getExtruder(), node.getTransform(), null, false,
					meshExtension(node), in.readAllBytes(), clipOriginal(node, originals),
					original == null ? 0 : original.part(), List.of());
		}
		catch (IOException e)
		{
			throw new UncheckedIOException(e);
		}
	}

	private static ClipOriginal clipOriginal(IProjectModel leaf, Map<Object, ClipOriginal> originals)
	{
		ModelOriginal original = leaf.getOriginal();
		if (original == null)
			return null;
		Object key = original.entryPath() != null ? original.entryPath() : original.sourcePath();
		ClipOriginal known = originals.get(key);
		if (known != null)
			return known;
		try (InputStream in = leaf.openOriginal())
		{
			String entry = original.entryPath();
			String fileName = original.sourcePath() != null ? original.sourcePath().getFileName().toString()
					: entry.substring(entry.lastIndexOf('/') + 1).replaceFirst("^[0-9a-f]{8}-", "");
			ClipOriginal read = new ClipOriginal(fileName, in.readAllBytes());
			originals.put(key, read);
			return read;
		}
		catch (IOException e)
		{
			LOGGER.warn("Could not read the original file of '{}' - copying its mesh without it", leaf.getModelName(), e);
			return null;
		}
	}

	/** The mesh file extension of a stored leaf, which the archive's reader goes by. */
	private static String meshExtension(IProjectModel leaf)
	{
		String name = leaf.getSourcePath() != null ? leaf.getSourcePath().getFileName().toString() : leaf.getRbxprojEntryPath();
		int dot = name == null ? -1 : name.lastIndexOf('.');
		String extension = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
		return extension.equals("obj") || extension.equals("step") || extension.equals("stp") ? extension : "stl";
	}

	/**
	 * Pastes the model clipboard into the active project as a new top-level node, {@link #PASTE_OFFSET_MM}
	 * along X and Y from where it was copied and kept inside the build volume, and saves. One undo step.
	 * A repeated paste steps on from the last one. See {@link BridgeContract#CMD_PASTE_PROJECT_MODEL}.
	 *
	 * @return the new node's top-level index
	 * @throws NoSuchElementException if no printer is active, or it has no active project
	 * @throws IllegalStateException  if nothing was copied, the project has never been saved, or it is being sliced
	 */
	public int pasteModel()
	{
		ClipNode clip = clipboard;
		if (clip == null)
			throw new IllegalStateException("Nothing has been copied");
		Optional<RegisteredPrinter> active = panelCoordinator.activePrinter();
		double[] volume = active.map(ProjectCoordinator::buildVolume).orElse(null);
		ProjectSession session = requireActiveSession(active);
		int index = this.<Integer>recordedEdit(session, project -> {
			if (project.getProjectPath() == null)
				throw new IllegalStateException("Save the project before pasting models");

			Path directory = null;
			try
			{
				directory = Files.createTempDirectory("rbxslicer-paste");
				IProjectModel node = materialise(clip, directory, new AtomicInteger());
				ModelTransformData t = node.getTransform();
				node.applyTransform(new ModelTransformData(t.x + PASTE_OFFSET_MM, t.y + PASTE_OFFSET_MM, t.z,
						t.xScale, t.yScale, t.zScale, t.rotationTurn, t.rotationLean, t.rotationTwist));
				project.addModel(node);
				projectManager.saveProject(session); // records each leaf's archive entry, so the temp files can go

				// Bounds need the stored entries, so the volume fit follows the first save.
				ModelTransformData offset = node.getTransform();
				MeshBounds b = placedBounds(node, offset);
				double[] at = fitToVolume(b, bottomCentreX(b), bottomCentreY(b), b.minZ(), volume);
				double dx = at[0] - bottomCentreX(b), dy = at[1] - bottomCentreY(b), dz = at[2] - b.minZ();
				if (dx != 0 || dy != 0 || dz != 0)
				{
					node.applyTransform(new ModelTransformData(offset.x + dx, offset.y + dy, offset.z + dz,
							offset.xScale, offset.yScale, offset.zScale, offset.rotationTurn, offset.rotationLean,
							offset.rotationTwist));
					saveQuietly(session, project);
				}
				clipboard = clip.withTransform(node.getTransform());
				return project.getTopLevelModels().size() - 1;
			}
			catch (IOException e)
			{
				throw new UncheckedIOException(e);
			}
			finally
			{
				deleteDirectoryQuietly(directory);
			}
		});
		pushProjects();
		return index;
	}

	/** Builds a fresh, unattached node for {@code clip}; each leaf's mesh is written into {@code directory} for the factory to read. */
	private IProjectModel materialise(ClipNode clip, Path directory, AtomicInteger counter) throws IOException
	{
		if (clip.children().isEmpty())
		{
			String stem = clip.name().replaceAll("[\\\\/:*?\"<>|]", "_");
			Path file = directory.resolve(counter.incrementAndGet() + "-" + stem + "." + clip.extension());
			Files.write(file, clip.content());
			IProjectModel leaf = projectFactory.createModel(file, clip.name());
			leaf.setExtruder(clip.extruder());
			leaf.applyTransform(clip.transform());
			if (clip.original() != null)
				leaf.setOriginal(new ModelOriginal(writeOriginal(clip.original(), directory), null, null,
						clip.originalPart()));
			return leaf;
		}
		List<IProjectModel> children = new ArrayList<>(clip.children().size());
		for (ClipNode child : clip.children())
			children.add(materialise(child, directory, counter));
		IProjectModel group = projectFactory.createGroup(children, clip.transform(), clip.origin());
		group.setModelName(clip.name());
		if (clip.locked())
			group.setLocked(true);
		return group;
	}

	/** Writes a copied original under its own name, once per paste, however many leaves share it. */
	private static Path writeOriginal(ClipOriginal original, Path directory) throws IOException
	{
		Path folder = directory.resolve("original-" + System.identityHashCode(original));
		Path file = folder.resolve(original.fileName());
		if (!Files.exists(file))
		{
			Files.createDirectories(folder);
			Files.write(file, original.content());
		}
		return file;
	}

	/** The node {@code path} leads to below {@code top} — {@code top} itself for a {@code null} or empty path. */
	private static IProjectModel nodeAt(IProjectModel top, List<Integer> path)
	{
		IProjectModel node = top;
		if (path == null)
			return node;
		for (int position : path)
		{
			List<IProjectModel> children = node.getChildren();
			if (position < 0 || position >= children.size())
				throw new NoSuchElementException("Unknown part: " + path);
			node = children.get(position);
		}
		return node;
	}

	/** Removes the node at {@code path} (non-empty) below {@code top}, emptying and collapsing the groups above it. */
	private static void removeNode(List<IProjectModel> topLevel, int index, IProjectModel top, List<Integer> path)
	{
		List<IProjectModel> chain = new ArrayList<>(); // top, then each group down to the removed node's parent
		chain.add(top);
		for (int depth = 0; depth < path.size() - 1; depth++)
			chain.add(nodeAt(chain.get(depth), List.of(path.get(depth))));
		IProjectModel parent = chain.get(chain.size() - 1);
		IProjectModel removed = nodeAt(parent, List.of(path.get(path.size() - 1)));
		parent.getChildren().remove(removed);

		// Walk back up: drop a group that emptied, then collapse one left holding a single child.
		for (int level = chain.size() - 1; level >= 0; level--)
		{
			IProjectModel group = chain.get(level);
			List<IProjectModel> holder = level == 0 ? topLevel : chain.get(level - 1).getChildren();
			int at = level == 0 ? index : path.get(level - 1);
			if (group.getChildren().isEmpty())
			{
				holder.remove(at);
				continue;
			}
			if (group.getChildren().size() == 1 && collapse(group, holder, at))
				continue;
			break;
		}
	}

	/**
	 * Replaces a group of one at {@code holder[at]} by its only child, when the child can take the
	 * group's place exactly: either it has no transform of its own (it takes the group's), or the
	 * group has no rotation or scale (the group's translation is added to the child's).
	 *
	 * @return whether the group was replaced
	 */
	private static boolean collapse(IProjectModel group, List<IProjectModel> holder, int at)
	{
		IProjectModel last = group.getChildren().get(0);
		ModelTransformData own = last.getTransform();
		ModelTransformData g = group.getTransform();
		if (isIdentity(own))
			last.applyTransform(g); // the group's placement becomes the survivor's own
		else if (g.xScale == 1 && g.yScale == 1 && g.zScale == 1 && g.rotationTurn == 0 && g.rotationLean == 0 && g.rotationTwist == 0)
			last.applyTransform(new ModelTransformData(own.x + g.x, own.y + g.y, own.z + g.z, own.xScale, own.yScale, own.zScale,
					own.rotationTurn, own.rotationLean, own.rotationTwist));
		else
			return false;
		holder.set(at, last);
		return true;
	}

	private static boolean isIdentity(ModelTransformData t)
	{
		return t.x == 0 && t.y == 0 && t.z == 0 && t.xScale == 1 && t.yScale == 1 && t.zScale == 1
				&& t.rotationTurn == 0 && t.rotationLean == 0 && t.rotationTwist == 0;
	}

	/**
	 * Dissolves a user group of the active project and saves: its children take its place in its
	 * parent, in order, so later indices shift. Each child's transform absorbs the group's, so nothing
	 * moves in the world. {@code path} (when not {@code null} or empty) names a group below the
	 * top-level model at {@code index}. See {@link BridgeContract#CMD_UNGROUP_PROJECT_MODEL}.
	 *
	 * @throws NoSuchElementException   if no printer/project is active, or {@code index}/{@code path}
	 *                                  is not a model/node
	 * @throws IllegalArgumentException if the node is not a {@link GroupOrigin#USER} group, or the
	 *                                  group is scaled unevenly (a shear no child could absorb)
	 */
	public void ungroupModel(int index, List<Integer> path)
	{
		ProjectSession session = requireActiveSession(panelCoordinator.activePrinter());
		recordedRunEdit(session, project -> {
			List<IProjectModel> topLevel = project.getTopLevelModels();
			IProjectModel top = topLevelModel(project, index);
			IProjectModel group = nodeAt(top, path);
			if (group.getGroupOrigin() != GroupOrigin.USER)
				throw new IllegalArgumentException("only a group made by the user can be ungrouped");

			List<IProjectModel> holder = path == null || path.isEmpty() ? topLevel : nodeAt(top, path.subList(0, path.size() - 1)).getChildren();
			int at = path == null || path.isEmpty() ? index : path.get(path.size() - 1);
			List<IProjectModel> children = new ArrayList<>(group.getChildren());
			ModelTransformData outer = group.getTransform();
			for (IProjectModel child : children)
				child.applyTransform(composed(outer, child.getTransform()));
			holder.remove(at);
			holder.addAll(at, children);
			saveQuietly(session, project);
		});
		pushProjects();
	}

	/**
	 * Locks or unlocks a top-level user group of the active project and saves. A locked group is
	 * packed as one block by Arrange even when "pack grouped models separately" is on. Nothing
	 * moves. See {@link BridgeContract#CMD_SET_PROJECT_GROUP_LOCKED}.
	 *
	 * @throws NoSuchElementException   if no printer/project is active, or {@code index} is not a model
	 * @throws IllegalArgumentException if the model is not a {@link GroupOrigin#USER} group
	 */
	public void setGroupLocked(int index, boolean locked)
	{
		ProjectSession session = requireActiveSession(panelCoordinator.activePrinter());
		recordedRunEdit(session, project -> {
			IProjectModel group = topLevelModel(project, index);
			if (group.getGroupOrigin() != GroupOrigin.USER)
				throw new IllegalArgumentException("only a group made by the user can be locked");
			group.setLocked(locked);
			saveQuietly(session, project);
		});
		pushProjects();
	}

	/**
	 * The single placement equal to placing something by {@code inner} and then that result by
	 * {@code outer} (scale, then lean, twist, turn, then translate — {@code COORDINATES.md}). Needs
	 * {@code outer}'s scale uniform: it then commutes with rotation, so the scales multiply, the
	 * rotations multiply and {@code inner}'s translation is carried through {@code outer}.
	 *
	 * @throws IllegalArgumentException if {@code outer} scales unevenly
	 */
	private static ModelTransformData composed(ModelTransformData outer, ModelTransformData inner)
	{
		double s = outer.xScale;
		if (outer.yScale != s || outer.zScale != s)
			throw new IllegalArgumentException("a group scaled unevenly can't be ungrouped");
		double[][] rOuter = rotationMatrix(outer);
		double[] t = {
				outer.x + s * (rOuter[0][0] * inner.x + rOuter[0][1] * inner.y + rOuter[0][2] * inner.z),
				outer.y + s * (rOuter[1][0] * inner.x + rOuter[1][1] * inner.y + rOuter[1][2] * inner.z),
				outer.z + s * (rOuter[2][0] * inner.x + rOuter[2][1] * inner.y + rOuter[2][2] * inner.z) };
		double xScale = s * inner.xScale, yScale = s * inner.yScale, zScale = s * inner.zScale;
		if (outer.rotationTurn == 0 && outer.rotationLean == 0 && outer.rotationTwist == 0) // the usual case: keep the angles as they are
			return new ModelTransformData(t[0], t[1], t[2], xScale, yScale, zScale, inner.rotationTurn, inner.rotationLean, inner.rotationTwist);

		double[][] a = rOuter, b = rotationMatrix(inner), m = new double[3][3];
		for (int row = 0; row < 3; row++)
			for (int col = 0; col < 3; col++)
				for (int k = 0; k < 3; k++)
					m[row][col] += a[row][k] * b[k][col];
		double twist = Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, -m[2][0]))));
		double turn, lean;
		if (Math.abs(m[2][0]) > 1 - 1e-9) // twist at ±90°: turn and lean are one rotation, so put it all in turn
		{
			lean = 0;
			turn = Math.toDegrees(Math.atan2(-m[0][1], m[1][1]));
		}
		else
		{
			turn = Math.toDegrees(Math.atan2(m[1][0], m[0][0]));
			lean = Math.toDegrees(Math.atan2(m[2][1], m[2][2]));
		}
		return new ModelTransformData(t[0], t[1], t[2], xScale, yScale, zScale, turn, lean, twist);
	}

	/** The rotation of {@code t} as a matrix: {@code Rz(turn) · Ry(twist) · Rx(lean)}, which is the order {@code MeshTransform} applies them in. */
	private static double[][] rotationMatrix(ModelTransformData t)
	{
		double turn = Math.toRadians(t.rotationTurn), twist = Math.toRadians(t.rotationTwist), lean = Math.toRadians(t.rotationLean);
		double cz = Math.cos(turn), sz = Math.sin(turn), cy = Math.cos(twist), sy = Math.sin(twist), cx = Math.cos(lean), sx = Math.sin(lean);
		return new double[][] {
				{ cz * cy, cz * sy * sx - sz * cx, cz * sy * cx + sz * sx },
				{ sz * cy, sz * sy * sx + cz * cx, sz * sy * cx - cz * sx },
				{ -sy, cy * sx, cy * cx } };
	}

	/**
	 * Uniformly rescales a top-level model of the active project and saves. The world-space
	 * bottom-centre of the placed model (centre x/y, min z) stays where it was, so a model resting
	 * on the bed keeps resting on it — unless the larger model would then poke out of the build
	 * volume, in which case it is shifted back inside (see {@link #fitToVolume}).
	 * See {@link BridgeContract#CMD_SET_PROJECT_MODEL_SCALE}.
	 *
	 * @throws NoSuchElementException   if no printer/project is active or {@code index} is not a model
	 * @throws IllegalArgumentException if {@code scale} is outside 0.1–10, or the model has no mesh to anchor on
	 */
	public void setModelScale(int index, double scale)
	{
		if (!(scale >= MIN_MODEL_SCALE && scale <= MAX_MODEL_SCALE))
			throw new IllegalArgumentException("scale must be between " + MIN_MODEL_SCALE + " and " + MAX_MODEL_SCALE);
		Optional<RegisteredPrinter> active = panelCoordinator.activePrinter();
		double[] volume = active.map(ProjectCoordinator::buildVolume).orElse(null);
		ProjectSession session = requireActiveSession(active);
		recordedRunEdit(session, project -> {
			IProjectModel model = topLevelModel(project, index);
			requireStored(model, "scaled");

			ModelTransformData old = model.getTransform();
			ModelTransformData scaled = new ModelTransformData(old.x, old.y, old.z, scale, scale, scale,
					old.rotationTurn, old.rotationLean, old.rotationTwist);
			MeshBounds before = placedBounds(model, old);
			MeshBounds after = placedBounds(model, scaled);
			double[] at = fitToVolume(after, bottomCentreX(before), bottomCentreY(before), before.minZ(), volume);
			model.applyTransform(new ModelTransformData(
					old.x + at[0] - bottomCentreX(after),
					old.y + at[1] - bottomCentreY(after),
					old.z + at[2] - after.minZ(),
					scale, scale, scale, old.rotationTurn, old.rotationLean, old.rotationTwist));
			saveQuietly(session, project);
		});
		pushProjects();
	}

	/**
	 * Places and orients a top-level model of the active project and saves. The model keeps its
	 * scale; its world bounding-box bottom-centre (centre x, centre y, min z) lands on
	 * {@code (x, y, z)}, moved the least needed to keep the whole box inside the printer's build
	 * volume (see {@link #fitToVolume}). See {@link BridgeContract#CMD_SET_PROJECT_MODEL_PLACEMENT}.
	 *
	 * @throws NoSuchElementException   if no printer/project is active or {@code index} is not a model
	 * @throws IllegalArgumentException if a value is not finite, {@code z < 0}, an angle is outside
	 *                                  -180–180, or the model has no mesh to anchor on
	 */
	public void setModelPlacement(int index, double x, double y, double z, double turn, double lean, double twist)
	{
		for (double v : new double[] { x, y, z, turn, lean, twist })
			if (!Double.isFinite(v))
				throw new IllegalArgumentException("placement values must be finite");
		if (z < 0)
			throw new IllegalArgumentException("z must not be below the bed");
		for (double angle : new double[] { turn, lean, twist })
			if (angle < -180 || angle > 180)
				throw new IllegalArgumentException("angles must be between -180 and 180");
		Optional<RegisteredPrinter> active = panelCoordinator.activePrinter();
		double[] volume = active.map(ProjectCoordinator::buildVolume).orElse(null);
		ProjectSession session = requireActiveSession(active);
		recordedRunEdit(session, project -> {
			IProjectModel model = topLevelModel(project, index);
			requireStored(model, "placed");

			ModelTransformData old = model.getTransform();
			ModelTransformData turned = new ModelTransformData(old.x, old.y, old.z, old.xScale, old.yScale, old.zScale,
					turn, lean, twist);
			MeshBounds b = placedBounds(model, turned);
			double[] at = fitToVolume(b, x, y, z, volume);
			model.applyTransform(new ModelTransformData(
					old.x + at[0] - bottomCentreX(b),
					old.y + at[1] - bottomCentreY(b),
					old.z + at[2] - b.minZ(),
					old.xScale, old.yScale, old.zScale, turn, lean, twist));
			saveQuietly(session, project);
		});
		pushProjects();
	}

	/**
	 * Gathers top-level models of the active project into one new group and saves. The group
	 * ({@link GroupOrigin#USER}) takes the lowest of the members' indices; the other members leave the
	 * top level, so later indices shift. A member that is itself a group goes in whole. The group's
	 * placement is a pure translation to the bottom-centre of the members' union box, with each
	 * member's own transform reduced by it, so nothing moves in the world.
	 * See {@link BridgeContract#CMD_GROUP_PROJECT_MODELS}.
	 *
	 * @return the new group's top-level index
	 * @throws NoSuchElementException   if no printer/project is active, or an index is not a model
	 * @throws IllegalArgumentException if fewer than two distinct indices are given, {@code name} is
	 *                                  blank, or a member has no stored mesh
	 */
	public int groupModels(List<Integer> indices, String name)
	{
		if (indices == null || indices.size() < 2 || indices.stream().distinct().count() != indices.size())
			throw new IllegalArgumentException("grouping needs at least two distinct models");
		if (name == null || name.isBlank())
			throw new IllegalArgumentException("a group needs a name");
		ProjectSession session = requireActiveSession(panelCoordinator.activePrinter());
		int at = this.<Integer>recordedEdit(session, project -> {
			List<IProjectModel> topLevel = project.getTopLevelModels();
			List<Integer> sorted = indices.stream().sorted().toList();
			List<IProjectModel> members = new ArrayList<>();
			List<MeshBounds> boxes = new ArrayList<>();
			for (int index : sorted)
			{
				IProjectModel member = topLevelModel(project, index);
				requireStored(member, "grouped");
				members.add(member);
				boxes.add(placedBounds(member, member.getTransform()));
			}
			float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
			float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
			for (MeshBounds b : boxes)
			{
				minX = Math.min(minX, b.minX());
				minY = Math.min(minY, b.minY());
				minZ = Math.min(minZ, b.minZ());
				maxX = Math.max(maxX, b.maxX());
				maxY = Math.max(maxY, b.maxY());
			}
			double cx = (minX + maxX) / 2.0, cy = (minY + maxY) / 2.0;
			for (IProjectModel member : members)
			{
				ModelTransformData t = member.getTransform();
				member.applyTransform(new ModelTransformData(t.x - cx, t.y - cy, t.z - minZ, t.xScale, t.yScale, t.zScale,
						t.rotationTurn, t.rotationLean, t.rotationTwist));
			}
			IProjectModel group = projectFactory.createGroup(members, new ModelTransformData(cx, cy, minZ, 1, 1, 1, 0, 0, 0), GroupOrigin.USER);
			group.setModelName(name.trim());
			int first = sorted.get(0);
			for (int i = sorted.size() - 1; i >= 0; i--)
				topLevel.remove((int) sorted.get(i));
			topLevel.add(first, group);
			saveQuietly(session, project);
			return first;
		});
		pushProjects();
		return at;
	}

	/** What {@link #arrange()} did: how many top-level things it placed, and the names of those that fit nowhere and were left where they were. */
	public record ArrangeOutcome(int placed, List<String> unplaced)
	{
	}

	/**
	 * Packs the active project's models onto the build volume without overlap, as the arrange
	 * preferences ({@link ArrangePreferences}) say, and saves. See {@link BridgeContract#CMD_ARRANGE_PROJECT}.
	 *
	 * <p>Each top-level model or group is one element and moves as a block — a group split from one
	 * imported model must never come apart. The one exception is a group made from several models
	 * ({@link GroupOrigin#USER}), unless locked, while "regroup" is on: its members are packed one by one and stay
	 * in their group. Only X, Y and the turn about the vertical change; height, lean, twist and
	 * scale are untouched, so a model keeps resting where it rested. An element that fits nowhere
	 * (too big for the volume in any allowed turn) is left as it was and reported; the rest are
	 * still arranged.
	 *
	 * @throws NoSuchElementException   if no printer/project is active
	 * @throws IllegalStateException    if the printer's build volume isn't known, or the project is being sliced
	 * @throws IllegalArgumentException if a model has no stored mesh to pack
	 */
	public ArrangeOutcome arrange()
	{
		Optional<RegisteredPrinter> active = panelCoordinator.activePrinter();
		ProjectSession session = requireActiveSession(active);
		double[] volume = buildVolume(active.get());
		if (volume == null)
			throw new IllegalStateException("No build volume is known for this printer");
		ArrangeOptions options = arrangePreferences.options();
		boolean regroup = arrangePreferences.isRegroupUserGroups();
		ArrangeOutcome outcome = recordedEdit(session, project -> arrangeProject(session, project, volume, options, regroup),
				result -> result.placed() > 0);
		pushProjects();
		return outcome;
	}

	/** One thing {@link #arrangeProject} moves: a top-level node (leaf or group) as a block, or a member of a {@code group}. */
	private record Slot(String name, IProjectModel node, IProjectModel group)
	{
	}

	private ArrangeOutcome arrangeProject(ProjectSession session, IProject project, double[] volume,
			ArrangeOptions options, boolean regroup)
	{
		List<IProjectModel> top = project.getTopLevelModels();
		List<ArrangeItem> items = new ArrayList<>();
		Map<String, Slot> slots = new LinkedHashMap<>();
		for (int i = 0; i < top.size(); i++)
		{
			IProjectModel node = top.get(i);
			requireStored(node, "arranged");
			if (regroup && node.getGroupOrigin() == GroupOrigin.USER && !node.isLocked())
			{
				ModelTransformData g = node.getTransform();
				// A flat spin of a member is just a bigger turn of its own only if the group's own
				// rotation about Z commutes with it: no lean or twist, and a uniform XY scale.
				boolean turnable = g.rotationLean == 0 && g.rotationTwist == 0 && g.xScale == g.yScale;
				List<IProjectModel> members = node.getChildren();
				for (int c = 0; c < members.size(); c++)
				{
					IProjectModel member = members.get(c);
					String id = i + "." + c;
					items.add(ArrangeItem.of(id, turnable, inSpaceOf(g, placedMeshes(member, member.getTransform()))));
					slots.put(id, new Slot(member.getModelName(), member, node));
				}
				continue;
			}
			String id = String.valueOf(i);
			items.add(ArrangeItem.of(id, true, placedMeshes(node, node.getTransform())));
			slots.put(id, new Slot(node.getModelName(), node, null));
		}
		if (items.isEmpty())
			return new ArrangeOutcome(0, List.of());

		ArrangeResult result = BedArranger.arrange(items, volume[0], volume[1], options);
		List<String> unplaced = new ArrayList<>();
		int placed = 0;
		for (ArrangeResult.Placement p : result.placements())
		{
			Slot slot = slots.get(p.id());
			if (!p.placed())
			{
				unplaced.add(slot.name());
				continue;
			}
			if (slot.group() == null)
				turnAndCentre(slot.node(), p.rotationDeltaDeg(), p.centreX(), p.centreY());
			else
				turnAndCentreMember(slot.node(), slot.group().getTransform(), p.rotationDeltaDeg(), p.centreX(), p.centreY());
			placed++;
		}
		if (placed > 0)
			saveQuietly(session, project);
		return new ArrangeOutcome(placed, List.copyOf(unplaced));
	}

	/**
	 * Every leaf mesh under {@code node}, already carrying its placement when {@code node} sits at
	 * {@code nodeTransform} — a leaf's own, or each child's meshes under the child's own transform and
	 * then {@code nodeTransform}, at any depth (the composition order {@link #placedBounds} and
	 * slicing use).
	 */
	private static List<TriangleMesh> placedMeshes(IProjectModel node, ModelTransformData nodeTransform)
	{
		if (node.getChildren().isEmpty())
			return List.of(MeshTransform.apply(readLeafMesh(node), nodeTransform));
		List<TriangleMesh> meshes = new ArrayList<>();
		for (IProjectModel child : node.getChildren())
			meshes.addAll(inSpaceOf(nodeTransform, placedMeshes(child, child.getTransform())));
		return meshes;
	}

	/** {@code meshes} carried through {@code transform} (the placement of the group they sit in). */
	private static List<TriangleMesh> inSpaceOf(ModelTransformData transform, List<TriangleMesh> meshes)
	{
		return meshes.stream().map(m -> MeshTransform.apply(m, transform)).toList();
	}

	/**
	 * Turns a top-level node {@code turnDelta} degrees about the vertical (counter-clockwise from
	 * above) and moves the centre of its world bounding box to {@code (centreX, centreY)}. Height and
	 * everything else about its transform are kept — a flat spin leaves the lowest point where it was.
	 */
	private static void turnAndCentre(IProjectModel node, double turnDelta, double centreX, double centreY)
	{
		ModelTransformData old = node.getTransform();
		double turn = turnedBy(old.rotationTurn, turnDelta);
		ModelTransformData turned = new ModelTransformData(old.x, old.y, old.z, old.xScale, old.yScale, old.zScale,
				turn, old.rotationLean, old.rotationTwist);
		MeshBounds b = placedBounds(node, turned);
		node.applyTransform(new ModelTransformData(
				old.x + centreX - bottomCentreX(b),
				old.y + centreY - bottomCentreY(b),
				old.z,
				old.xScale, old.yScale, old.zScale, turn, old.rotationLean, old.rotationTwist));
	}

	/**
	 * As {@link #turnAndCentre}, for a {@code member} leaf of a group placed at {@code groupTransform}:
	 * the world move is carried back into the group's own space (undoing the group's rotation and
	 * scale), so the group itself is never touched and the member stays in it.
	 */
	private static void turnAndCentreMember(IProjectModel member, ModelTransformData groupTransform, double turnDelta,
			double centreX, double centreY)
	{
		ModelTransformData old = member.getTransform();
		double turn = turnedBy(old.rotationTurn, turnDelta);
		ModelTransformData turned = new ModelTransformData(old.x, old.y, old.z, old.xScale, old.yScale, old.zScale,
				turn, old.rotationLean, old.rotationTwist);
		MeshBounds b = boundsOf(inSpaceOf(groupTransform, placedMeshes(member, turned)));
		double[] local = undoLinear(groupTransform, centreX - bottomCentreX(b), centreY - bottomCentreY(b), 0);
		member.applyTransform(new ModelTransformData(old.x + local[0], old.y + local[1], old.z + local[2],
				old.xScale, old.yScale, old.zScale, turn, old.rotationLean, old.rotationTwist));
	}

	/** {@code turn + delta} wrapped into -180…180; {@code turn} itself when {@code delta} is 0, so an untouched angle keeps its stored value. */
	private static double turnedBy(double turn, double delta)
	{
		if (delta == 0)
			return turn;
		double wrapped = ((turn + delta + 180) % 360 + 360) % 360 - 180;
		return wrapped;
	}

	/**
	 * The vector that {@code transform}'s rotation and scale (not its translation) would carry to
	 * {@code (x, y, z)}: {@code L⁻¹·v} for {@code L = turn·twist·lean·scale} — each rotation undone in
	 * the reverse of {@code rbxslicer/COORDINATES.md}'s composition order, then the scale.
	 */
	private static double[] undoLinear(ModelTransformData t, double x, double y, double z)
	{
		double c = Math.cos(Math.toRadians(-t.rotationTurn)), s = Math.sin(Math.toRadians(-t.rotationTurn));
		double x1 = x * c - y * s, y1 = x * s + y * c, z1 = z;
		c = Math.cos(Math.toRadians(-t.rotationTwist));
		s = Math.sin(Math.toRadians(-t.rotationTwist));
		double x2 = z1 * s + x1 * c, z2 = z1 * c - x1 * s;
		c = Math.cos(Math.toRadians(-t.rotationLean));
		s = Math.sin(Math.toRadians(-t.rotationLean));
		double y3 = y1 * c - z2 * s, z3 = y1 * s + z2 * c;
		return new double[] { x2 / t.xScale, y3 / t.yScale, z3 / t.zScale };
	}

	/** The arrange preferences as the wire carries them. See {@link BridgeContract#CMD_GET_ARRANGE_PREFERENCES}. */
	public ObjectNode arrangePreferencesJson()
	{
		ObjectNode node = MAPPER.createObjectNode();
		node.put("spacingMm", arrangePreferences.getSpacingMm());
		node.put("rotation", ArrangePreferences.rotationToken(arrangePreferences.getRotation()));
		node.put("anchor", ArrangePreferences.anchorToken(arrangePreferences.getAnchor()));
		node.put("regroupUserGroups", arrangePreferences.isRegroupUserGroups());
		return node;
	}

	/**
	 * Changes arrange preferences; a {@code null} argument leaves that one alone. Every value is
	 * checked before any is written. See {@link BridgeContract#CMD_SET_ARRANGE_PREFERENCE}.
	 *
	 * @throws IllegalArgumentException if a value is out of range or not a known token
	 */
	public ObjectNode setArrangePreferences(Double spacingMm, String rotation, String anchor, Boolean regroupUserGroups)
	{
		if (spacingMm != null)
			ArrangePreferences.requireSpacing(spacingMm);
		if (rotation != null)
			ArrangePreferences.rotationFromToken(rotation);
		if (anchor != null)
			ArrangePreferences.anchorFromToken(anchor);
		if (spacingMm != null)
			arrangePreferences.setSpacingMm(spacingMm);
		if (rotation != null)
			arrangePreferences.setRotation(ArrangePreferences.rotationFromToken(rotation));
		if (anchor != null)
			arrangePreferences.setAnchor(ArrangePreferences.anchorFromToken(anchor));
		if (regroupUserGroups != null)
			arrangePreferences.setRegroupUserGroups(regroupUserGroups);
		return arrangePreferencesJson();
	}

	/**
	 * Throws unless {@code model} is something with a mesh to anchor on: a leaf stored in the
	 * archive, or a group (at any depth) whose leaves all are.
	 */
	private static void requireStored(IProjectModel model, String action)
	{
		for (IProjectModel leaf : model.getLeafModels())
			if (leaf.getRbxprojEntryPath() == null)
				throw new IllegalArgumentException("Model '" + model.getModelName() + "' cannot be " + action);
	}

	/**
	 * The world bounds {@code node} would have if placed with {@code nodeTransform} — the union of
	 * every leaf's mesh under its own transform and then each group's up to {@code nodeTransform},
	 * the same composition order slicing uses ({@code CuraSettingsAssembler#collectMeshes}). Callers
	 * pass {@link #requireStored}-checked nodes.
	 */
	private static MeshBounds placedBounds(IProjectModel node, ModelTransformData nodeTransform)
	{
		return boundsOf(placedMeshes(node, nodeTransform));
	}

	/** The box around every vertex of {@code meshes}, which must not be empty. */
	private static MeshBounds boundsOf(List<TriangleMesh> meshes)
	{
		float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
		float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
		for (TriangleMesh mesh : meshes)
		{
			MeshBounds b = MeshBounds.of(mesh.vertices());
			minX = Math.min(minX, b.minX());
			minY = Math.min(minY, b.minY());
			minZ = Math.min(minZ, b.minZ());
			maxX = Math.max(maxX, b.maxX());
			maxY = Math.max(maxY, b.maxY());
			maxZ = Math.max(maxZ, b.maxZ());
		}
		return new MeshBounds(minX, minY, minZ, maxX, maxY, maxZ);
	}

	/** A leaf's untransformed mesh, read from its stored archive entry. */
	private static TriangleMesh readLeafMesh(IProjectModel leaf)
	{
		try (InputStream in = leaf.openContent())
		{
			return readMesh(leaf.getModelName(), leaf.getRbxprojEntryPath(), in);
		}
		catch (IOException e)
		{
			throw new UncheckedIOException(e);
		}
	}

	/**
	 * The volume the active printer's models may occupy {@code {width, depth, height}} in mm — the
	 * print volume less the fitted head's Z reduction, see {@link PrinterJson#buildVolume} — or
	 * {@code null} when it isn't known.
	 */
	private static double[] buildVolume(RegisteredPrinter printer)
	{
		return PrinterJson.buildVolume(printer);
	}

	/**
	 * The bottom-centre {@code (x, y, z)} moved the least needed to keep {@code box} (the model's
	 * world bounds, wherever they currently sit) inside {@code [0,w] × [0,d] × [0,h]}. {@code x}/{@code y}
	 * are the box centre and {@code z} its floor. An axis the model is longer than the volume can't
	 * be fitted, so it is locked centred ({@code x}/{@code y}) or on the bed ({@code z}). The input is
	 * returned unchanged when {@code volume} is {@code null}. Mirrors {@code fitToVolume} in the UI's
	 * {@code transform-handles.js}.
	 */
	static double[] fitToVolume(MeshBounds box, double x, double y, double z, double[] volume)
	{
		if (volume == null)
			return new double[] { x, y, z };
		return new double[] {
				fitAxis(x, box.maxX() - box.minX(), volume[0], true),
				fitAxis(y, box.maxY() - box.minY(), volume[1], true),
				fitAxis(z, box.maxZ() - box.minZ(), volume[2], false) };
	}

	private static double fitAxis(double v, double size, double limit, boolean centred)
	{
		if (size > limit)
			return centred ? limit / 2.0 : 0.0;
		double lo = centred ? size / 2.0 : 0.0;
		double hi = centred ? limit - size / 2.0 : limit - size;
		return Math.min(Math.max(v, lo), hi);
	}

	private static double bottomCentreX(MeshBounds b)
	{
		return (b.minX() + b.maxX()) / 2.0;
	}

	private static double bottomCentreY(MeshBounds b)
	{
		return (b.minY() + b.maxY()) / 2.0;
	}

	/** Saves in place if the project has a path; an {@link IOException} becomes unchecked for the session task it runs in. */
	private void saveQuietly(ProjectSession session, IProject project)
	{
		try
		{
			saveIfPersisted(session, project);
		}
		catch (IOException e)
		{
			throw new UncheckedIOException(e);
		}
	}

	/** What the session thread settles before a slice is handed to the pool. */
	private record PreparedSlice(Path path, PrintContext context, String projectName, String printerName,
			String printerId)
	{
	}

	/** A project and the printer it belongs to. */
	private record Target(ProjectSession session, RegisteredPrinter printer)
	{
	}

	/** As {@link #slice(String)}, for the active printer's active project. */
	public CompletableFuture<SliceOutcome> slice()
	{
		return slice(null);
	}

	/**
	 * Slices one open project in the background. See {@link BridgeContract#CMD_SLICE_PROJECT}. The
	 * returned future completes with the workflow's outcome (a failed slice is an outcome, not an
	 * exception); precondition failures complete it exceptionally with the exception types below.
	 *
	 * <p>Projects slice independently: each has its own running flag, cancel flag and progress, and
	 * the slices share only the bounded {@link #slicePool}. The project's own thread does just the
	 * preparation (validate, save, snapshot the printer) — the slice itself runs on a pool thread
	 * against a fresh copy of the saved project, so the project's thread stays free for reads and the
	 * live {@link IProject} is never touched by the workflow. While it runs the project refuses
	 * edits ({@link ProjectSession#runEdit}).
	 *
	 * @param projectId a project's {@code ProjectSummary#getId()}, or {@code null} for the active
	 *        printer's active project
	 * @throws NoSuchElementException (synchronously, or via the future) if no such project, or no
	 *         printer is active when {@code projectId} is {@code null}
	 * @throws IllegalStateException  (synchronously, or via the future) if a slice of this project is
	 *         already running, the project was never saved or has no models, or the printer has no
	 *         resolved head/definition
	 */
	public CompletableFuture<SliceOutcome> slice(String projectId)
	{
		Target target = targetOf(projectId);
		ProjectSession session = target.session();
		if (!session.beginSlice())
			throw new IllegalStateException("A slice is already running for this project");
		sliceProgress.put(session.getId(), progressJson(SlicePhase.PREPARE, 0));
		pushSlices();

		CompletableFuture<SliceOutcome> result = new CompletableFuture<>();
		CompletableFuture<PreparedSlice> prepared;
		try
		{
			prepared = session.submit(project -> prepareSlice(session, target.printer(), project));
		}
		catch (RuntimeException e)
		{
			finishSlice(session);
			throw e;
		}
		prepared.whenComplete((slice, failure) -> {
			if (failure != null)
			{
				finishSlice(session);
				result.completeExceptionally(failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure);
				return;
			}
			try
			{
				slicePool.execute(() -> runSlice(session, slice, result));
			}
			catch (RejectedExecutionException e)
			{
				finishSlice(session);
				result.completeExceptionally(new IllegalStateException("Shutting down", e));
			}
		});
		return result;
	}

	/** Must run on {@code session}'s thread: checks the slice can go ahead and flushes the project to disk. */
	private PreparedSlice prepareSlice(ProjectSession session, RegisteredPrinter printer, IProject project)
	{
		if (project.getProjectPath() == null)
			throw new IllegalStateException("Save the project before slicing");
		if (project.getTopLevelModels().isEmpty())
			throw new IllegalStateException("Add a model before slicing");

		PrintContext context = PrintContext.fromRegisteredPrinter(printer, materialLibrary,
				printingPreferences.isSafetyFeaturesEnabled());
		saveQuietly(session, project);
		return new PreparedSlice(project.getProjectPath(), context, session.getSummary().getProjectName(),
				PrinterJson.displayName(printer), printer.getIdentity());
	}

	/** Runs on a {@link #slicePool} thread. */
	private void runSlice(ProjectSession session, PreparedSlice prepared, CompletableFuture<SliceOutcome> result)
	{
		SliceOutcome outcome = null;
		Throwable failure = null;
		Path workDir = null;
		try
		{
			// The workflow rewrites the archive and records entry paths on the project it is given, so it
			// gets its own copy of what was just saved, not the live graph the project's thread owns.
			IProject copy = projectReader.read(prepared.path());
			if (copy == null)
				throw new IllegalStateException("Could not reload the project to slice it: " + prepared.path());
			workDir = Files.createTempDirectory("rbxslicer-slice");
			int[] lastPercent = { -1 };
			outcome = sliceWorkflow.run(new SliceJob(copy, prepared.path(), prepared.context(), workDir, false),
					session::isSliceCancelled,
					fraction -> {
						int percent = (int) Math.round(fraction * 100);
						if (percent == lastPercent[0])
							return;
						lastPercent[0] = percent;
						pushSliceProgress(session, fraction);
					});
		}
		catch (Throwable t)
		{
			failure = t;
		}
		finally
		{
			if (workDir != null)
				deleteQuietly(workDir);
			finishSlice(session);
		}
		notifySliceEnd(session, prepared, outcome, failure);
		// Complete last: a caller woken by the future sees the slice already idle (and may start another).
		if (failure != null)
			result.completeExceptionally(failure);
		else
			result.complete(outcome);
	}

	/** Tells the user how a slice ended: finished or failed. A cancelled or already-up-to-date slice says nothing. */
	private void notifySliceEnd(ProjectSession session, PreparedSlice prepared, SliceOutcome outcome, Throwable failure)
	{
		String project = prepared.projectName() == null || prepared.projectName().isBlank()
				? "Project" : prepared.projectName();
		try
		{
			if (failure != null || (outcome != null && outcome.status() == SliceStatus.FAILED))
			{
				String reason = failure != null ? failure.getMessage() : outcome.message();
				notifications.post(Event.SLICE_FAILED, "danger", null, "Slice failed",
						project + (reason == null || reason.isBlank() ? "" : " — " + reason),
						prepared.printerName(), prepared.printerId(), session.getId());
			}
			else if (outcome != null && outcome.status() == SliceStatus.SUCCEEDED)
				notifications.post(Event.SLICE_FINISHED, "success", null, "Slice finished",
						project + " is ready to preview.", prepared.printerName(), prepared.printerId(),
						session.getId());
		}
		catch (RuntimeException e)
		{
			LOGGER.warn("Could not post the slice notification", e);
		}
	}

	/** Marks {@code session}'s slice over and pushes the project's new state; never throws. */
	private void finishSlice(ProjectSession session)
	{
		session.endSlice();
		sliceProgress.remove(session.getId());
		try
		{
			push(reconcileAndBuildPatch(panelCoordinator.activePrinter()));
		}
		catch (RuntimeException e)
		{
			LOGGER.warn("Could not push project state after a slice", e);
		}
	}

	private void pushSliceProgress(ProjectSession session, double fraction)
	{
		SlicePhase phase = fraction < 0.10 ? SlicePhase.PREPARE
				: fraction < 0.60 ? SlicePhase.SLICE
				: fraction < 0.95 ? SlicePhase.POSTPROCESS
				: SlicePhase.WRITE;
		sliceProgress.put(session.getId(), progressJson(phase, fraction));
		pushSlices();
	}

	private static ObjectNode progressJson(SlicePhase phase, double fraction)
	{
		ObjectNode progress = MAPPER.createObjectNode();
		progress.put("phase", phase.name());
		progress.put("progress", fraction);
		return progress;
	}

	/** Every running slice as {@code {<project id>: {phase, progress}}}, {@code {}} when idle — the push's {@code slices} field. */
	public ObjectNode slicesJson()
	{
		ObjectNode slices = MAPPER.createObjectNode();
		sliceProgress.forEach((id, progress) -> slices.set(id, progress));
		return slices;
	}

	/** Always the full map, so a consumer needs no patch-merge rule to learn a slice ended. */
	private void pushSlices()
	{
		ObjectNode patch = MAPPER.createObjectNode();
		patch.set("slices", slicesJson());
		push(patch.toString());
	}

	/**
	 * Whether the active project has a cached slice and whether it is out of date: {@code null}
	 * (JSON) when there is none, else {@code {slicedAt, stale}}. See
	 * {@link BridgeContract#CMD_GET_SLICE_PREVIEW}.
	 */
	public JsonNode sliceStatusJson()
	{
		Optional<RegisteredPrinter> active = panelCoordinator.activePrinter();
		return readActive(active, project -> sliceStatusJsonFor(active, project));
	}

	/** The active project's {@code projectUndo} — see {@link #projectUndoJson}. */
	public ObjectNode projectUndoJson()
	{
		Optional<RegisteredPrinter> active = panelCoordinator.activePrinter();
		return readActive(active, project -> projectUndoJson(active, project));
	}

	/** Must run on the project's thread. */
	private JsonNode sliceStatusJsonFor(Optional<RegisteredPrinter> active, IProject project)
	{
		if (project == null || project.getProjectPath() == null)
			return MAPPER.nullNode();
		Optional<GcodeSettingsData> cached = projectReader.readGcodeSettings(project.getProjectPath());
		if (cached.isEmpty())
			return MAPPER.nullNode();

		boolean stale;
		try
		{
			PrintContext context = PrintContext.fromRegisteredPrinter(active.get(), materialLibrary,
					printingPreferences.isSafetyFeaturesEnabled());
			stale = sliceWorkflow.isStale(project, project.getProjectPath(), context);
		}
		catch (IllegalStateException e)
		{
			// no head or definition to judge against right now — the cache can't be vouched for
			stale = true;
		}
		ObjectNode status = MAPPER.createObjectNode();
		status.put("slicedAt", cached.get().slicedAt());
		status.put("stale", stale);
		return status;
	}

	/** As {@link #slicePreviewJson(String)}, for the active project. */
	public ObjectNode slicePreviewJson()
	{
		return slicePreviewJson(null);
	}

	/**
	 * A project's cached slice as the Preview screen's summary — see {@link SlicePreviewJson}.
	 * Parses the gcode once per slice; the binary buffers are then served from the same parse by
	 * {@link #readSlicePreviewBuffer}.
	 *
	 * @param projectId a project's {@code ProjectSummary#getId()}, or {@code null} for the active project
	 * @throws NoSuchElementException if there is no such project, it has not been saved, or it has no cached slice
	 */
	public ObjectNode slicePreviewJson(String projectId)
	{
		ProjectSession session = requireSession(projectId);
		return session.call(project -> {
			CachedPreview cached = previewFor(session, project);
			return SlicePreviewJson.of(cached.toolpath(), cached.materials(), cached.slicedAt());
		});
	}

	/** As {@link #readSlicePreviewBuffer(String, String)}, for the active project. */
	public byte[] readSlicePreviewBuffer(String name)
	{
		return readSlicePreviewBuffer(name, null);
	}

	/**
	 * One of {@link SlicePreviewResourceHandler#EXTRUSIONS}/{@link SlicePreviewResourceHandler#TRAVELS}/
	 * {@link SlicePreviewResourceHandler#TIMELINE} as packed little-endian float32, or {@code null} if
	 * the project has no cached slice.
	 */
	public byte[] readSlicePreviewBuffer(String name, String projectId)
	{
		ProjectSession session;
		try
		{
			session = requireSession(projectId);
		}
		catch (NoSuchElementException e)
		{
			return null;
		}
		return session.call(project -> {
			CachedPreview cached;
			try
			{
				cached = previewFor(session, project);
			}
			catch (NoSuchElementException e)
			{
				return null;
			}
			float[] buffer = switch (name)
			{
				case SlicePreviewResourceHandler.EXTRUSIONS -> cached.toolpath().extrusions();
				case SlicePreviewResourceHandler.TIMELINE -> cached.toolpath().timeline();
				default -> cached.toolpath().travels();
			};
			return MeshBuffer.toLittleEndianFloat32(buffer);
		});
	}

	/** The parsed cached slice of {@code project}, re-parsed only when it was re-sliced. Must run on the project's thread. */
	private CachedPreview previewFor(ProjectSession session, IProject project)
	{
		if (project.getProjectPath() == null)
			throw new NoSuchElementException("No saved active project");
		Path path = project.getProjectPath();
		GcodeSettingsData settings = projectReader.readGcodeSettings(path)
				.orElseThrow(() -> new NoSuchElementException("This project has not been sliced"));

		CachedPreview cached = previews.get(session.getId());
		if (cached != null && cached.path().equals(path) && cached.slicedAt().equals(settings.slicedAt()))
			return cached;

		Path gcode = projectReader.readGcode(path)
				.orElseThrow(() -> new NoSuchElementException("This project has not been sliced"));
		try (BufferedReader reader = Files.newBufferedReader(gcode))
		{
			GcodeToolpath toolpath = GcodeToolpath.parse(reader);
			List<GcodeMaterialRecord> materials = settings.materials() == null ? List.of() : settings.materials();
			cached = new CachedPreview(path, settings.slicedAt(), toolpath, materials);
		}
		catch (IOException e)
		{
			throw new UncheckedIOException(e);
		}
		finally
		{
			try
			{
				Files.deleteIfExists(gcode);
			}
			catch (IOException e)
			{
				LOGGER.warn("Could not delete extracted gcode {}", gcode, e);
			}
		}
		previews.put(session.getId(), cached);
		return cached;
	}

	/**
	 * A project's cached slice, extracted and ready to hand to its printer.
	 *
	 * @param printer        the printer the project belongs to (not necessarily the active one)
	 * @param projectName    the project's display name
	 * @param gcode          a temporary copy of the post-processed gcode — the caller deletes it
	 * @param jobId          the 16-character job id the post-processor stamped into the slice
	 * @param statisticsJson the slice's statistics as legacy's {@code PrintJobStatistics} JSON, for a Root
	 * @param numberOfLines  the printed-line count the printer's line number counts against
	 * @param fileLines      how many lines {@code gcode} has, for transfer progress
	 * @param toolpath       the slice parsed for display, kept so a print can follow itself on it
	 * @param materials      the slice's materials, positional by extruder
	 * @param slicedAt       when the slice was made
	 */
	record PrintableSlice(RegisteredPrinter printer, String projectName, Path gcode, String jobId,
			String statisticsJson, int numberOfLines, int fileLines, GcodeToolpath toolpath,
			List<GcodeMaterialRecord> materials, String slicedAt)
	{
	}

	/**
	 * Extracts a project's cached slice for printing. Refuses a slice that is out of date — the same
	 * comparison the Preview banner makes ({@link SliceWorkflow#isStale}), which also covers a head or
	 * reel swapped since — rather than sending gcode made for different hardware.
	 *
	 * @param projectId a project's {@code ProjectSummary#getId()}, or {@code null} for the active project
	 * @throws NoSuchElementException if there is no such project (or no active printer/project)
	 * @throws IllegalStateException  if the project was never saved or sliced, the slice is out of date,
	 *         or the gcode is unusable (no job id, or an unexpanded {@code Macro:} directive)
	 */
	PrintableSlice printableSlice(String projectId)
	{
		Target target = targetOf(projectId);
		ProjectSession session = target.session();
		return session.call(project -> {
			Path path = project.getProjectPath();
			requireFreshSlice(target, project, "printing", "sending");

			// parsed (or cached) before the gcode is extracted for sending, so a failure here leaves no temp file
			CachedPreview preview = previewFor(session, project);
			Path gcode = projectReader.readGcode(path)
					.orElseThrow(() -> new IllegalStateException("This project has not been sliced"));
			try
			{
				return scanSlice(target.printer(), project.getProjectName(), gcode, preview);
			}
			catch (IOException e)
			{
				deleteExtractedQuietly(gcode);
				throw new UncheckedIOException(e);
			}
			catch (RuntimeException e)
			{
				deleteExtractedQuietly(gcode);
				throw e;
			}
		});
	}

	/**
	 * Refuses a project that was never saved or sliced, or whose cached slice is out of date — the
	 * same comparison the Preview banner makes ({@link SliceWorkflow#isStale}). Must run on the
	 * project's thread.
	 *
	 * @param saveVerb  completes "Save the project before …" (e.g. {@code printing})
	 * @param sliceVerb completes "slice the project again before …" (e.g. {@code sending})
	 * @throws IllegalStateException if the project cannot be used
	 */
	private void requireFreshSlice(Target target, IProject project, String saveVerb, String sliceVerb)
	{
		Path path = project.getProjectPath();
		if (path == null)
			throw new IllegalStateException("Save the project before " + saveVerb + " it");
		if (projectReader.readGcodeSettings(path).isEmpty())
			throw new IllegalStateException("This project has not been sliced");

		boolean stale;
		try
		{
			PrintContext context = PrintContext.fromRegisteredPrinter(target.printer(), materialLibrary,
					printingPreferences.isSafetyFeaturesEnabled());
			stale = sliceWorkflow.isStale(project, path, context);
		}
		catch (IllegalStateException e)
		{
			// no head or definition to judge against right now — the cache can't be vouched for
			stale = true;
		}
		if (stale)
			throw new IllegalStateException("The slice is out of date — slice the project again before " + sliceVerb + " it");
	}

	/**
	 * Where a G-code export dialog should start, resolved before it opens.
	 *
	 * @param projectId   the concrete project id — pass it back to {@link #exportGcode} so a project
	 *                    switch while the dialog is open cannot redirect the export
	 * @param projectName the project's display name
	 * @param directory   the folder holding the project's {@code .rbxproj}
	 */
	record GcodeExportTarget(String projectId, String projectName, Path directory)
	{
	}

	/**
	 * Checks that a project has a fresh cached slice and says where to offer saving it.
	 *
	 * @param projectId a project's {@code ProjectSummary#getId()}, or {@code null} for the active project
	 * @throws NoSuchElementException if there is no such project (or no active printer/project)
	 * @throws IllegalStateException  if the project was never saved or sliced, or the slice is out of date
	 */
	GcodeExportTarget gcodeExportTarget(String projectId)
	{
		Target target = targetOf(projectId);
		ProjectSession session = target.session();
		return session.call(project -> {
			requireFreshSlice(target, project, "exporting", "exporting");
			Path directory = project.getProjectPath().toAbsolutePath().getParent();
			return new GcodeExportTarget(session.getId(), project.getProjectName(), directory);
		});
	}

	/**
	 * Writes a project's cached, post-processed gcode to {@code destination}, byte for byte, replacing
	 * any file there (the caller's dialog has already confirmed that). Re-checks the slice is fresh —
	 * the project may have been edited while the dialog was open.
	 *
	 * @param projectId a project's {@code ProjectSummary#getId()} (see {@link GcodeExportTarget#projectId})
	 * @throws NoSuchElementException if there is no such project
	 * @throws IllegalStateException  if the project was never saved or sliced, or the slice is out of date
	 * @throws UncheckedIOException   if the file cannot be written
	 */
	void exportGcode(String projectId, Path destination)
	{
		Target target = targetOf(projectId);
		target.session().call(project -> {
			requireFreshSlice(target, project, "exporting", "exporting");
			Path gcode = projectReader.readGcode(project.getProjectPath())
					.orElseThrow(() -> new IllegalStateException("This project has not been sliced"));
			try
			{
				Files.move(gcode, destination, StandardCopyOption.REPLACE_EXISTING);
			}
			catch (IOException e)
			{
				deleteExtractedQuietly(gcode);
				throw new UncheckedIOException(e);
			}
			return null;
		});
	}

	/** One pass over the extracted gcode: counts its lines, gathers its statistics, and rejects what can't be sent. */
	private static PrintableSlice scanSlice(RegisteredPrinter printer, String projectName, Path gcode,
			CachedPreview preview) throws IOException
	{
		ObjectNode statistics = MAPPER.createObjectNode();
		List<String> statisticsLines = new ArrayList<>();
		int lines = 0;
		try (BufferedReader reader = Files.newBufferedReader(gcode, StandardCharsets.ISO_8859_1))
		{
			for (String line = reader.readLine(); line != null; line = reader.readLine())
			{
				lines++;
				// Legacy kept these in the file and expanded them while sending; the post-processor now
				// expands them when it writes, so one still here would reach the printer as a bogus command.
				if (line.startsWith("Macro:"))
					throw new IllegalStateException("The sliced gcode has an unexpanded macro line (" + line
							+ ") — slice the project again");
				if (!line.startsWith(PrintJobStatistics.DATA_PREFIX_IN_FILE))
					continue;

				statisticsLines.add(line);
				int separator = line.indexOf(PrintJobStatistics.DATA_SEPARATOR);
				if (separator < 0)
					continue;
				String field = line.substring(PrintJobStatistics.DATA_PREFIX_IN_FILE.length(), separator);
				statistics.set(field, MAPPER.readTree(line.substring(separator + PrintJobStatistics.DATA_SEPARATOR.length())));
			}
		}

		PrintJobStatistics parsed = PrintJobStatistics.importStatisticsFromGCodeFile(statisticsLines);
		String jobId = parsed.getPrintJobID();
		if (jobId == null || jobId.length() != 16)
			throw new IllegalStateException("The sliced gcode carries no print job id — slice the project again");
		return new PrintableSlice(printer, projectName, gcode, jobId, statistics.toString(),
				parsed.getNumberOfLines(), lines, preview.toolpath(), preview.materials(), preview.slicedAt());
	}

	private static void deleteExtractedQuietly(Path gcode)
	{
		try
		{
			Files.deleteIfExists(gcode);
		}
		catch (IOException e)
		{
			LOGGER.warn("Could not delete extracted gcode {}", gcode, e);
		}
	}

	/** As {@link #cancelSlice(String)}, for the active project. */
	public void cancelSlice()
	{
		cancelSlice(null);
	}

	/**
	 * Asks one project's running {@link #slice} to stop at its next checkpoint; a no-op when it is
	 * idle or there is no such project. Other projects' slices carry on.
	 */
	public void cancelSlice(String projectId)
	{
		ProjectSession session;
		try
		{
			session = requireSession(projectId);
		}
		catch (NoSuchElementException e)
		{
			return;
		}
		if (session.isSlicing())
			session.cancelSlice();
	}

	private static void deleteQuietly(Path dir)
	{
		try (Stream<Path> walk = Files.walk(dir))
		{
			walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
		}
		catch (IOException e)
		{
			LOGGER.warn("Could not clean slice work directory {}", dir, e);
		}
	}

	/**
	 * Closes one project on the active printer's list — see the class Javadoc on why "close"
	 * means "forget." If it was the printer's active project, the next entry in the list becomes
	 * active (see {@code ProjectManager#closeProject}).
	 *
	 * @throws NoSuchElementException if no printer is active, or it has no project matching
	 *         {@code path}
	 */
	public void closeProject(String path)
	{
		RegisteredPrinter printer = panelCoordinator.activePrinter()
				.orElseThrow(() -> new NoSuchElementException("No printer selected"));
		ProjectSummary summary = projectsForPrinter(printer).stream()
				.filter(s -> pathMatches(s, path))
				.findFirst()
				.orElseThrow(() -> new NoSuchElementException("Unknown project: " + path));
		projectManager.forgetProject(summary);
		previews.remove(summary.getId());
		histories.remove(summary.getId());
		pushProjects();
	}

	/**
	 * Makes one of the active printer's open projects its active (loaded) one — see the class
	 * Javadoc's "Open vs. active" section.
	 *
	 * @throws NoSuchElementException  if no printer is active, or it has no project matching
	 *         {@code path}
	 * @throws IllegalArgumentException if the archive fails to load — the previous active project,
	 *         if any, is left in place
	 */
	public void setActiveProject(String path)
	{
		RegisteredPrinter printer = panelCoordinator.activePrinter()
				.orElseThrow(() -> new NoSuchElementException("No printer selected"));
		ProjectSummary summary = projectsForPrinter(printer).stream()
				.filter(s -> pathMatches(s, path))
				.findFirst()
				.orElseThrow(() -> new NoSuchElementException("Unknown project: " + path));
		ProjectSession session = projectManager.setActiveProject(printer, summary);
		recordPrinterModel(session, printer, null);
		pushProjects();
	}

	/**
	 * Creates a new project against the active printer, saves it immediately to
	 * {@code targetPath}, and makes it that printer's active project — the "Create new project"
	 * branch of the "Add project" sidebar footer action. See
	 * {@link BridgeContract#CMD_CREATE_PROJECT}.
	 *
	 * @throws NoSuchElementException  if no printer is active
	 * @throws IllegalArgumentException if {@code targetPath} already exists — an existing archive
	 *         is never overwritten, {@link #openProject} is the way to open it
	 */
	public void createProject(Path targetPath, String projectName)
	{
		RegisteredPrinter printer = panelCoordinator.activePrinter()
				.orElseThrow(() -> new NoSuchElementException("No printer selected"));
		if (Files.exists(targetPath))
			throw new IllegalArgumentException("A project already exists at " + targetPath);

		ProjectSession session = projectManager.createProject(printer, projectName);
		session.run(project -> project.setPrinterModelId(printer.getDefinition().map(RbxPrinter::getId).orElse(null)));
		try
		{
			projectManager.saveProjectAs(session, targetPath, printer);
		}
		catch (IOException e)
		{
			throw new UncheckedIOException(e);
		}
		projectManager.setActiveProject(printer, session);
		pushProjects();
	}

	/** Where the user chose to open a project whose recorded printer model differs from the active printer's. */
	public sealed interface OpenTarget
	{
		/** The active printer, whatever its model. */
		record Current() implements OpenTarget
		{
		}

		/** The registered printer with this identity. */
		record Printer(String identity) implements OpenTarget
		{
		}

		/** A new virtual printer built from the project's own configuration. */
		record NewVirtual() implements OpenTarget
		{
		}
	}

	/** One printer offered by a {@link PrinterChoice}. */
	public record ChoicePrinter(String identity, String name, String modelName)
	{
	}

	/**
	 * What the user has to decide before a project can be opened: it was last used on a printer model
	 * other than the active printer's, or there is no active printer.
	 *
	 * @param currentPrinter   the active printer, or {@code null} if there is none
	 * @param matchingPrinters other registered printers of the project's model
	 * @param canCreateVirtual no registered printer has the project's model, and one can be made
	 */
	public record PrinterChoice(String path, String projectName, String modelId, String modelName,
			ChoicePrinter currentPrinter, List<ChoicePrinter> matchingPrinters, boolean canCreateVirtual)
	{
	}

	/**
	 * Registers an existing {@code .rbxproj} archive on a printer's project list, makes it that
	 * printer's active project and records the printer's model in the archive — the "Open existing
	 * project" branch of the "Add project" sidebar footer action. See
	 * {@link BridgeContract#CMD_OPEN_PROJECT}.
	 *
	 * <p>A file already on a tracked printer's list is never opened a second time: that printer is
	 * selected and the project made its active one, whatever {@code target} says.
	 *
	 * @param target where to open it, or {@code null} to open on the active printer only if its
	 *               model doesn't conflict with the project's
	 * @return the choice the user has to make, in which case nothing was changed; empty once opened
	 * @throws NoSuchElementException   if no printer is active and there is nothing else to offer,
	 *                                  or {@code target} names an unknown printer
	 * @throws IllegalArgumentException if {@code rbxprojPath} isn't a readable {@code .rbxproj},
	 *                                  or its metadata reads but the full archive fails to load
	 */
	public Optional<PrinterChoice> openProject(Path rbxprojPath, OpenTarget target)
	{
		if (switchToOpenProject(rbxprojPath))
			return Optional.empty();

		Optional<ProjectMetadata> metadata = projectReader.readMetadata(rbxprojPath);
		String projectModel = metadata.map(m -> m.printerModelId).orElse(null);
		if (target == null)
		{
			Optional<RegisteredPrinter> active = panelCoordinator.activePrinter();
			if (projectModel != null && (active.isEmpty() || conflicts(projectModel, active.get())))
			{
				PrinterChoice choice = printerChoice(rbxprojPath, metadata.get(), active.orElse(null));
				if (choice.currentPrinter() != null || !choice.matchingPrinters().isEmpty() || choice.canCreateVirtual())
					return Optional.of(choice);
			}
		}

		RegisteredPrinter printer = switch (target)
		{
			case null -> requireActivePrinter();
			case OpenTarget.Current current -> requireActivePrinter();
			case OpenTarget.Printer chosen ->
			{
				panelCoordinator.selectPrinter(chosen.identity());
				yield requireActivePrinter();
			}
			case OpenTarget.NewVirtual virtual ->
			{
				RegisteredPrinter created = createVirtualPrinterFor(rbxprojPath, metadata
						.orElseThrow(() -> new IllegalArgumentException("Not a readable .rbxproj: " + rbxprojPath)));
				panelCoordinator.selectPrinter(created.getIdentity());
				yield created;
			}
		};

		if (!projectManager.registerExistingProject(rbxprojPath, printer))
			throw new IllegalArgumentException("Not a readable .rbxproj: " + rbxprojPath);

		ProjectSummary summary = projectManager.getProjectsForPrinter(printer).stream()
				.filter(s -> rbxprojPath.equals(s.getPath()))
				.findFirst()
				.orElseThrow(() -> new IllegalStateException("Just-registered project vanished: " + rbxprojPath));
		ProjectSession session = projectManager.setActiveProject(printer, summary);
		recordPrinterModel(session, printer, projectModel);
		pushProjects();
		return Optional.empty();
	}

	/**
	 * Selects the printer that already has {@code rbxprojPath} on its list and shows the project
	 * there. An entry left by a printer that is no longer tracked doesn't count.
	 *
	 * @return {@code false} if no tracked printer has it
	 * @throws IllegalArgumentException if the archive fails to load — the selection is unchanged
	 */
	private boolean switchToOpenProject(Path rbxprojPath)
	{
		ProjectSummary summary = projectManager.findProject(rbxprojPath).orElse(null);
		if (summary == null)
			return false;
		RegisteredPrinter printer = panelCoordinator.findByIdentity(summary.getPrinterId()).orElse(null);
		if (printer == null)
			return false;

		ProjectSession session = projectManager.setActiveProject(printer, summary);
		panelCoordinator.selectPrinter(printer.getIdentity());
		recordPrinterModel(session, printer, null);
		pushProjects();
		return true;
	}

	private RegisteredPrinter requireActivePrinter()
	{
		return panelCoordinator.activePrinter()
				.orElseThrow(() -> new NoSuchElementException("No printer selected"));
	}

	private static String modelIdOf(RegisteredPrinter printer)
	{
		return printer.getDefinition().map(RbxPrinter::getId).orElse(null);
	}

	/** A printer with no resolved definition can't be judged, so never conflicts. */
	private static boolean conflicts(String projectModel, RegisteredPrinter printer)
	{
		String modelId = modelIdOf(printer);
		return modelId != null && !modelId.equalsIgnoreCase(projectModel);
	}

	private PrinterChoice printerChoice(Path path, ProjectMetadata metadata, RegisteredPrinter current)
	{
		Optional<RbxPrinter> model = subsystem.printerModels().stream()
				.filter(m -> m.getId().equalsIgnoreCase(metadata.printerModelId))
				.findFirst();
		List<ChoicePrinter> matching = subsystem.registeredPrinters().stream()
				.filter(p -> metadata.printerModelId.equalsIgnoreCase(modelIdOf(p)))
				.map(ProjectCoordinator::choicePrinter)
				.toList();
		return new PrinterChoice(path.toString(), metadata.projectName, metadata.printerModelId,
				model.map(RbxPrinter::getName).orElse(metadata.printerModelId),
				current == null ? null : choicePrinter(current), matching, matching.isEmpty() && model.isPresent());
	}

	private static ChoicePrinter choicePrinter(RegisteredPrinter printer)
	{
		return new ChoicePrinter(printer.getIdentity(), PrinterJson.displayName(printer),
				printer.getDefinition().map(RbxPrinter::getName).orElse(null));
	}

	/**
	 * Adds a virtual printer of the project's model, fitted with the head and reels of its cached
	 * slice where those are still usable. An unusable head falls back to the model's default, an
	 * unusable material leaves its reel empty.
	 */
	private RegisteredPrinter createVirtualPrinterFor(Path rbxprojPath, ProjectMetadata metadata)
	{
		RbxPrinter definition = subsystem.printerModels().stream()
				.filter(m -> m.getId().equalsIgnoreCase(metadata.printerModelId))
				.findFirst()
				.orElseThrow(() -> new IllegalArgumentException("Unknown printer model: " + metadata.printerModelId));
		Optional<GcodeSettingsData> slice = projectReader.readGcodeSettings(rbxprojPath);

		String head = Stream.of(slice.map(GcodeSettingsData::headTypeCode).orElse(null),
					metadata.selectedProfile == null ? null : metadata.selectedProfile.headType())
				.filter(id -> id != null && definition.getCompatibleHeads().contains(id))
				.findFirst()
				.orElse(null);
		RegisteredPrinter created = subsystem.addVirtualPrinter(definition.getId(), "", head);

		List<GcodeMaterialRecord> materials = slice.map(GcodeSettingsData::materials).orElse(null);
		for (int reel = 0; materials != null && reel < Math.min(materials.size(), 2); reel++)
		{
			GcodeMaterialRecord material = materials.get(reel);
			if (material == null || material.materialId() == null)
				continue;
			try
			{
				subsystem.setVirtualReel(created, reel, material.materialId(),
						printingPreferences.isEnforceHardenedHeadForFilled());
			}
			catch (IllegalArgumentException e)
			{
				LOGGER.warn("Leaving reel {} of {} empty: {}", reel, created.getIdentity(), e.getMessage());
			}
		}
		return created;
	}

	/**
	 * Makes the project record {@code printer}'s model as the one it was last opened on, saving only
	 * if that changes something. Never fails the open: a project that is slicing, or can't be
	 * written, keeps its old value.
	 *
	 * @param fileModel the model the archive on disk records, if just read — it can differ from the
	 *                  in-memory one when the same file is open on another printer; else {@code null}
	 */
	private void recordPrinterModel(ProjectSession session, RegisteredPrinter printer, String fileModel)
	{
		String modelId = modelIdOf(printer);
		if (modelId == null)
			return;
		try
		{
			boolean current = session.call(project -> modelId.equalsIgnoreCase(project.getPrinterModelId())
					&& (fileModel == null || modelId.equalsIgnoreCase(fileModel)));
			if (current)
				return;
			session.runEdit(project -> {
				project.setPrinterModelId(modelId);
				try
				{
					saveIfPersisted(session, project);
				}
				catch (IOException e)
				{
					throw new UncheckedIOException(e);
				}
			});
		}
		catch (IllegalStateException | UncheckedIOException e)
		{
			LOGGER.warn("Could not record printer model {} on '{}'", modelId, session.getSummary().getProjectName(), e);
		}
	}

	/** A model's bytes on disk for re-import elsewhere; {@code temporary} files are the caller's to delete. */
	public record ExportedSource(Path path, boolean temporary) {}

	/** The active project's models as the push's {@code projectModels} array. */
	public ArrayNode projectModelsJson()
	{
		return readActive(panelCoordinator.activePrinter(), this::projectModelsJsonFor);
	}

	/**
	 * Adds a mesh file to the active project, centred on the print volume (resting on the bed,
	 * {@code z = -minZ}) on the first present reel's extruder, and saves the archive. See {@link BridgeContract#CMD_ADD_PROJECT_MODEL_FROM_FILE}.
	 *
	 * <p>A mesh made of several parts is added as one group of parts — one leaf per part, the group
	 * carrying the placement — instead of a single leaf, so they can be selected and given extruders
	 * individually but never move relative to each other. An {@code .obj} naming more than one
	 * object/group or material is split that way ({@link ObjMeshReader#readParts}, with parts that are
	 * only surfaces of one solid rejoined by {@link ObjPartJoiner}), and with exactly two materials,
	 * both extruders fitted and a head that prints from both, the first material named goes to
	 * extruder 0 and the second to extruder 1. Otherwise the mesh is split into its separate pieces (see
	 * {@link MeshSeparator}). More than {@link #MAX_GROUP_PARTS} OBJ parts falls back to that split,
	 * and more than that many pieces stays one model.
	 *
	 * <p>A STEP file is tessellated once, here: each solid becomes a leaf stored as binary STL (so the
	 * project, its preview and slicing never need to tessellate again), named after the solid, and the
	 * STEP file itself is stored too as each leaf's {@link ModelOriginal}. One solid is one model; more
	 * than {@link #MAX_GROUP_PARTS} are merged into one.
	 *
	 * @return the new model's top-level index
	 * @throws NoSuchElementException   if no printer is active, or it has no active project
	 * @throws IllegalStateException    if the project has never been saved
	 * @throws IllegalArgumentException if the file isn't a readable {@code .stl}/{@code .obj}/{@code .step}/
	 *         {@code .stp}; the project is left unchanged
	 */
	public int addModelFromFile(Path source, String displayName)
	{
		ImportTarget target = importTarget();
		return addLoadedModel(target, loadModelFile(source), displayName);
	}

	/** Which printer and project an import is for, fixed when it is asked for. */
	public record ImportTarget(RegisteredPrinter printer, ProjectSession session) {}

	/**
	 * A model file read into triangles, not yet in any project.
	 *
	 * @param stepParts the solids of a STEP file; empty for any other format
	 */
	public record LoadedModel(Path source, List<StepPart> stepParts, TriangleMesh mesh) {}

	/*
	 * addModelFromFile in three steps, so a caller can run the slow middle one (tessellating a STEP
	 * file can take minutes) off its command thread and away from the project's own thread.
	 */

	/**
	 * The first step: the active printer's active project, checked as able to take a model.
	 *
	 * @throws NoSuchElementException if no printer is active, or it has no active project
	 * @throws IllegalStateException  if the project has never been saved, or is being sliced
	 */
	public ImportTarget importTarget()
	{
		RegisteredPrinter printer = panelCoordinator.activePrinter()
				.orElseThrow(() -> new NoSuchElementException("No printer selected"));
		ProjectSession session = requireActiveSession(printer);
		session.runEdit(project -> {
			if (project.getProjectPath() == null)
				throw new IllegalStateException("Save the project before adding models");
		});
		return new ImportTarget(printer, session);
	}

	/**
	 * The second step: reads (and for STEP, tessellates) the file. Touches no project or printer, so it
	 * is safe on any thread, several at once.
	 *
	 * @throws IllegalArgumentException if the file isn't readable
	 */
	public LoadedModel loadModelFile(Path source)
	{
		boolean step = isStep(source.getFileName().toString());
		List<StepPart> stepParts = step ? readStepParts(source) : List.of();
		return new LoadedModel(source, stepParts, step ? merge(stepParts) : readMesh(source));
	}

	/** @return whether {@code target} is still the active printer's active project */
	public boolean isActive(ImportTarget target)
	{
		return panelCoordinator.activePrinter()
				.map(printer -> projectManager.getActiveSession(printer) == target.session())
				.orElse(false);
	}

	/**
	 * The last step: adds the model to the target project, which need no longer be the active one.
	 * {@code loaded}'s source file must still exist.
	 *
	 * @return the new model's top-level index
	 * @throws IllegalStateException if the project has since been closed, or is being sliced
	 */
	public int addLoadedModel(ImportTarget target, LoadedModel loaded, String displayName)
	{
		RegisteredPrinter printer = target.printer();
		Path source = loaded.source();
		List<StepPart> stepParts = loaded.stepParts();
		TriangleMesh mesh = loaded.mesh();
		double volumeX = printer.getDefinition().map(RbxPrinter::getPrintVolumeWidthMm).orElse(0).doubleValue();
		double volumeY = printer.getDefinition().map(RbxPrinter::getPrintVolumeDepthMm).orElse(0).doubleValue();
		ProjectSession session = target.session();
		int index = this.<Integer>recordedEdit(session, project -> {
			boolean step = !stepParts.isEmpty();
			MeshBounds bounds = mesh.bounds();
			double cx = (bounds.minX() + bounds.maxX()) / 2.0;
			double cy = (bounds.minY() + bounds.maxY()) / 2.0;
			ModelTransformData centred = new ModelTransformData(volumeX / 2.0 - cx, volumeY / 2.0 - cy, -bounds.minZ(),
					1, 1, 1, 0, 0, 0);
			int extruder = firstPresentReel(printer.getState());
			List<PartSpec> parts = step
					? stepPartSpecs(stepParts, mesh, displayName, extruder)
					: partsOf(source, mesh, displayName, extruder, canPrintFromBothExtruders(printer.getState()));
			Path original = step ? source : null;

			Path partsDirectory = null;
			try
			{
				IProjectModel model;
				if (parts.size() > 1)
				{
					partsDirectory = Files.createTempDirectory("rbxslicer-parts");
					model = createGroupOfParts(parts, partsDirectory, displayName, centred, original);
				}
				else if (original != null)
				{
					partsDirectory = Files.createTempDirectory("rbxslicer-parts");
					model = createPart(parts.get(0), partsDirectory.resolve(fileStem(displayName) + ".stl"), original);
					model.applyTransform(centred);
				}
				else
				{
					model = projectFactory.createModel(source, displayName);
					model.setExtruder(extruder);
					model.applyTransform(centred);
				}
				project.addModel(model);
				projectManager.saveProject(session); // records each part's archive entry, so the temp files can go
				return project.getTopLevelModels().size() - 1;
			}
			catch (IOException e)
			{
				throw new UncheckedIOException(e);
			}
			finally
			{
				deleteDirectoryQuietly(partsDirectory);
			}
		});
		pushProjects();
		return index;
	}

	/**
	 * One leaf of an imported model.
	 *
	 * @param originalPart which part of the original file this is ({@link ModelOriginal#part}), when there is one
	 */
	private record PartSpec(String name, int extruder, TriangleMesh mesh, int originalPart)
	{
		PartSpec(String name, int extruder, TriangleMesh mesh)
		{
			this(name, extruder, mesh, 0);
		}
	}

	/**
	 * One spec per solid of a STEP file — never fewer than one, as even a single solid is stored as
	 * its tessellation. Solids sharing a name are numbered apart.
	 */
	private static List<PartSpec> stepPartSpecs(List<StepPart> stepParts, TriangleMesh merged, String displayName,
			int extruder)
	{
		if (stepParts.size() == 1)
			return List.of(new PartSpec(displayName, extruder, merged, 0));
		if (stepParts.size() > MAX_GROUP_PARTS)
		{
			LOGGER.warn("'{}' has {} solids (more than {}) - importing it as one model", displayName,
					stepParts.size(), MAX_GROUP_PARTS);
			return List.of(new PartSpec(displayName, extruder, merged, ModelOriginal.WHOLE_FILE));
		}

		List<String> names = stepParts.stream().map(part -> part.name() != null ? part.name() : displayName).toList();
		Map<String, Integer> numbered = new HashMap<>();
		List<PartSpec> specs = new ArrayList<>(stepParts.size());
		for (int i = 0; i < stepParts.size(); i++)
		{
			String name = names.get(i);
			if (stepParts.get(i).name() == null || Collections.frequency(names, name) > 1)
				name = name + " " + numbered.merge(name, 1, Integer::sum);
			specs.add(new PartSpec(name, extruder, stepParts.get(i).mesh(), i));
		}
		return specs;
	}

	private static boolean isStep(String fileName)
	{
		String lower = fileName.toLowerCase(Locale.ROOT);
		return lower.endsWith(".step") || lower.endsWith(".stp");
	}

	private static List<StepPart> readStepParts(Path source)
	{
		try
		{
			return StepMeshReader.readParts(source);
		}
		catch (IOException e)
		{
			throw new IllegalArgumentException("Cannot read " + source.getFileName() + ": " + e.getMessage(), e);
		}
	}

	private static TriangleMesh merge(List<StepPart> parts)
	{
		int length = 0;
		for (StepPart part : parts)
			length += part.mesh().vertices().length;
		float[] merged = new float[length];
		int at = 0;
		for (StepPart part : parts)
		{
			float[] vertices = part.mesh().vertices();
			System.arraycopy(vertices, 0, merged, at, vertices.length);
			at += vertices.length;
		}
		return new TriangleMesh(merged);
	}

	/** The parts {@code mesh} (read from {@code source}) imports as; fewer than two means one model. */
	private static List<PartSpec> partsOf(Path source, TriangleMesh mesh, String displayName, int extruder,
			boolean bothExtruders)
	{
		if (source.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".obj"))
		{
			List<ObjPart> objParts = ObjPartJoiner.joinOpenSurfaces(readObjParts(source));
			if (objParts.size() > MAX_GROUP_PARTS)
				LOGGER.warn("'{}' names {} object/material parts (more than {}) - ignoring them", displayName,
						objParts.size(), MAX_GROUP_PARTS);
			else if (objParts.size() > 1)
				return objPartSpecs(objParts, displayName, extruder, bothExtruders);
		}

		List<TriangleMesh> pieces = MeshSeparator.separate(mesh);
		if (pieces.size() > MAX_GROUP_PARTS)
		{
			LOGGER.warn("'{}' has {} separate pieces (more than {}) - importing it as one model", displayName,
					pieces.size(), MAX_GROUP_PARTS);
			return List.of();
		}
		List<PartSpec> specs = new ArrayList<>(pieces.size());
		for (int i = 0; i < pieces.size(); i++)
			specs.add(new PartSpec(displayName + " " + (i + 1), extruder, pieces.get(i)));
		return specs;
	}

	/**
	 * Names each OBJ part after its object (adding the material when one object spans several), else
	 * its material, and routes two materials to the two extruders in order of first use.
	 */
	private static List<PartSpec> objPartSpecs(List<ObjPart> objParts, String displayName, int extruder,
			boolean bothExtruders)
	{
		List<String> materials = objParts.stream().map(ObjPart::materialName).filter(Objects::nonNull).distinct().toList();
		boolean routeByMaterial = bothExtruders && materials.size() == 2;

		List<PartSpec> specs = new ArrayList<>(objParts.size());
		for (int i = 0; i < objParts.size(); i++)
		{
			ObjPart part = objParts.get(i);
			String object = part.objectName();
			String material = part.materialName();
			String name;
			if (object == null)
				name = material != null ? material : displayName + " " + (i + 1);
			else if (material != null && objParts.stream().filter(other -> object.equals(other.objectName())).count() > 1)
				name = object + " (" + material + ")";
			else
				name = object;
			int partExtruder = routeByMaterial && material != null ? materials.indexOf(material) : extruder;
			specs.add(new PartSpec(name, partExtruder, part.mesh()));
		}
		return specs;
	}

	private static List<ObjPart> readObjParts(Path source)
	{
		try
		{
			return ObjMeshReader.readParts(source);
		}
		catch (IOException e)
		{
			throw new IllegalArgumentException("Cannot read " + source.getFileName() + ": " + e.getMessage(), e);
		}
	}

	/**
	 * A group of one leaf per part. Each part is written to its own file in {@code directory} keeping
	 * its vertices exactly as they were in the source mesh and given an identity transform; the group
	 * carries {@code placement}. So the group sits exactly where the unsplit model would have, and
	 * nothing can move one part relative to another.
	 *
	 * @param original the file the parts were derived from, or {@code null}
	 */
	private IProjectModel createGroupOfParts(List<PartSpec> specs, Path directory, String displayName,
			ModelTransformData placement, Path original) throws IOException
	{
		String fileStem = fileStem(displayName);
		List<IProjectModel> parts = new ArrayList<>(specs.size());
		for (int i = 0; i < specs.size(); i++)
			parts.add(createPart(specs.get(i), directory.resolve(fileStem + " " + (i + 1) + ".stl"), original));
		IProjectModel group = projectFactory.createGroup(parts, placement, GroupOrigin.SPLIT);
		group.setModelName(displayName);
		return group;
	}

	private IProjectModel createPart(PartSpec spec, Path file, Path original) throws IOException
	{
		StlMeshWriter.writeBinary(spec.mesh(), file);
		IProjectModel part = projectFactory.createModel(file, spec.name());
		part.setExtruder(spec.extruder());
		if (original != null)
			part.setOriginal(new ModelOriginal(original, null, null, spec.originalPart()));
		return part;
	}

	private static String fileStem(String displayName)
	{
		return displayName.replaceAll("[\\\\/:*?\"<>|]", "_");
	}

	private static void deleteDirectoryQuietly(Path directory)
	{
		if (directory == null)
			return;
		try (Stream<Path> files = Files.walk(directory))
		{
			files.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
		}
		catch (IOException e)
		{
			LOGGER.warn("Could not remove temporary directory {}", directory, e);
		}
	}

	/** Whether the fitted head is known and has a single nozzle heater, so only reel 0 feeds it. */
	private static boolean hasSingleHeaterHead(PrinterState state)
	{
		HeadState head = state == null ? null : state.getHead();
		return head != null && head.getHead()
				.map(h -> h.getNozzleHeaters().size() == 1)
				.orElse(false);
	}

	/**
	 * The extruder a new model defaults to: the first reel physically present (reel 0, else reel 1),
	 * or 0 when there is none, so the viewport keeps its default colour. Always 0 on a single-heater
	 * head.
	 */
	private static int firstPresentReel(PrinterState state)
	{
		if (state == null || hasSingleHeaterHead(state))
			return 0;
		if (isPresent(state.getReel0()))
			return 0;
		return isPresent(state.getReel1()) ? 1 : 0;
	}

	/**
	 * Whether both extruders are fitted (a present reel counts, since an offline printer reports no
	 * extruders) and the fitted head has a nozzle fed by each. A single-material head would print an
	 * extruder 1 model from extruder 0's nozzle.
	 */
	private static boolean canPrintFromBothExtruders(PrinterState state)
	{
		if (state == null || !(state.isExtruderEPresent() || isPresent(state.getReel0()))
				|| !(state.isExtruderDPresent() || isPresent(state.getReel1())))
			return false;
		HeadState head = state.getHead();
		return head != null && head.getHead()
				.map(h -> h.getNozzleIndexForExtruder("E").isPresent() && h.getNozzleIndexForExtruder("D").isPresent())
				.orElse(false);
	}

	private static boolean isPresent(ReelState reel)
	{
		return reel != null && reel.getEepromState() != EEPROMState.NOT_PRESENT;
	}

	/**
	 * A file holding the bytes of the active project's top-level model {@code index}: its original
	 * source if that still exists, else a temporary copy extracted from the archive.
	 *
	 * @throws NoSuchElementException if no printer/project is active or {@code index} is not a model
	 */
	public ExportedSource exportModelSource(int index)
	{
		return requireActiveSession(panelCoordinator.activePrinter()).call(project -> {
			IProjectModel model = topLevelModel(project, index);
			if (!model.getChildren().isEmpty())
				return exportGroupSource(model);
			Path source = model.getSourcePath();
			if (source != null && Files.isRegularFile(source))
				return new ExportedSource(source, false);
			try
			{
				String entry = model.getRbxprojEntryPath();
				String fileName = entry == null ? model.getModelName() : entry.substring(entry.lastIndexOf('/') + 1);
				fileName = fileName.substring(fileName.indexOf('-') + 1); // drop the "<uuid8>-" prefix
				Path file = Files.createTempDirectory("rbxslicer-export").resolve(fileName);
				try (InputStream in = model.openContent())
				{
					Files.copy(in, file);
				}
				return new ExportedSource(file, true);
			}
			catch (IOException e)
			{
				throw new UncheckedIOException(e);
			}
		});
	}

	/**
	 * A group's parts merged back into one temporary STL, each part under its own transform within
	 * the group (the group's own placement is not applied — like a leaf's export, it is the model's
	 * local geometry).
	 */
	private static ExportedSource exportGroupSource(IProjectModel group)
	{
		requireStored(group, "exported");
		List<float[]> pieces = new ArrayList<>();
		int total = 0;
		for (TriangleMesh mesh : placedMeshes(group, IDENTITY_TRANSFORM))
		{
			float[] vertices = mesh.vertices();
			pieces.add(vertices);
			total += vertices.length;
		}
		float[] merged = new float[total];
		int at = 0;
		for (float[] vertices : pieces)
		{
			System.arraycopy(vertices, 0, merged, at, vertices.length);
			at += vertices.length;
		}
		try
		{
			Path file = Files.createTempDirectory("rbxslicer-export")
					.resolve(group.getModelName().replaceAll("[\\\\/:*?\"<>|]", "_") + ".stl");
			StlMeshWriter.writeBinary(new TriangleMesh(merged), file);
			return new ExportedSource(file, true);
		}
		catch (IOException e)
		{
			throw new UncheckedIOException(e);
		}
	}

	/**
	 * Packed vertices (local space — the placement rides in {@code projectModels}) of the active
	 * project's leaf stored at {@code entryPath}, or {@code null} if there is none.
	 */
	public byte[] readProjectMesh(String entryPath)
	{
		return readActive(panelCoordinator.activePrinter(), project -> {
			if (project == null)
				return null;
			for (IProjectModel top : project.getTopLevelModels())
				for (IProjectModel leaf : top.getLeafModels())
					if (entryPath.equals(leaf.getRbxprojEntryPath()))
					{
						try (InputStream in = leaf.openContent())
						{
							return MeshBuffer.toLittleEndianFloat32(readMesh(leaf.getModelName(), entryPath, in).vertices());
						}
						catch (IOException e)
						{
							LOGGER.warn("Could not read project mesh {}", entryPath, e);
							return null;
						}
					}
			return null;
		});
	}

	private static IProjectModel topLevelModel(IProject project, int index)
	{
		List<IProjectModel> top = project.getTopLevelModels();
		if (index < 0 || index >= top.size())
			throw new NoSuchElementException("Unknown model: " + index);
		return top.get(index);
	}

	/** Parses {@code source} by extension. Must not be given a group. */
	private static TriangleMesh readMesh(Path source)
	{
		try (InputStream in = Files.newInputStream(source))
		{
			return readMesh(source.getFileName().toString(), source.getFileName().toString(), in);
		}
		catch (IOException e)
		{
			throw new IllegalArgumentException("Cannot read " + source.getFileName() + ": " + e.getMessage(), e);
		}
	}

	private static TriangleMesh readMesh(String label, String fileName, InputStream in) throws IOException
	{
		String lower = fileName.toLowerCase(Locale.ROOT);
		try
		{
			if (lower.endsWith(".stl"))
				return StlMeshReader.read(in);
			if (lower.endsWith(".obj"))
				return ObjMeshReader.read(in);
			if (isStep(fileName))
				return StepMeshReader.read(in);
		}
		catch (IOException e)
		{
			throw new IllegalArgumentException("Cannot read " + label + ": " + e.getMessage(), e);
		}
		throw new IllegalArgumentException("Unsupported model format: " + label);
	}

	/** Must run on the project's thread; {@code project} is {@code null} when nothing is active. */
	private ArrayNode projectModelsJsonFor(IProject project)
	{
		return ProjectJson.projectModelsArray(project == null ? List.of() : project.getTopLevelModels());
	}

	private List<ProjectSummary> projectsForPrinter(RegisteredPrinter printer)
	{
		return projectManager.getProjectsForPrinter(printer);
	}

	private ProjectSummary activeSummaryFor(RegisteredPrinter printer)
	{
		return projectManager.getActiveProjectSummary(printer);
	}

	/** Closes any active project belonging to a printer no longer tracked — see the class
	 *  Javadoc's "Eject teardown" section. */
	private void reconcileEjectedPrinters()
	{
		Set<String> trackedIds = subsystem.registeredPrinters().stream()
				.map(RegisteredPrinter::getIdentity)
				.collect(Collectors.toSet());
		for (String printerId : projectManager.activePrinterIds())
			if (!trackedIds.contains(printerId))
				projectManager.releasePrinter(printerId);
		Set<String> live = projectManager.getLiveSessions().stream().map(ProjectSession::getId).collect(Collectors.toSet());
		previews.keySet().retainAll(live);
		histories.keySet().retainAll(live);
		pushProjects();
	}

	/**
	 * The session of {@code printer}'s active project.
	 *
	 * @throws NoSuchElementException if the printer has none
	 */
	private ProjectSession requireActiveSession(RegisteredPrinter printer)
	{
		ProjectSession session = projectManager.getActiveSession(printer);
		if (session == null)
			throw new NoSuchElementException("No active project");
		return session;
	}

	/** As {@link #requireActiveSession(RegisteredPrinter)}, for a possibly absent printer. */
	private ProjectSession requireActiveSession(Optional<RegisteredPrinter> printer)
	{
		return requireActiveSession(printer.orElseThrow(() -> new NoSuchElementException("No active project")));
	}

	/**
	 * The session for a project id, or the active printer's active project's when {@code projectId}
	 * is {@code null}.
	 *
	 * @throws NoSuchElementException if there is no such project, or (without an id) no printer or project is active
	 */
	private ProjectSession requireSession(String projectId)
	{
		if (projectId == null)
			return requireActiveSession(panelCoordinator.activePrinter()
					.orElseThrow(() -> new NoSuchElementException("No printer selected")));
		ProjectSession session = projectManager.getSession(projectId);
		if (session == null)
			throw new NoSuchElementException("Unknown project: " + projectId);
		return session;
	}

	/** A project and the printer it belongs to — the active printer's active project when {@code projectId} is {@code null}. */
	private Target targetOf(String projectId)
	{
		if (projectId == null)
		{
			RegisteredPrinter printer = panelCoordinator.activePrinter()
					.orElseThrow(() -> new NoSuchElementException("No printer selected"));
			return new Target(requireActiveSession(printer), printer);
		}
		ProjectSession session = requireSession(projectId);
		String printerId = session.getSummary().getPrinterId();
		RegisteredPrinter printer = subsystem.registeredPrinters().stream()
				.filter(p -> Objects.equals(p.getIdentity(), printerId))
				.findFirst()
				.orElseThrow(() -> new NoSuchElementException("Printer not available for project: " + projectId));
		return new Target(session, printer);
	}

	/**
	 * Runs a read against the active printer's active project on that project's thread, blocking
	 * for the result; {@code task} gets {@code null} when no printer or project is active. Only the
	 * one project's thread is waited on — a busy or slicing sibling never delays it.
	 */
	private <T> T readActive(Optional<RegisteredPrinter> active, Function<IProject, T> task)
	{
		ProjectSession session = active.map(projectManager::getActiveSession).orElse(null);
		if (session == null)
			return task.apply(null);
		try
		{
			return session.call(task);
		}
		catch (IllegalStateException e)
		{
			if (!session.isClosed())
				throw e;
			return task.apply(null); // closed from under us by another thread: as if it were no longer active
		}
	}

	private static boolean pathMatches(ProjectSummary summary, String path)
	{
		if (summary.getPath() == null)
			return path == null;
		if (path == null)
			return false;
		// Compare as paths, not strings — the page may send either separator on Windows.
		try
		{
			return summary.getPath().equals(Path.of(path));
		}
		catch (InvalidPathException e)
		{
			return false;
		}
	}

	/** Fires whenever the active printer changes (selection, or an ejected selection's fallback —
	 *  see {@link PrinterDiscoveryCoordinator#addActivePrinterListener}), after
	 *  {@link #closeProject}/{@link #setActiveProject}/{@link #createProject}/{@link #openProject}/
	 *  {@link #setPrintProfile}, and after {@link #reconcileEjectedPrinters} — the only ways this
	 *  section's data can change, since {@link ProjectManager} has no change-listener of its own to
	 *  subscribe to instead. Reconciles the selected print profile against the fitted head first. */
	private void pushProjects()
	{
		push(reconcileAndBuildPatch(panelCoordinator.activePrinter()));
	}

	/** Active printer's state tick: re-evaluates only when its fitted head type changed. Never
	 *  blocks the poll thread — the work is queued onto the active project's own thread. */
	private void onPrinterState(RegisteredPrinter printer, PrinterState state)
	{
		if (!Objects.equals(printer.getIdentity(), panelCoordinator.activePrinterId()))
			return;
		if (Objects.equals(headTypeOf(printer), lastHeadType))
			return;
		ProjectSession session = projectManager.getActiveSession(printer);
		if (session == null)
		{
			lastHeadType = headTypeOf(printer);
			return;
		}
		session.execute(project -> push(reconcileAndBuildPatch(Optional.of(printer))));
	}

	private String reconcileAndBuildPatch(Optional<RegisteredPrinter> active)
	{
		lastHeadType = active.map(this::headTypeOf).orElse(null);

		ObjectNode patch = MAPPER.createObjectNode();
		patch.set("projects", active
				.map(p -> ProjectJson.projectsArray(projectManager.getProjectsForPrinter(p),
						projectManager.getActiveProjectSummary(p)))
				.orElseGet(() -> ProjectJson.projectsArray(List.of(), null)));
		patch.set("slices", slicesJson());

		ProjectSession session = active.map(projectManager::getActiveSession).orElse(null);
		if (session == null)
			fillProjectState(patch, active, null);
		else
		{
			try
			{
				session.run(project -> {
					active.ifPresent(printer -> reconcileSelectedProfile(session, printer, project));
					fillProjectState(patch, active, project);
				});
			}
			catch (IllegalStateException e)
			{
				if (!session.isClosed())
					throw e;
				fillProjectState(patch, active, null); // closed from under us by another thread
			}
		}
		return patch.toString();
	}

	/** The parts of the push that describe one project; {@code project} is {@code null} when nothing is active. Must run on its thread. */
	private void fillProjectState(ObjectNode patch, Optional<RegisteredPrinter> active, IProject project)
	{
		patch.set("printProfiles", printProfilesJsonFor(active, project));
		patch.set("projectModels", projectModelsJsonFor(project));
		patch.set("sliceStatus", sliceStatusJsonFor(active, project));
		patch.set("projectUndo", projectUndoJson(active, project));
	}

	/** {@code {canUndo, canRedo}} of the active project's history — both false with no project. Must run on its thread. */
	private ObjectNode projectUndoJson(Optional<RegisteredPrinter> active, IProject project)
	{
		ProjectSession session = project == null ? null : active.map(projectManager::getActiveSession).orElse(null);
		UndoHistory history = session == null ? null : histories.get(session.getId());
		ObjectNode json = MAPPER.createObjectNode();
		json.put("canUndo", history != null && history.canUndo());
		json.put("canRedo", history != null && history.canRedo());
		return json;
	}

	/**
	 * Keeps {@code project}'s selected profile valid for the fitted head: the same id if the
	 * head has it, else {@code normal}, else its first profile. A no-op without a programmed head or
	 * any profiles for it, and while the project is being sliced (it would be an edit). Must run on
	 * the project's thread.
	 */
	private void reconcileSelectedProfile(ProjectSession session, RegisteredPrinter printer, IProject project)
	{
		String headType = headTypeOf(printer);
		if (headType == null || session.isSlicing())
			return;

		List<PrintProfileEntry> options = ProjectProfileCatalog.forHead(profileLibrary, project, headType);
		if (options.isEmpty())
			return;

		ProfileRef current = project.getSelectedProfile();
		String chosen = pickProfileId(options, current == null ? null : current.id());
		if (current != null && headType.equals(current.headType()) && chosen.equals(current.id()))
			return;

		project.setSelectedProfile(new ProfileRef(headType, chosen));
		project.setSettingOverrides(Map.of()); // head- and profile-specific: stale once either changes
		try
		{
			saveIfPersisted(session, project);
		}
		catch (IOException e)
		{
			LOGGER.warn("Could not save project after re-evaluating its print profile", e);
		}
	}

	private static String pickProfileId(List<PrintProfileEntry> options, String preferredId)
	{
		for (String wanted : new String[] { preferredId, "normal" })
			for (PrintProfileEntry option : options)
				if (option.getProfile().getId().equals(wanted))
					return wanted;
		return options.get(0).getProfile().getId();
	}

	/** Saves in place; a project that has never been saved (no path yet) has nothing to save to. */
	private void saveIfPersisted(ProjectSession session, IProject project) throws IOException
	{
		if (project.getProjectPath() != null)
			projectManager.saveProject(session);
	}

	/**
	 * {@code { headType, selectedId, options: [{id, name, origin}], unavailable }} where
	 * {@code unavailable} is {@code null} when the picker is usable, else {@code "noPrinter"},
	 * {@code "noProject"}, {@code "noHead"} or {@code "noProfiles"}. With a resolvable selection it
	 * also carries the Print settings panel's {@code settings}, {@code nozzleCount},
	 * {@code wallNozzleDiameter} and {@code wallNozzles} (see {@link #putSettings}). Must run on the project's thread; {@code project} is {@code null} when it has none.
	 */
	private ObjectNode printProfilesJsonFor(Optional<RegisteredPrinter> active, IProject project)
	{
		ObjectNode json = MAPPER.createObjectNode();
		ArrayNode options = json.putArray("options");
		String unavailable;
		if (active.isEmpty())
			unavailable = "noPrinter";
		else
		{
			RegisteredPrinter printer = active.get();
			String headType = headTypeOf(printer);
			if (project == null)
				unavailable = "noProject";
			else if (headType == null)
				unavailable = "noHead";
			else
			{
				json.put("headType", headType);
				for (PrintProfileEntry entry : ProjectProfileCatalog.forHead(profileLibrary, project, headType))
				{
					RbxPrintProfile profile = entry.getProfile();
					options.addObject()
							.put("id", profile.getId())
							.put("name", profile.getName())
							.put("origin", entry.getOrigin().name());
				}
				ProfileRef selected = project.getSelectedProfile();
				if (selected != null && headType.equals(selected.headType()))
				{
					json.put("selectedId", selected.id());
					putSettings(json, printer, project, selected);
				}
				unavailable = options.isEmpty() ? "noProfiles" : null;
			}
		}
		json.put("unavailable", unavailable);
		return json;
	}

	/**
	 * Adds the Print settings panel's data to {@code json}: {@code settings} (see
	 * {@link PrintSettings#toJson}), the fitted head's {@code nozzleCount}, and
	 * {@code wallNozzleDiameter} — the diameter of the nozzle the profile prints walls with
	 * ({@code wall_extruder_nr}, clamped to the head's nozzles), which the wall line width slider
	 * is relative to. {@code null} when the head's definition isn't known. {@code wallNozzles} lists
	 * every nozzle's diameter, in nozzle order, when the walls' nozzle can be chosen — only a
	 * single-material head with two nozzle sizes on its one extruder — and is empty otherwise. Must
	 * run on the project's thread.
	 */
	private void putSettings(ObjectNode json, RegisteredPrinter printer, IProject project, ProfileRef selected)
	{
		Optional<RbxPrintProfile> profileOnly =
			ProjectProfileCatalog.resolveSelectedIgnoringOverrides(profileLibrary, project, selected);
		if (profileOnly.isEmpty())
			return;
		RbxPrintProfile effective = ProjectProfileCatalog.applyOverrides(profileOnly.get(), project.getSettingOverrides());
		json.set("settings", PrintSettings.toJson(MAPPER, effective, profileOnly.get(), project.getSettingOverrides()));

		PrinterState state = printer.getState();
		HeadState head = state == null ? null : state.getHead();
		Optional<RbxPrintHead> definition = head == null ? Optional.empty() : head.getHead();
		List<Nozzle> nozzles = definition.map(RbxPrintHead::getNozzles).orElse(List.of());
		json.put("nozzleCount", nozzles.size());
		ArrayNode wallNozzles = json.putArray("wallNozzles");
		if (definition.isPresent() && definition.get().getType() == HeadType.SINGLE_MATERIAL_HEAD && nozzles.size() > 1)
			nozzles.forEach(nozzle -> wallNozzles.add(nozzle.getDiameterMm()));
		if (nozzles.isEmpty())
		{
			json.putNull("wallNozzleDiameter");
			return;
		}
		int wallExtruder = effective.getSettings().get("wall_extruder_nr") instanceof Number n ? n.intValue() : 0;
		json.put("wallNozzleDiameter", nozzles.get(Math.max(0, Math.min(wallExtruder, nozzles.size() - 1))).getDiameterMm());
	}

	/** The fitted head's nozzle diameters in nozzle order; empty when its definition isn't known. */
	private List<Double> nozzleDiametersOf(RegisteredPrinter printer)
	{
		PrinterState state = printer.getState();
		HeadState head = state == null ? null : state.getHead();
		Optional<RbxPrintHead> definition = head == null ? Optional.empty() : head.getHead();
		return definition.map(RbxPrintHead::getNozzles).orElse(List.of()).stream()
				.map(nozzle -> (double) nozzle.getDiameterMm()).toList();
	}

	/** The fitted head's type code, or {@code null} unless a head's EEPROM is programmed. */
	private String headTypeOf(RegisteredPrinter printer)
	{
		PrinterState state = printer.getState();
		HeadState head = state == null ? null : state.getHead();
		if (head == null || head.getEepromState() != EEPROMState.PROGRAMMED)
			return null;
		String code = head.getTypeCode();
		return code == null || code.isBlank() ? null : code;
	}
}
