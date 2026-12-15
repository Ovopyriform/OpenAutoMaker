package org.rbxslicer.browser;

import java.awt.Color;
import java.awt.Desktop;
import java.awt.FileDialog;
import java.awt.Frame;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import javax.swing.Action;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.cef.browser.CefBrowser;
import org.cef.browser.CefFrame;
import org.cef.callback.CefQueryCallback;
import org.cef.handler.CefMessageRouterHandlerAdapter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jetbrains.WindowDecorations.CustomTitleBar;

import org.rbxslicer.material.MaterialEntry;
import org.rbxslicer.settings.SettingsStore;
import org.rbxslicer.material.MaterialLibraryManager;
import org.rbxslicer.printhead.PrintHeadLibraryManager;
import org.rbxslicer.printhead.RbxPrintHead;
import org.rbxslicer.material.MaterialType;
import org.rbxslicer.material.RbxMaterial;
import org.rbxslicer.model.ModelLibrary;
import org.rbxslicer.model.ModelLibraryManager;
import org.rbxslicer.model.ModelLibraryRegistryStore;
import org.rbxslicer.model.ModelOrigin;
import org.rbxslicer.model.RbxModel;
import org.rbxslicer.project.RbxprojFile;

/**
 * Handles all JavaScript-to-Java bridge calls dispatched by the
 * {@code CefMessageRouter} (Rule B-3).
 *
 * <p>Every message is JSON with a {@code command} field. Unknown commands
 * are rejected — there is no default pass-through (Rule S-3).
 *
 * <p>Handlers that touch AWT/Swing components always wrap in
 * {@link SwingUtilities#invokeLater} because {@code onQuery} arrives on a JCEF
 * callback thread, not the EDT (Rule B-4 / Rule T-2).
 *
 * <p>Each handler takes a parsed {@link JsonNode} and a {@link CefQueryCallback},
 * making them directly testable without a live browser (Rule TE-2).
 *
 * <p>Material reads and writes all run on a single dedicated {@code material-io} thread rather
 * than the JCEF callback thread or the EDT: {@link MaterialLibraryManager}'s own contract calls
 * for a single writer, and routing {@code getMaterials} through the same thread as the writes
 * gives total ordering — a read issued after a write is guaranteed to observe it, which is what
 * makes a write's own refreshed-array response trustworthy (Rule T-2 / T-3). Model reads and
 * writes get their own {@code model-io} thread on the same principle — {@link ModelLibraryManager}
 * is documented not thread-safe at all (not just "not safe for concurrent writers"), so even its
 * reads must be serialised alongside its writes.
 */
public class AppBridge extends CefMessageRouterHandlerAdapter
{
	private static final Logger LOGGER = LogManager.getLogger();

	/** What an exported slice's file name ends in. */
	private static final String GCODE_EXTENSION = ".gcode";
	private static final ObjectMapper MAPPER = new ObjectMapper();

	private final Frame ownerFrame;
	@SuppressWarnings("unused")
	private final BrowserPanel browserPanel;

	/** {@code null} off JBR — {@link org.rbxslicer.shell.MainWindow} keeps the system title bar there. */
	private final CustomTitleBar titleBar;

	/** Shows the native About dialog — {@code CMD_SHOW_ABOUT}'s win/linux entry point (macOS's
	 *  app-menu About reaches {@code MainWindow#showAbout} directly, bypassing the bridge). */
	private final Runnable showAboutAction;

	private final MaterialLibraryManager materialLibraryManager;
	private final PrintHeadLibraryManager printHeadLibraryManager;
	private final ModelLibraryManager modelLibraryManager;
	private final ModelLibraryRegistryStore modelLibraryRegistryStore;
	private final PrinterPanelCoordinator printerPanelCoordinator;
	private final PrinterDiscoveryCoordinator printerDiscoveryCoordinator;
	private final ProjectCoordinator projectCoordinator;
	private final MonitorCoordinator monitorCoordinator;
	private final PrintJobCoordinator printJobCoordinator;
	private final NotificationCoordinator notificationCoordinator;
	private final SettingsStore settingsStore;

	/** Serialises all material reads and writes onto one thread (see class Javadoc). Daemon, so a
	 *  missed {@link #dispose()} can never wedge JVM exit. */
	private final ExecutorService materialIo =
		Executors.newSingleThreadExecutor(r -> {
			Thread t = new Thread(r, "material-io");
			t.setDaemon(true);
			return t;
		});

	/** Serialises all model library reads and writes onto one thread (see class Javadoc). */
	private final ExecutorService modelIo =
		Executors.newSingleThreadExecutor(r -> {
			Thread t = new Thread(r, "model-io");
			t.setDaemon(true);
			return t;
		});

	/** Serialises all printer-discovery command handling onto one thread, same principle as
	 *  {@link #materialIo}/{@link #modelIo} — {@link PrinterDiscoveryCoordinator}'s own methods are
	 *  not otherwise synchronized against each other. */
	private final ExecutorService printerIo =
		Executors.newSingleThreadExecutor(r -> {
			Thread t = new Thread(r, "printer-io");
			t.setDaemon(true);
			return t;
		});

	/**
	 * One thread per model import, so tessellating a STEP file holds up neither {@link #printerIo} —
	 * printer commands queue there — nor other imports. Only the reading runs here: the project is
	 * still changed from {@link #printerIo}.
	 */
	private final ExecutorService modelImport =
		Executors.newThreadPerTaskExecutor(Thread.ofPlatform().daemon().name("model-import-", 1).factory());

	/** Preview meshes of STEP library models, tessellated on {@link #modelImport}. */
	private final LibraryPreviews libraryPreviews;

	/**
	 * Set once {@link org.rbxslicer.shell.MainWindow} builds the menu (Rule M-3). One
	 * {@link Action} per command id, shared between mac's real {@code JMenuItem}s (which stay in
	 * sync with an {@code Action}'s enabled state automatically) and win/linux's accelerator-only
	 * {@code WHEN_IN_FOCUSED_WINDOW} bindings — see {@code MenuBarFactory}.
	 */
	private volatile Map<String, Action> menuItems = Map.of();

	public AppBridge(Frame ownerFrame, BrowserPanel browserPanel, CustomTitleBar titleBar,
		Runnable showAboutAction, MaterialLibraryManager materialLibraryManager,
		PrintHeadLibraryManager printHeadLibraryManager, ModelLibraryManager modelLibraryManager,
		ModelLibraryRegistryStore modelLibraryRegistryStore,
		PrinterPanelCoordinator printerPanelCoordinator, PrinterDiscoveryCoordinator printerDiscoveryCoordinator,
		ProjectCoordinator projectCoordinator, MonitorCoordinator monitorCoordinator,
		PrintJobCoordinator printJobCoordinator, NotificationCoordinator notificationCoordinator,
		SettingsStore settingsStore)
	{
		this.ownerFrame = ownerFrame;
		this.browserPanel = browserPanel;
		this.titleBar = titleBar;
		this.showAboutAction = showAboutAction;
		this.materialLibraryManager = materialLibraryManager;
		this.printHeadLibraryManager = printHeadLibraryManager;
		this.modelLibraryManager = modelLibraryManager;
		this.libraryPreviews = new LibraryPreviews(modelLibraryManager, modelIo, modelImport);
		this.modelLibraryRegistryStore = modelLibraryRegistryStore;
		this.printerPanelCoordinator = printerPanelCoordinator;
		this.printerDiscoveryCoordinator = printerDiscoveryCoordinator;
		this.projectCoordinator = projectCoordinator;
		this.monitorCoordinator = monitorCoordinator;
		this.printJobCoordinator = printJobCoordinator;
		this.notificationCoordinator = notificationCoordinator;
		this.settingsStore = settingsStore;
	}

	/** Shuts down the material-io, model-io, printer-io and model-import threads. Call on shell close (Rule J-5),
	 *  alongside the browser panel and CEF app disposal in {@code MainWindow.onClose()}. */
	public void dispose()
	{
		materialIo.shutdown();
		modelIo.shutdown();
		printerIo.shutdown();
		modelImport.shutdownNow(); // interrupts a running tessellation, which kills its helper
	}

	/** Wires the built menu items so {@link #handleSetMenuState} can enable/disable them. */
	public void setMenuItems(Map<String, Action> menuItems)
	{
		this.menuItems = menuItems;
	}

	/** For {@link ModelMeshResourceHandler}; used on the {@code model-io} thread only. */
	LibraryPreviews libraryPreviews()
	{
		return libraryPreviews;
	}

	/**
	 * Runs {@code task} on the same {@code model-io} thread every model-library read and write
	 * above already serialises through (see class Javadoc). {@link ModelMeshResourceHandler} uses
	 * this rather than owning a second executor — a second executor would defeat the serialisation
	 * {@link ModelLibraryManager}'s not-thread-safe-at-all contract requires.
	 */
	<T> Future<T> submitModelRead(Callable<T> task)
	{
		return modelIo.submit(task);
	}

	// -------------------------------------------------------------------------
	// CefMessageRouterHandlerAdapter
	// -------------------------------------------------------------------------

	@Override
	public boolean onQuery(CefBrowser browser, CefFrame frame, long queryId,
		String request, boolean persistent, CefQueryCallback callback)
	{
		try
		{
			JsonNode msg = MAPPER.readTree(request);
			String command = msg.get("command").asText();
			LOGGER.debug("Bridge command: {}", command);

			switch (command)
			{
				case BridgeContract.CMD_HANDSHAKE -> handleHandshake(msg, callback);
				case BridgeContract.CMD_GET_APP_STATE -> handleGetAppState(msg, callback);
				case BridgeContract.CMD_SET_MENU_STATE -> handleSetMenuState(msg, callback);
				case BridgeContract.CMD_REQUEST_QUIT -> handleRequestQuit(msg, callback);
				case BridgeContract.CMD_SHOW_ABOUT -> handleShowAbout(msg, callback);
				case BridgeContract.CMD_EDIT -> handleEdit(msg, callback);
				case BridgeContract.CMD_GET_TITLE_BAR -> handleGetTitleBar(msg, callback);
				case BridgeContract.CMD_SET_TITLE_BAR_HOTSPOTS -> handleSetTitleBarHotspots(msg, callback);
				case BridgeContract.CMD_SET_WINDOW_BACKGROUND -> handleSetWindowBackground(msg, callback);
				case BridgeContract.CMD_GET_PRINT_HEADS -> handleGetPrintHeads(msg, callback);
				case BridgeContract.CMD_GET_MATERIALS -> handleGetMaterials(msg, callback);
				case BridgeContract.CMD_SAVE_MATERIAL -> handleSaveMaterial(msg, callback);
				case BridgeContract.CMD_DELETE_MATERIAL -> handleDeleteMaterial(msg, callback);
				case BridgeContract.CMD_GET_MATERIAL_TYPES -> handleGetMaterialTypes(msg, callback);
				case BridgeContract.CMD_ADD_MATERIAL -> handleAddMaterial(msg, callback);
				case BridgeContract.CMD_SET_FAVOURITE -> handleSetFavourite(msg, callback);
				case BridgeContract.CMD_GET_MODEL_LIBRARIES -> handleGetModelLibraries(msg, callback);
				case BridgeContract.CMD_SET_MODEL_FAVOURITE -> handleSetModelFavourite(msg, callback);
				case BridgeContract.CMD_SAVE_MODEL -> handleSaveModel(msg, callback);
				case BridgeContract.CMD_SAVE_LIBRARY -> handleSaveLibrary(msg, callback);
				case BridgeContract.CMD_CLOSE_LIBRARY -> handleCloseLibrary(msg, callback);
				case BridgeContract.CMD_REVEAL_LIBRARY -> handleRevealLibrary(msg, callback);
				case BridgeContract.CMD_OPEN_LIBRARY -> handleOpenLibrary(msg, callback);
				case BridgeContract.CMD_CREATE_LIBRARY -> handleCreateLibrary(msg, callback);
				case BridgeContract.CMD_ADD_MODEL -> handleAddModel(msg, callback);
				case BridgeContract.CMD_SAVE_MODEL_THUMBNAIL -> handleSaveModelThumbnail(msg, callback);
				case BridgeContract.CMD_GET_LIBRARY_PREFERENCES -> handleGetLibraryPreferences(msg, callback);
				case BridgeContract.CMD_SET_LIBRARY_PREFERENCE -> handleSetLibraryPreference(msg, callback);
				case BridgeContract.CMD_OPEN_EXTERNAL_URL -> handleOpenExternalUrl(msg, callback);
				case BridgeContract.CMD_START_PRINTER_DISCOVERY -> handleStartPrinterDiscovery(msg, callback);
				case BridgeContract.CMD_STOP_PRINTER_DISCOVERY -> handleStopPrinterDiscovery(msg, callback);
				case BridgeContract.CMD_PAIR_ROOT -> handlePairRoot(msg, callback);
				case BridgeContract.CMD_PROBE_ROOT -> handleProbeRoot(msg, callback);
				case BridgeContract.CMD_ADD_NETWORK_PRINTER -> handleAddNetworkPrinter(msg, callback);
				case BridgeContract.CMD_ADD_VIRTUAL_PRINTER -> handleAddVirtualPrinter(msg, callback);
				case BridgeContract.CMD_SET_ACTIVE_PRINTER -> handleSetActivePrinter(msg, callback);
				case BridgeContract.CMD_REMOVE_PRINTER -> handleRemovePrinter(msg, callback);
				case BridgeContract.CMD_CLOSE_PROJECT -> handleCloseProject(msg, callback);
				case BridgeContract.CMD_CREATE_PROJECT -> handleCreateProject(msg, callback);
				case BridgeContract.CMD_OPEN_PROJECT -> handleOpenProject(msg, callback);
				case BridgeContract.CMD_SET_ACTIVE_PROJECT -> handleSetActiveProject(msg, callback);
				case BridgeContract.CMD_SET_PRINT_PROFILE -> handleSetPrintProfile(msg, callback);
				case BridgeContract.CMD_SET_PRINT_SETTINGS -> handleSetPrintSettings(msg, callback);
				case BridgeContract.CMD_ADD_PROJECT_MODEL_FROM_FILE -> handleAddProjectModelFromFile(callback);
				case BridgeContract.CMD_SET_PROJECT_MODEL_EXTRUDER -> handleSetProjectModelExtruder(msg, callback);
				case BridgeContract.CMD_GROUP_PROJECT_MODELS -> handleGroupProjectModels(msg, callback);
				case BridgeContract.CMD_SET_PROJECT_MODEL_SCALE -> handleSetProjectModelScale(msg, callback);
				case BridgeContract.CMD_ARRANGE_PROJECT -> handleArrangeProject(callback);
				case BridgeContract.CMD_GET_ARRANGE_PREFERENCES -> handleGetArrangePreferences(callback);
				case BridgeContract.CMD_SET_ARRANGE_PREFERENCE -> handleSetArrangePreference(msg, callback);
				case BridgeContract.CMD_GET_APPEARANCE_PREFERENCES -> handleGetAppearancePreferences(callback);
				case BridgeContract.CMD_SET_APPEARANCE_PREFERENCE -> handleSetAppearancePreference(msg, callback);
				case BridgeContract.CMD_GET_NOTIFICATION_PREFERENCES -> handleGetNotificationPreferences(callback);
				case BridgeContract.CMD_SET_NOTIFICATION_PREFERENCE -> handleSetNotificationPreference(msg, callback);
				case BridgeContract.CMD_DISMISS_NOTIFICATION -> handleDismissNotification(msg, callback);
				case BridgeContract.CMD_CLEAR_NOTIFICATIONS -> handleClearNotifications(callback);
				case BridgeContract.CMD_MARK_NOTIFICATIONS_SEEN -> handleMarkNotificationsSeen(callback);
				case BridgeContract.CMD_REMOVE_PROJECT_MODEL -> handleRemoveProjectModel(msg, callback);
				case BridgeContract.CMD_UNGROUP_PROJECT_MODEL -> handleUngroupProjectModel(msg, callback);
				case BridgeContract.CMD_SET_PROJECT_GROUP_LOCKED -> handleSetProjectGroupLocked(msg, callback);
				case BridgeContract.CMD_UNDO_PROJECT -> handleUndoRedoProject(true, callback);
				case BridgeContract.CMD_REDO_PROJECT -> handleUndoRedoProject(false, callback);
				case BridgeContract.CMD_COPY_PROJECT_MODEL -> handleCopyProjectModel(msg, callback);
				case BridgeContract.CMD_PASTE_PROJECT_MODEL -> handlePasteProjectModel(callback);
				case BridgeContract.CMD_SET_PROJECT_MODEL_PLACEMENT -> handleSetProjectModelPlacement(msg, callback);
				case BridgeContract.CMD_SLICE_PROJECT -> handleSliceProject(msg, callback);
				case BridgeContract.CMD_CANCEL_SLICE -> handleCancelSlice(msg, callback);
				case BridgeContract.CMD_SEND_TO_PRINTER -> handleSendToPrinter(msg, callback);
				case BridgeContract.CMD_EXPORT_GCODE -> handleExportGcode(msg, callback);
				case BridgeContract.CMD_PAUSE_PRINT -> handlePausePrint(callback);
				case BridgeContract.CMD_RESUME_PRINT -> handleResumePrint(callback);
				case BridgeContract.CMD_CANCEL_PRINT -> handleCancelPrint(callback);
				case BridgeContract.CMD_GET_SLICE_PREVIEW -> handleGetSlicePreview(msg, callback);
				case BridgeContract.CMD_GET_PRINT_JOB_PREVIEW -> handleGetPrintJobPreview(msg, callback);
				case BridgeContract.CMD_ADD_LIBRARY_MODEL_TO_PROJECT -> handleAddLibraryModelToProject(msg, callback);
				case BridgeContract.CMD_ADD_PROJECT_MODEL_TO_LIBRARY -> handleAddProjectModelToLibrary(msg, callback);
				case BridgeContract.CMD_START_PRINTER_DETAIL -> handleStartPrinterDetail(msg, callback);
				case BridgeContract.CMD_STOP_PRINTER_DETAIL -> handleStopPrinterDetail(msg, callback);
				case BridgeContract.CMD_START_CAMERA_FEED -> handleStartCameraFeed(callback);
				case BridgeContract.CMD_STOP_CAMERA_FEED -> handleStopCameraFeed(callback);
				case BridgeContract.CMD_SET_CHAMBER_LIGHT -> handleSetChamberLight(msg, callback);
				case BridgeContract.CMD_SET_HEAD_LIGHT -> handleSetHeadLight(msg, callback);
				case BridgeContract.CMD_HOME_ALL -> handleHomeAll(callback);
				case BridgeContract.CMD_HOME_AXIS -> handleHomeAxis(msg, callback);
				case BridgeContract.CMD_JOG_AXIS -> handleJogAxis(msg, callback);
				case BridgeContract.CMD_SET_HEATER_TARGET -> handleSetHeaterTarget(msg, callback);
				case BridgeContract.CMD_SET_HEATER_ON -> handleSetHeaterOn(msg, callback);
				case BridgeContract.CMD_EJECT_FILAMENT -> handleEjectFilament(msg, callback);
				case BridgeContract.CMD_REMOVE_HEAD -> handleRemoveHead(callback);
				case BridgeContract.CMD_SET_VIRTUAL_HEAD -> handleSetVirtualHead(msg, callback);
				case BridgeContract.CMD_SET_VIRTUAL_REEL -> handleSetVirtualReel(msg, callback);
				case BridgeContract.CMD_GET_PRINTING_PREFERENCES -> handleGetPrintingPreferences(callback);
				case BridgeContract.CMD_SET_PRINTING_PREFERENCE -> handleSetPrintingPreference(msg, callback);
				default ->
				{
					LOGGER.warn("Unknown bridge command rejected: {}", command);
					callback.failure(404, "Unknown command: " + command);
				}
			}
		}
		catch (Exception e)
		{
			LOGGER.error("Bridge error processing request: {}", request, e);
			callback.failure(500, e.getMessage());
		}

		return true; // we handled (or will handle) this query
	}

	// -------------------------------------------------------------------------
	// Handlers — each takes parsed JSON + callback; testable independently
	// -------------------------------------------------------------------------

	/**
	 * Handshake: UI sends its bridge version; Java responds with its own and
	 * whether they match. On mismatch the UI shows a fatal error (Rule B-7).
	 */
	public void handleHandshake(JsonNode msg, CefQueryCallback callback)
	{
		int uiVersion = msg.path("version").asInt(-1);
		boolean ok = uiVersion == BridgeContract.VERSION;

		if (!ok)
			LOGGER.warn("Bridge version mismatch: ui={} java={}", uiVersion, BridgeContract.VERSION);
		else
			LOGGER.info("Bridge handshake OK (version={})", BridgeContract.VERSION);

		logGpu(msg.path("gpu"));

		ObjectNode response = MAPPER.createObjectNode()
			.put("ok", ok)
			.put("javaVersion", BridgeContract.VERSION)
			.put("platform", platformName())
			.put("theme", settingsStore.getTheme());
		// macOS's screen menu bar handles accelerators itself; sending them there would double-fire.
		response.set("accelerators", "mac".equals(platformName()) ? MAPPER.createArrayNode()
			: acceleratorsJson(menuItems));
		callback.success(response.toString());

		// PUSH_OPEN_FILES has a receiver now; deliver any files the OS handed us before the page was up
		if (ok)
			browserPanel.bridgeReady();
	}

	/**
	 * The menu actions' keyboard bindings, for the page to listen for (Rule M-2): the windowed browser owns
	 * key focus, so a key press on it never reaches Swing's key bindings. Java stays the single place the
	 * bindings are defined. Only letter, digit and comma keys exist today; any other is left out with a warning.
	 *
	 * @param items the menu actions by command id
	 * @return one {@code {id, key, ctrl, shift, alt, meta}} object per action that has an accelerator
	 */
	static ArrayNode acceleratorsJson(Map<String, Action> items)
	{
		ArrayNode table = MAPPER.createArrayNode();
		for (Map.Entry<String, Action> entry : items.entrySet())
		{
			KeyStroke accelerator = (KeyStroke) entry.getValue().getValue(Action.ACCELERATOR_KEY);
			if (accelerator == null)
				continue;

			int code = accelerator.getKeyCode();
			String key;
			if ((code >= KeyEvent.VK_A && code <= KeyEvent.VK_Z) || (code >= KeyEvent.VK_0 && code <= KeyEvent.VK_9))
				key = String.valueOf((char) code);
			else if (code == KeyEvent.VK_COMMA)
				key = ",";
			else
			{
				LOGGER.warn("Accelerator for '{}' uses a key the page cannot match: {}", entry.getKey(), accelerator);
				continue;
			}

			int modifiers = accelerator.getModifiers();
			table.add(MAPPER.createObjectNode()
				.put("id", entry.getKey())
				.put("key", key)
				.put("ctrl", (modifiers & InputEvent.CTRL_DOWN_MASK) != 0)
				.put("shift", (modifiers & InputEvent.SHIFT_DOWN_MASK) != 0)
				.put("alt", (modifiers & InputEvent.ALT_DOWN_MASK) != 0)
				.put("meta", (modifiers & InputEvent.META_DOWN_MASK) != 0));
		}
		return table;
	}

	/**
	 * Logs the WebGL renderer the page reported in its handshake, which tells you whether CEF is
	 * GPU accelerated. Chromium falls back to software rendering (SwiftShader, llvmpipe) without
	 * any error, for example after the GPU process crashes, so that case is logged as a warning.
	 */
	private static void logGpu(JsonNode gpu)
	{
		if (!gpu.isObject())
		{
			LOGGER.warn("GPU: WebGL unavailable, 3D views will not render");
			return;
		}

		String renderer = gpu.path("renderer").asText("");
		String vendor = gpu.path("vendor").asText("");
		String lower = renderer.toLowerCase(java.util.Locale.ROOT);
		if (lower.contains("swiftshader") || lower.contains("llvmpipe") || lower.contains("software"))
			LOGGER.warn("GPU: software rendering, renderer={} vendor={}", renderer, vendor);
		else
			LOGGER.info("GPU: renderer={} vendor={}", renderer, vendor);
	}

	/**
	 * Which chrome strategy is in play (Rule J-10): {@code "mac"} has the page under the title bar
	 * and a screen menu bar; on {@code "windows"}/{@code "linux"} the shell draws the title bar strip
	 * and its menus.
	 */
	private static boolean isMac()
	{
		return "mac".equals(platformName());
	}

	private static String platformName()
	{
		String osName = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
		if (osName.contains("mac"))
			return "mac";
		if (osName.contains("win"))
			return "windows";
		return "linux";
	}

	/**
	 * Returns the application state snapshot — the hydration path for everything
	 * {@link BridgeContract#PUSH_STATE_UPDATE} pushes afterward (Rule B-6). {@code printers},
	 * {@code discovery}, and {@code printerModels} are all read directly, not via {@code printerIo}:
	 * {@link PrinterPanelCoordinator#printersArrayJson}/{@link PrinterDiscoveryCoordinator#discoveryStateJson}/
	 * {@link PrinterDiscoveryCoordinator#printerModelsJson} only read
	 * {@link org.rbxslicer.printer.manager.PrinterSubsystem}'s already-thread-safe live view (and for
	 * {@code printerModels}, an immutable set loaded once at startup), so there is nothing to
	 * serialise against on the handshake path. Including {@code discovery} here means the Add
	 * Printer modal renders real state if opened before the first scan tick, rather than the JS
	 * default fallback; {@code printerModels} is never pushed afterward since it never changes.
	 * {@code printSettingSpecs} ({@link PrintSettings#specsJson}, the Advanced print settings
	 * dialog's per-setting type/range/choices) is likewise a static table, hydrated here only.
	 * {@code activePrinterId} is a plain synchronized read of {@link PrinterPanelCoordinator}'s own
	 * field — safe to call straight from this thread. {@code projects} is read via
	 * {@link ProjectCoordinator#projectsArrayJson()}, which itself serialises the underlying
	 * {@code ProjectManager} read onto the active project's own thread — so, like the other
	 * fields here, it's also safe to call directly rather than dispatching this whole handshake
	 * through {@code printerIo}.
	 */
	public void handleGetAppState(JsonNode msg, CefQueryCallback callback)
	{
		try
		{
			ObjectNode state = MAPPER.createObjectNode()
				.put("status", "idle")
				.put("version", BridgeContract.VERSION);
			state.set("printers", printerPanelCoordinator.printersArrayJson());
			state.put("activePrinterId", printerPanelCoordinator.activePrinterId());
			state.set("projects", projectCoordinator.projectsArrayJson());
			state.set("printProfiles", projectCoordinator.printProfilesJson());
			state.set("projectModels", projectCoordinator.projectModelsJson());
			state.set("sliceStatus", projectCoordinator.sliceStatusJson());
			state.set("projectUndo", projectCoordinator.projectUndoJson());
			state.set("slices", projectCoordinator.slicesJson());
			state.set("printJobs", printJobCoordinator.printJobsJson());
			state.set("notifications", notificationCoordinator.notificationsJson());
			state.set("discovery", printerDiscoveryCoordinator.discoveryStateJson());
			state.set("printerModels", printerDiscoveryCoordinator.printerModelsJson());
			state.set("printSettingSpecs", PrintSettings.specsJson(MAPPER));
			callback.success(state.toString());
		}
		catch (Exception e)
		{
			LOGGER.error("getAppState failed", e);
			callback.failure(500, String.valueOf(e.getMessage()));
		}
	}

	/**
	 * Updates menu item enabled state from JS (Rule M-3).
	 * The {@code state} object maps command IDs to booleans.
	 */
	public void handleSetMenuState(JsonNode msg, CefQueryCallback callback)
	{
		JsonNode state = msg.path("state");
		LOGGER.debug("setMenuState: {}", state);
		SwingUtilities.invokeLater(() -> state.properties().forEach(entry -> {
			Action item = menuItems.get(entry.getKey());
			if (item != null)
				item.setEnabled(entry.getValue().asBoolean(true));
			else
				LOGGER.warn("setMenuState: unknown command id '{}'", entry.getKey());
		}));
		callback.success("{}");
	}

	/**
	 * Requests the same window close as clicking the frame's close button — see
	 * {@link BridgeContract#CMD_REQUEST_QUIT}. Dispatches the identical {@code WINDOW_CLOSING}
	 * event {@link org.rbxslicer.shell.MainWindow#requestClose} uses, so this and a real close-box
	 * click run through exactly one close path.
	 */
	public void handleRequestQuit(JsonNode msg, CefQueryCallback callback)
	{
		LOGGER.debug("Quit requested from JS menu bar");
		SwingUtilities.invokeLater(() ->
			ownerFrame.dispatchEvent(new java.awt.event.WindowEvent(
				ownerFrame, java.awt.event.WindowEvent.WINDOW_CLOSING)));
		callback.success("{}");
	}

	/**
	 * Shows the native About dialog — see {@link BridgeContract#CMD_SHOW_ABOUT}. Only reachable on
	 * win/linux (the Lit menu bar's "About rbxslicer" item); macOS's app-menu About calls
	 * {@link org.rbxslicer.shell.MainWindow#showAbout} directly, bypassing the bridge entirely.
	 */
	public void handleShowAbout(JsonNode msg, CefQueryCallback callback)
	{
		LOGGER.debug("About requested from JS menu bar");
		SwingUtilities.invokeLater(showAboutAction);
		callback.success("{}");
	}

	/** Runs a native editing command on the browser's focused frame (win/linux Edit menu items). */
	public void handleEdit(JsonNode msg, CefQueryCallback callback)
	{
		String op = msg.path("op").asText("");
		if (!BridgeContract.EDIT_OPS.contains(op))
		{
			callback.failure(400, "Unknown edit op: " + op);
			return;
		}
		browserPanel.edit(op);
		callback.success("{}");
	}

	/**
	 * Returns the current custom title bar metrics (Rule J-1's full-bleed layout — see
	 * {@code MainWindow}), or {@code supported=false} off JBR.
	 */
	public void handleGetTitleBar(JsonNode msg, CefQueryCallback callback)
	{
		callback.success(titleBarStateJson());
	}

	/** Matches the native window to the page's chrome. See {@link BridgeContract#CMD_SET_WINDOW_BACKGROUND}. */
	public void handleSetWindowBackground(JsonNode msg, CefQueryCallback callback)
	{
		try
		{
			settingsStore.setWindowBackground(msg.path("colour").asText());
		}
		catch (IllegalArgumentException e)
		{
			callback.failure(400, e.getMessage());
			return;
		}
		browserPanel.setWindowBackground(Color.decode(settingsStore.getWindowBackground()));
		ChromePalette palette = ChromePalette.parse(msg.path("palette"));
		if (palette != null)
		{
			settingsStore.setChromePalette(palette.toJson());
			browserPanel.applyChromePalette(palette);
		}
		callback.success("{}");
	}

	/** Records where the page's clickable parts in the title bar strip are. See {@link BridgeContract#CMD_SET_TITLE_BAR_HOTSPOTS}. */
	public void handleSetTitleBarHotspots(JsonNode msg, CefQueryCallback callback)
	{
		JsonNode array = msg.path("hotspots");
		if (!array.isArray())
		{
			callback.failure(400, "'hotspots' must be an array");
			return;
		}
		List<TitleBarHotspots.Hotspot> hotspots = new ArrayList<>();
		for (JsonNode h : array)
		{
			String id = h.path("id").asText("");
			if (id.isEmpty() || !h.path("x").isNumber() || !h.path("y").isNumber()
				|| !h.path("width").isNumber() || !h.path("height").isNumber())
			{
				callback.failure(400, "each hotspot needs an 'id' and numeric 'x', 'y', 'width' and 'height'");
				return;
			}
			hotspots.add(new TitleBarHotspots.Hotspot(id, h.get("x").asDouble(), h.get("y").asDouble(),
				h.get("width").asDouble(), h.get("height").asDouble()));
		}
		browserPanel.setTitleBarHotspots(hotspots);
		callback.success("{}");
	}

	/** Shared with {@link BrowserPanel#pushTitleBarChanged()} so the query response and the push
	 *  event carry the same shape. */
	String titleBarStateJson()
	{
		ObjectNode state = MAPPER.createObjectNode().put("supported", titleBar != null);
		if (titleBar != null)
		{
			state.put("height", titleBar.getHeight())
				.put("leftInset", titleBar.getLeftInset())
				.put("rightInset", titleBar.getRightInset());
		}
		return state.toString();
	}

	/**
	 * Returns the full effective print head library as a flat JSON array of summaries (Rule B-5).
	 * Answered inline on the JCEF callback thread rather than an io executor: the UI never writes
	 * to {@link PrintHeadLibraryManager}, and its reads come from a volatile immutable snapshot, so
	 * there is no ordering to serialise and no I/O to move off the thread.
	 */
	public void handleGetPrintHeads(JsonNode msg, CefQueryCallback callback)
	{
		try
		{
			ArrayNode heads = MAPPER.createArrayNode();
			for (RbxPrintHead head : printHeadLibraryManager.getPrintHeads())
				heads.add(PrintHeadJson.printHeadSummaryJson(head));
			callback.success(heads.toString());
		}
		catch (Exception e)
		{
			LOGGER.error("getPrintHeads failed", e);
			callback.failure(500, String.valueOf(e.getMessage()));
		}
	}

	/**
	 * Returns the full effective material library as a flat JSON array (Rule B-5: Java marshals
	 * the data; the UI does its own search/faceting over the returned set). Runs on the
	 * material-io thread, same as the writes below (see class Javadoc).
	 */
	public void handleGetMaterials(JsonNode msg, CefQueryCallback callback)
	{
		materialIo.submit(() -> {
			try
			{
				callback.success(materialsArrayJson());
			}
			catch (Exception e)
			{
				LOGGER.error("getMaterials failed", e);
				callback.failure(500, String.valueOf(e.getMessage()));
			}
		});
	}

	/**
	 * Persists an edit to one material. See {@link BridgeContract#CMD_SAVE_MATERIAL}. The id is
	 * only ever used as a lookup key into the effective library (Rule S-3 applied to command
	 * arguments) — it is never used to build a filesystem path itself, and
	 * {@link MaterialJson#requireSafeId} rejects an implausible shape as a second layer.
	 */
	public void handleSaveMaterial(JsonNode msg, CefQueryCallback callback)
	{
		String id = msg.path("id").asText(null);
		JsonNode patch = msg.path("patch");
		materialIo.submit(() -> {
			try
			{
				MaterialJson.requireSafeId(id);
				MaterialEntry existing = materialLibraryManager.findEntryById(id)
					.orElseThrow(() -> new NoSuchElementException("Unknown material: " + id));
				RbxMaterial merged = MaterialJson.applyPatch(existing.getMaterial(), patch);
				MaterialJson.validate(merged);
				materialLibraryManager.saveUserMaterial(merged);
				callback.success(materialsArrayJson());
			}
			catch (NoSuchElementException e)
			{
				callback.failure(404, e.getMessage());
			}
			catch (IllegalArgumentException e)
			{
				callback.failure(400, e.getMessage());
			}
			catch (IllegalStateException e)
			{
				callback.failure(409, e.getMessage());
			}
			catch (Exception e)
			{
				LOGGER.error("saveMaterial failed for id '{}'", id, e);
				callback.failure(500, String.valueOf(e.getMessage()));
			}
		});
	}

	/**
	 * Deletes the user file behind one material — a reset for an {@code OVERRIDDEN} entry, a
	 * removal for a {@code USER} one. See {@link BridgeContract#CMD_DELETE_MATERIAL}.
	 */
	public void handleDeleteMaterial(JsonNode msg, CefQueryCallback callback)
	{
		String id = msg.path("id").asText(null);
		materialIo.submit(() -> {
			try
			{
				MaterialJson.requireSafeId(id);
				if (materialLibraryManager.findEntryById(id).isEmpty())
					throw new NoSuchElementException("Unknown material: " + id);
				materialLibraryManager.deleteUserMaterial(id);
				callback.success(materialsArrayJson());
			}
			catch (NoSuchElementException e)
			{
				callback.failure(404, e.getMessage());
			}
			catch (IllegalArgumentException e)
			{
				callback.failure(400, e.getMessage());
			}
			catch (IllegalStateException e)
			{
				callback.failure(409, e.getMessage());
			}
			catch (Exception e)
			{
				LOGGER.error("deleteMaterial failed for id '{}'", id, e);
				callback.failure(500, String.valueOf(e.getMessage()));
			}
		});
	}

	/**
	 * Returns every {@link MaterialType} the library recognises, as {@code {code, name}} pairs —
	 * see {@link BridgeContract#CMD_GET_MATERIAL_TYPES}. Pure/static, so unlike the material reads
	 * and writes above this needs neither the material-io thread nor Swing's EDT.
	 */
	public void handleGetMaterialTypes(JsonNode msg, CefQueryCallback callback)
	{
		ArrayNode types = MAPPER.createArrayNode();
		for (MaterialType type : MaterialType.values())
			types.add(MaterialJson.materialTypeJson(type));
		callback.success(types.toString());
	}

	/**
	 * Creates a new user-only material. See {@link BridgeContract#CMD_ADD_MATERIAL}. The id is
	 * minted by {@link MaterialLibraryManager#newMaterial}, not the request; the patch is merged
	 * onto that blank draft by the same {@link MaterialJson#applyPatch}/{@link MaterialJson#validate}
	 * pair a save uses, so a create and an edit are checked identically before either ever reaches
	 * disk.
	 */
	public void handleAddMaterial(JsonNode msg, CefQueryCallback callback)
	{
		String materialCode = msg.path("materialCode").asText(null);
		JsonNode patch = msg.path("patch");
		materialIo.submit(() -> {
			try
			{
				MaterialType type = MaterialJson.requireMaterialCode(materialCode);
				RbxMaterial candidate =
					MaterialJson.applyPatch(materialLibraryManager.newMaterial(type), patch);
				MaterialJson.validate(candidate);
				materialLibraryManager.saveUserMaterial(candidate);

				ObjectNode response = MAPPER.createObjectNode();
				response.put("id", candidate.getId());
				response.set("materials", materialsArray());
				callback.success(response.toString());
			}
			catch (IllegalArgumentException e)
			{
				callback.failure(400, e.getMessage());
			}
			catch (IllegalStateException e)
			{
				callback.failure(409, e.getMessage());
			}
			catch (Exception e)
			{
				LOGGER.error("addMaterial failed for type '{}'", materialCode, e);
				callback.failure(500, String.valueOf(e.getMessage()));
			}
		});
	}

	/**
	 * Favourites or unfavourites one material — a per-user preference persisted outside the
	 * {@code .rbxmaterial} file, never material file content (Rule P-2). See
	 * {@link BridgeContract#CMD_SET_FAVOURITE}. Runs on the material-io thread alongside the other
	 * material writes/reads so a subsequent {@code getMaterials} observes it (see class Javadoc).
	 * {@link MaterialLibraryManager#setFavourite}'s {@code boolean} result (whether the state
	 * actually changed) is deliberately ignored — re-favouriting an already-favourited id is a
	 * successful no-op, not a conflict, and this handler always responds with the refreshed array.
	 */
	public void handleSetFavourite(JsonNode msg, CefQueryCallback callback)
	{
		String id = msg.path("id").asText(null);
		boolean favourite = msg.path("favourite").asBoolean(false);
		materialIo.submit(() -> {
			try
			{
				MaterialJson.requireSafeId(id);
				if (materialLibraryManager.findEntryById(id).isEmpty())
					throw new NoSuchElementException("Unknown material: " + id);
				materialLibraryManager.setFavourite(id, favourite);
				callback.success(materialsArrayJson());
			}
			catch (NoSuchElementException e)
			{
				callback.failure(404, e.getMessage());
			}
			catch (IllegalArgumentException e)
			{
				callback.failure(400, e.getMessage());
			}
			catch (IllegalStateException e)
			{
				callback.failure(409, e.getMessage());
			}
			catch (Exception e)
			{
				LOGGER.error("setFavourite failed for id '{}'", id, e);
				callback.failure(500, String.valueOf(e.getMessage()));
			}
		});
	}

	/** The full effective library, marshalled the same way for a plain read and after a write. */
	private String materialsArrayJson()
	{
		return materialsArray().toString();
	}

	/** {@link #materialsArrayJson()}, unserialized — lets {@link #handleAddMaterial} embed it as
	 *  one field of a larger response object instead of the whole response body. */
	private ArrayNode materialsArray()
	{
		ArrayNode materials = MAPPER.createArrayNode();
		for (MaterialEntry entry : materialLibraryManager.getEntries())
			materials.add(MaterialJson.materialSummaryJson(entry,
				materialLibraryManager.isFavourite(entry.getMaterial().getId())));
		return materials;
	}

	// -------------------------------------------------------------------------
	// Model library
	// -------------------------------------------------------------------------

	/**
	 * Returns every open model library plus every model across all of them, flattened into one
	 * {@code ModelLibraryState} (Rule B-5). Runs on the model-io thread, same as the writes below
	 * (see class Javadoc).
	 */
	public void handleGetModelLibraries(JsonNode msg, CefQueryCallback callback)
	{
		modelIo.submit(() -> {
			try
			{
				callback.success(modelLibraryStateJson());
			}
			catch (Exception e)
			{
				LOGGER.error("getModelLibraries failed", e);
				callback.failure(500, String.valueOf(e.getMessage()));
			}
		});
	}

	/**
	 * Favourites or unfavourites one model. See {@link BridgeContract#CMD_SET_MODEL_FAVOURITE}.
	 * {@link ModelLibraryManager#setFavourite}'s {@code boolean} result (whether the state
	 * actually changed) is deliberately ignored, matching {@link #handleSetFavourite} — a
	 * re-favourite is a successful no-op, not a conflict.
	 */
	public void handleSetModelFavourite(JsonNode msg, CefQueryCallback callback)
	{
		String libraryId = msg.path("libraryId").asText(null);
		String modelId = msg.path("modelId").asText(null);
		boolean favourite = msg.path("favourite").asBoolean(false);
		modelIo.submit(() -> {
			try
			{
				ModelJson.requireSafeModelId(modelId);
				if (modelLibraryManager.findById(libraryId, modelId).isEmpty())
					throw new NoSuchElementException("Unknown model: " + libraryId + "/" + modelId);
				modelLibraryManager.setFavourite(libraryId, modelId, favourite);
				callback.success(modelLibraryStateJson());
			}
			catch (NoSuchElementException e)
			{
				callback.failure(404, e.getMessage());
			}
			catch (IllegalArgumentException e)
			{
				callback.failure(400, e.getMessage());
			}
			catch (Exception e)
			{
				LOGGER.error("setModelFavourite failed for '{}/{}'", libraryId, modelId, e);
				callback.failure(500, String.valueOf(e.getMessage()));
			}
		});
	}

	/**
	 * Persists an edit to one model's catalog metadata. See {@link BridgeContract#CMD_SAVE_MODEL}.
	 * The owning library must be resolved first — unlike material, this mutator lives on
	 * {@link ModelLibrary}, not the manager.
	 */
	public void handleSaveModel(JsonNode msg, CefQueryCallback callback)
	{
		String libraryId = msg.path("libraryId").asText(null);
		String modelId = msg.path("modelId").asText(null);
		JsonNode patch = msg.path("patch");
		modelIo.submit(() -> {
			try
			{
				ModelJson.requireSafeModelId(modelId);
				ModelLibrary library = modelLibraryManager.findLibrary(libraryId)
					.orElseThrow(() -> new NoSuchElementException("Unknown model library: " + libraryId));
				RbxModel existing = library.findById(modelId)
					.orElseThrow(() -> new NoSuchElementException("Unknown model: " + libraryId + "/" + modelId));
				RbxModel merged = ModelJson.applyPatch(existing, patch);
				ModelJson.validate(merged);
				library.updateMetadata(merged.getId(), merged.getDisplayName(), merged.getDescription(),
					merged.getCategories());
				callback.success(modelLibraryStateJson());
			}
			catch (NoSuchElementException e)
			{
				callback.failure(404, e.getMessage());
			}
			catch (IllegalArgumentException e)
			{
				callback.failure(400, e.getMessage());
			}
			catch (IllegalStateException e)
			{
				callback.failure(409, e.getMessage());
			}
			catch (Exception e)
			{
				LOGGER.error("saveModel failed for '{}/{}'", libraryId, modelId, e);
				callback.failure(500, String.valueOf(e.getMessage()));
			}
		});
	}

	/**
	 * Saves a generated PNG snapshot as one model's library thumbnail. See
	 * {@link BridgeContract#CMD_SAVE_MODEL_THUMBNAIL}. Same owning-library resolution shape as
	 * {@link #handleSaveModel}.
	 */
	public void handleSaveModelThumbnail(JsonNode msg, CefQueryCallback callback)
	{
		String libraryId = msg.path("libraryId").asText(null);
		String modelId = msg.path("modelId").asText(null);
		String imageDataUrl = msg.path("imageDataUrl").asText(null);
		modelIo.submit(() -> {
			try
			{
				ModelJson.requireSafeModelId(modelId);
				byte[] pngBytes = ModelJson.decodePngDataUrl(imageDataUrl);
				ModelLibrary library = modelLibraryManager.findLibrary(libraryId)
					.orElseThrow(() -> new NoSuchElementException("Unknown model library: " + libraryId));
				library.saveThumbnail(modelId, pngBytes);
				callback.success(modelLibraryStateJson());
			}
			catch (NoSuchElementException e)
			{
				callback.failure(404, e.getMessage());
			}
			catch (IllegalArgumentException e)
			{
				callback.failure(400, e.getMessage());
			}
			catch (IllegalStateException e)
			{
				callback.failure(409, e.getMessage());
			}
			catch (Exception e)
			{
				LOGGER.error("saveModelThumbnail failed for '{}/{}'", libraryId, modelId, e);
				callback.failure(500, String.valueOf(e.getMessage()));
			}
		});
	}

	/**
	 * Persists an edit to one library's own name/description/colour metadata. See
	 * {@link BridgeContract#CMD_SAVE_LIBRARY}.
	 */
	public void handleSaveLibrary(JsonNode msg, CefQueryCallback callback)
	{
		String libraryId = msg.path("libraryId").asText(null);
		JsonNode patch = msg.path("patch");
		modelIo.submit(() -> {
			try
			{
				ModelLibrary library = modelLibraryManager.findLibrary(libraryId)
					.orElseThrow(() -> new NoSuchElementException("Unknown model library: " + libraryId));
				ModelJson.LibraryEdit edit = ModelJson.applyLibraryPatch(library, patch);
				ModelJson.validateLibrary(edit.name(), edit.colour());
				library.updateLibraryMetadata(edit.name(), edit.description(), edit.colour());
				callback.success(modelLibraryStateJson());
			}
			catch (NoSuchElementException e)
			{
				callback.failure(404, e.getMessage());
			}
			catch (IllegalArgumentException e)
			{
				callback.failure(400, e.getMessage());
			}
			catch (IllegalStateException e)
			{
				callback.failure(409, e.getMessage());
			}
			catch (Exception e)
			{
				LOGGER.error("saveLibrary failed for '{}'", libraryId, e);
				callback.failure(500, String.valueOf(e.getMessage()));
			}
		});
	}

	/**
	 * Closes (ejects) one open library — user or bundled. See {@link BridgeContract#CMD_CLOSE_LIBRARY}.
	 * Ejecting a bundled library persists a "don't reopen this one" preference (see
	 * {@link ModelLibraryManager#closeLibrary}) rather than deleting anything.
	 */
	public void handleCloseLibrary(JsonNode msg, CefQueryCallback callback)
	{
		String libraryId = msg.path("libraryId").asText(null);
		modelIo.submit(() -> {
			try
			{
				modelLibraryManager.findLibrary(libraryId)
					.orElseThrow(() -> new NoSuchElementException("Unknown model library: " + libraryId));
				if (!modelLibraryManager.closeLibrary(libraryId))
					throw new IllegalStateException("Failed to close library: " + libraryId);
				callback.success(modelLibraryStateJson());
			}
			catch (NoSuchElementException e)
			{
				callback.failure(404, e.getMessage());
			}
			catch (IllegalStateException e)
			{
				callback.failure(409, e.getMessage());
			}
			catch (Exception e)
			{
				LOGGER.error("closeLibrary failed for '{}'", libraryId, e);
				callback.failure(500, String.valueOf(e.getMessage()));
			}
		});
	}

	/**
	 * Reveals one library's {@code .rbxmlib} archive in the platform file manager. See
	 * {@link BridgeContract#CMD_REVEAL_LIBRARY}. The {@link Desktop} call is AWT, not model I/O, so
	 * it's dispatched via {@link SwingUtilities#invokeLater} rather than the {@code model-io}
	 * thread; the bridge replies immediately without waiting on it (Rule B-4).
	 */
	public void handleRevealLibrary(JsonNode msg, CefQueryCallback callback)
	{
		String libraryId = msg.path("libraryId").asText(null);
		modelIo.submit(() -> {
			try
			{
				ModelLibrary library = modelLibraryManager.findLibrary(libraryId)
					.orElseThrow(() -> new NoSuchElementException("Unknown model library: " + libraryId));
				if (library.getOrigin() == ModelOrigin.BUNDLED)
					throw new IllegalStateException("Bundled libraries have no file on disk");
				Path path = library.getPath();
				SwingUtilities.invokeLater(() -> revealInFileManager(path));
				callback.success(modelLibraryStateJson());
			}
			catch (NoSuchElementException e)
			{
				callback.failure(404, e.getMessage());
			}
			catch (IllegalStateException e)
			{
				callback.failure(409, e.getMessage());
			}
			catch (Exception e)
			{
				LOGGER.error("revealLibrary failed for '{}'", libraryId, e);
				callback.failure(500, String.valueOf(e.getMessage()));
			}
		});
	}

	/** Best-effort — logs and gives up rather than surfacing a failure back over the bridge, since
	 *  {@link #handleRevealLibrary} has already replied success by the time this runs on the EDT. */
	private void revealInFileManager(Path path)
	{
		try
		{
			if (!Desktop.isDesktopSupported())
				return;
			Desktop desktop = Desktop.getDesktop();
			if (desktop.isSupported(Desktop.Action.BROWSE_FILE_DIR))
				desktop.browseFileDirectory(path.toFile());
			else if (desktop.isSupported(Desktop.Action.OPEN) && path.getParent() != null)
				desktop.open(path.getParent().toFile());
			else
				LOGGER.warn("No supported way to reveal '{}' in the file manager", path);
		}
		catch (IOException | UnsupportedOperationException e)
		{
			LOGGER.warn("Failed to reveal '{}' in the file manager", path, e);
		}
	}

	/**
	 * Opens a native file dialog restricted to {@code .rbxmlib} files and, on a selection, opens it
	 * as a user model library — the "Open existing library" branch of the "Add library" sidebar
	 * footer action (see {@link #handleCreateLibrary} for its sibling "Create new library" branch).
	 * See {@link BridgeContract#CMD_OPEN_LIBRARY}. The dialog itself must run on the EDT (Rule B-4); the actual {@link ModelLibraryManager#openLibrary} call is
	 * then dispatched onto the model-io thread, same as every other model-library mutator (see
	 * class Javadoc). The response is stamped with the opened library's own id (see
	 * {@link #modelLibraryStateJson(String)}) so the UI can select it.
	 */
	public void handleOpenLibrary(JsonNode msg, CefQueryCallback callback)
	{
		if (msg.hasNonNull("path"))
		{
			Path requested = requestedPath(msg.get("path").asText(), ".rbxmlib", callback);
			if (requested != null)
				openLibraryArchive(requested, callback);
			return;
		}

		SwingUtilities.invokeLater(() -> {
			FileDialog dialog = new FileDialog(ownerFrame, "Open library", FileDialog.LOAD);
			dialog.setFilenameFilter((dir, name) -> name.toLowerCase(java.util.Locale.ROOT).endsWith(".rbxmlib"));
			showNativeDialog(dialog);
			String fileName = dialog.getFile();
			if (fileName == null)
			{
				callback.failure(0, "cancelled");
				return;
			}

			openLibraryArchive(Path.of(dialog.getDirectory(), fileName), callback);
		});
	}

	private void openLibraryArchive(Path archiveFile, CefQueryCallback callback)
	{
		modelIo.submit(() -> {
			try
			{
				ModelLibrary library = modelLibraryManager.openLibrary(archiveFile);
				callback.success(modelLibraryStateJson(library.getId()));
			}
			catch (IllegalArgumentException e)
			{
				callback.failure(400, e.getMessage());
			}
			catch (Exception e)
			{
				LOGGER.error("openLibrary failed for '{}'", archiveFile, e);
				callback.failure(500, String.valueOf(e.getMessage()));
			}
		});
	}

	/**
	 * Validates the {@code path} payload field of an open command, which names the file directly
	 * instead of asking for it with a dialog. Fails {@code callback} with 400 and returns
	 * {@code null} if it isn't a path to a file of the expected extension.
	 */
	static Path requestedPath(String text, String extension, CefQueryCallback callback)
	{
		if (!text.toLowerCase(java.util.Locale.ROOT).endsWith(extension))
		{
			callback.failure(400, "Not a " + extension + " file: " + text);
			return null;
		}
		try
		{
			return Path.of(text);
		}
		catch (java.nio.file.InvalidPathException e)
		{
			callback.failure(400, "Not a valid path: " + text);
			return null;
		}
	}

	/**
	 * Opens a native SAVE-mode file dialog and, on a typed name, creates a new empty user library
	 * there — the "Create new library" branch of the "Add library" sidebar footer action (see
	 * {@link #handleOpenLibrary} for its sibling "Open existing library" branch). See
	 * {@link BridgeContract#CMD_CREATE_LIBRARY}. This is the module's first SAVE-mode dialog: unlike
	 * {@code LOAD}, it lets the user type a name that doesn't exist yet, which is the whole point —
	 * but {@code setFilenameFilter} has no effect in SAVE mode on at least macOS, so the
	 * {@code .rbxmlib} extension is appended here rather than relied on from the dialog. The typed
	 * base name (without the extension) is stamped as the library's display name via
	 * {@link ModelLibraryManager#createLibrary(Path, String, String)} so it stays stable if the
	 * archive is later moved or renamed, rather than falling back to the path on every load. The
	 * dialog runs on the EDT (Rule B-4); the actual {@code createLibrary} call is dispatched onto
	 * the model-io thread, same as every other model-library mutator (see class Javadoc). A path
	 * that already exists throws {@link IllegalArgumentException} (mapped to 400 below) rather than
	 * overwriting — an existing archive is never overwritten, {@link #handleOpenLibrary} is the way
	 * to open it. Note {@link ModelLibraryManager#register} only makes a newly created library
	 * active when nothing else is active yet — this handler does not force it active. The response
	 * is stamped with the created library's own id regardless (see
	 * {@link #modelLibraryStateJson(String)}) so the UI can select it even when it isn't active.
	 */
	public void handleCreateLibrary(JsonNode msg, CefQueryCallback callback)
	{
		SwingUtilities.invokeLater(() -> {
			FileDialog dialog = new FileDialog(ownerFrame, "New library", FileDialog.SAVE);
			showNativeDialog(dialog);
			String fileName = dialog.getFile();
			if (fileName == null)
			{
				callback.failure(0, "cancelled");
				return;
			}

			String baseName = fileName.toLowerCase(java.util.Locale.ROOT).endsWith(".rbxmlib")
				? fileName.substring(0, fileName.length() - ".rbxmlib".length())
				: fileName;
			Path archiveFile = Path.of(dialog.getDirectory(), baseName + ".rbxmlib");
			modelIo.submit(() -> {
				try
				{
					ModelLibrary library = modelLibraryManager.createLibrary(archiveFile, baseName, null);
					callback.success(modelLibraryStateJson(library.getId()));
				}
				catch (IllegalArgumentException e)
				{
					callback.failure(400, e.getMessage());
				}
				catch (Exception e)
				{
					LOGGER.error("createLibrary failed for '{}'", archiveFile, e);
					callback.failure(500, String.valueOf(e.getMessage()));
				}
			});
		});
	}

	/**
	 * Opens a native file dialog restricted to {@code .stl}/{@code .obj}/{@code .step}/{@code .stp} files and, on a
	 * selection, imports it into the library named by {@code libraryId}. See
	 * {@link BridgeContract#CMD_ADD_MODEL}. Same two-phase shape as {@link #handleOpenLibrary}:
	 * the dialog runs on the EDT (Rule B-4), the actual {@link ModelLibrary#addModel} call is
	 * dispatched onto the model-io thread (see class Javadoc). The new model's description and
	 * categories are left blank — editable afterward via {@link #handleSaveModel}, same
	 * convention as {@code ModelLibraryTestApp}'s own "Add to selected…" debug action.
	 */
	public void handleAddModel(JsonNode msg, CefQueryCallback callback)
	{
		String libraryId = msg.path("libraryId").asText(null);
		SwingUtilities.invokeLater(() -> {
			FileDialog dialog = new FileDialog(ownerFrame, "Add model", FileDialog.LOAD);
			dialog.setFilenameFilter((dir, name) -> isImportableModel(name));
			showNativeDialog(dialog);
			String fileName = dialog.getFile();
			if (fileName == null)
			{
				callback.failure(0, "cancelled");
				return;
			}

			Path sourceFile = Path.of(dialog.getDirectory(), fileName);
			modelIo.submit(() -> {
				try
				{
					ModelLibrary library = modelLibraryManager.findLibrary(libraryId)
						.orElseThrow(() -> new NoSuchElementException("Unknown model library: " + libraryId));
					RbxModel added = library.addModel(sourceFile, "", List.of());
					libraryPreviews.generate(libraryId, added.getId());
					callback.success(modelLibraryStateJson());
				}
				catch (NoSuchElementException e)
				{
					callback.failure(404, e.getMessage());
				}
				catch (IllegalStateException e)
				{
					callback.failure(409, e.getMessage());
				}
				catch (IllegalArgumentException e)
				{
					callback.failure(400, e.getMessage());
				}
				catch (Exception e)
				{
					LOGGER.error("addModel failed for library '{}'", libraryId, e);
					callback.failure(500, String.valueOf(e.getMessage()));
				}
			});
		});
	}

	/** What the "Add model" choosers offer: the formats a library and a project both import. */
	private static boolean isImportableModel(String fileName)
	{
		String lower = fileName.toLowerCase(java.util.Locale.ROOT);
		return lower.endsWith(".stl") || lower.endsWith(".obj") || lower.endsWith(".step") || lower.endsWith(".stp");
	}

	/**
	 * Opens a native {@code .stl}/{@code .obj}/{@code .step}/{@code .stp} chooser and adds the
	 * selection to the active project. See {@link BridgeContract#CMD_ADD_PROJECT_MODEL_FROM_FILE}. Same two-phase shape as
	 * {@link #handleCreateProject}: the dialog on the EDT (Rule B-4), the project work on printer-io.
	 */
	public void handleAddProjectModelFromFile(CefQueryCallback callback)
	{
		SwingUtilities.invokeLater(() -> {
			FileDialog dialog = new FileDialog(ownerFrame, "Add model", FileDialog.LOAD);
			dialog.setFilenameFilter((dir, name) -> isImportableModel(name));
			showNativeDialog(dialog);
			String fileName = dialog.getFile();
			if (fileName == null)
			{
				callback.failure(0, "cancelled");
				return;
			}

			Path sourceFile = Path.of(dialog.getDirectory(), fileName);
			String displayName = fileName.contains(".") ? fileName.substring(0, fileName.lastIndexOf('.')) : fileName;
			Future<ProjectCoordinator.ImportTarget> target = printerIo.submit(projectCoordinator::importTarget);
			submitModelImport(callback, "addProjectModelFromFile for '" + sourceFile + "'", () ->
			{
				ProjectCoordinator.ImportTarget into = result(target);
				ProjectCoordinator.LoadedModel model = projectCoordinator.loadModelFile(sourceFile);
				return result(printerIo.submit(() ->
				{
					int index = projectCoordinator.addLoadedModel(into, model, displayName);
					ObjectNode reply = MAPPER.createObjectNode().put("fileName", fileName);
					// The index means nothing to the page once the user has moved to another project.
					if (projectCoordinator.isActive(into))
						reply.put("index", index);
					return reply.toString();
				}));
			});
		});
	}

	/**
	 * Adds a library model to the active project: its bytes are copied to a temp file named like
	 * the original (the project keys the stored copy by file name/extension), imported, then the
	 * temp file removed — safe because saving records the archive entry on the model. See
	 * {@link BridgeContract#CMD_ADD_LIBRARY_MODEL_TO_PROJECT}.
	 */
	public void handleAddLibraryModelToProject(JsonNode msg, CefQueryCallback callback)
	{
		String libraryId = msg.path("libraryId").asText(null);
		String modelId = msg.path("modelId").asText(null);
		Future<ProjectCoordinator.ImportTarget> target = printerIo.submit(projectCoordinator::importTarget);
		submitModelImport(callback, "addLibraryModelToProject for '" + libraryId + "/" + modelId + "'", () ->
		{
			ProjectCoordinator.ImportTarget into = result(target);
			Path dir = Files.createTempDirectory("rbxslicer-import");
			Path file = null;
			try
			{
				RbxModel model = result(submitModelRead(() -> {
					ModelLibrary library = modelLibraryManager.findLibrary(libraryId)
						.orElseThrow(() -> new NoSuchElementException("Unknown model library: " + libraryId));
					RbxModel found = library.findById(modelId)
						.orElseThrow(() -> new NoSuchElementException("Unknown model: " + modelId));
					Path copy = dir.resolve(Path.of(found.getOriginalFileName()).getFileName().toString());
					try (java.io.InputStream in = library.openModelData(modelId))
					{
						Files.copy(in, copy);
					}
					return found;
				}));
				file = dir.resolve(Path.of(model.getOriginalFileName()).getFileName().toString());
				ProjectCoordinator.LoadedModel loaded = projectCoordinator.loadModelFile(file);
				result(printerIo.submit(() ->
						projectCoordinator.addLoadedModel(into, loaded, model.getDisplayName())));
				return "{}";
			}
			finally
			{
				if (file != null)
					Files.deleteIfExists(file);
				Files.deleteIfExists(dir);
			}
		});
	}

	/**
	 * Imports an active-project model into a library. See
	 * {@link BridgeContract#CMD_ADD_PROJECT_MODEL_TO_LIBRARY}.
	 */
	public void handleAddProjectModelToLibrary(JsonNode msg, CefQueryCallback callback)
	{
		int index = msg.path("index").asInt(-1);
		String libraryId = msg.path("libraryId").asText(null);
		submitPrinterIo(callback, "addProjectModelToLibrary for '" + libraryId + "'", () ->
		{
			ProjectCoordinator.ExportedSource source = projectCoordinator.exportModelSource(index);
			try
			{
				return submitModelRead(() -> {
					ModelLibrary library = modelLibraryManager.findLibrary(libraryId)
						.orElseThrow(() -> new NoSuchElementException("Unknown model library: " + libraryId));
					RbxModel added = library.addModel(source.path(), "", List.of());
					libraryPreviews.generate(libraryId, added.getId());
					return modelLibraryStateJson();
				}).get();
			}
			catch (java.util.concurrent.ExecutionException e)
			{
				if (e.getCause() instanceof RuntimeException re)
					throw re;
				throw e;
			}
			finally
			{
				if (source.temporary())
				{
					Files.deleteIfExists(source.path());
					Files.deleteIfExists(source.path().getParent());
				}
			}
		});
	}

	/**
	 * Returns the user's enable/disable preference for each bundled model library. See
	 * {@link BridgeContract#CMD_GET_LIBRARY_PREFERENCES}. Backs the Settings &gt; Libraries page.
	 */
	public void handleGetLibraryPreferences(JsonNode msg, CefQueryCallback callback)
	{
		modelIo.submit(() -> {
			try
			{
				callback.success(libraryPreferencesJson());
			}
			catch (Exception e)
			{
				LOGGER.error("getLibraryPreferences failed", e);
				callback.failure(500, String.valueOf(e.getMessage()));
			}
		});
	}

	/**
	 * Sets one bundled library's enable/disable preference. See
	 * {@link BridgeContract#CMD_SET_LIBRARY_PREFERENCE}. Disabling a currently-open library ejects
	 * it immediately via {@link ModelLibraryManager#closeLibrary} (which also persists the
	 * preference); disabling an already-ejected one just persists the preference directly.
	 * Enabling only ever persists the preference — {@link ModelLibraryManager} has no live-reopen
	 * operation for a bundled library, so it takes effect on the next relaunch.
	 */
	public void handleSetLibraryPreference(JsonNode msg, CefQueryCallback callback)
	{
		String id = msg.path("id").asText(null);
		boolean enabled = msg.path("enabled").asBoolean(false);
		modelIo.submit(() -> {
			try
			{
				if (!enabled && modelLibraryManager.findLibrary(id).isPresent())
					modelLibraryManager.closeLibrary(id);
				else
					modelLibraryRegistryStore.setBundledLibraryEnabled(id, enabled);
				callback.success(libraryPreferencesJson());
			}
			catch (Exception e)
			{
				LOGGER.error("setLibraryPreference failed for '{}'", id, e);
				callback.failure(500, String.valueOf(e.getMessage()));
			}
		});
	}

	/**
	 * Opens a URL in the platform's default browser. See {@link BridgeContract#CMD_OPEN_EXTERNAL_URL}.
	 * Not routed through {@code model-io}/{@code material-io} — it touches neither manager, just AWT.
	 */
	public void handleOpenExternalUrl(JsonNode msg, CefQueryCallback callback)
	{
		String urlText = msg.path("url").asText(null);
		URI uri;
		try
		{
			if (urlText == null)
				throw new IllegalArgumentException("Missing url");
			uri = new URI(urlText);
			if (!"https".equalsIgnoreCase(uri.getScheme()))
				throw new IllegalArgumentException("Only https URLs may be opened: " + urlText);
		}
		catch (URISyntaxException | IllegalArgumentException e)
		{
			callback.failure(400, e.getMessage());
			return;
		}

		SwingUtilities.invokeLater(() -> openInSystemBrowser(uri, callback));
	}

	private void openInSystemBrowser(URI uri, CefQueryCallback callback)
	{
		try
		{
			if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.BROWSE))
			{
				callback.failure(500, "Opening links in the system browser is not supported here");
				return;
			}
			Desktop.getDesktop().browse(uri);
			callback.success("{}");
		}
		catch (IOException e)
		{
			LOGGER.error("openExternalUrl failed for '{}'", uri, e);
			callback.failure(500, String.valueOf(e.getMessage()));
		}
	}

	// -------------------------------------------------------------------------
	// Printer discovery
	// -------------------------------------------------------------------------

	/**
	 * Starts network discovery for as long as the Add Printer modal is open. See
	 * {@link BridgeContract#CMD_START_PRINTER_DISCOVERY}. Results arrive by push afterward — this
	 * response is only what the modal renders before the first one lands.
	 */
	public void handleStartPrinterDiscovery(JsonNode msg, CefQueryCallback callback)
	{
		printerIo.submit(() ->
		{
			try
			{
				callback.success(printerDiscoveryCoordinator.startDiscovery().toString());
			}
			catch (Exception e)
			{
				LOGGER.error("startPrinterDiscovery failed", e);
				callback.failure(500, String.valueOf(e.getMessage()));
			}
		});
	}

	/**
	 * Stops network discovery. See {@link BridgeContract#CMD_STOP_PRINTER_DISCOVERY}. Every close
	 * route the modal has must call this — see that constant's Javadoc.
	 */
	public void handleStopPrinterDiscovery(JsonNode msg, CefQueryCallback callback)
	{
		printerIo.submit(() ->
		{
			try
			{
				printerDiscoveryCoordinator.stopDiscovery();
				callback.success("{}");
			}
			catch (Exception e)
			{
				LOGGER.error("stopPrinterDiscovery failed", e);
				callback.failure(500, String.valueOf(e.getMessage()));
			}
		});
	}

	/**
	 * Pairs a discovered Root with its PIN. See {@link BridgeContract#CMD_PAIR_ROOT}. The PIN is
	 * never logged (Never Leak Secrets) — only the server address appears in the error log below.
	 */
	public void handlePairRoot(JsonNode msg, CefQueryCallback callback)
	{
		String serverAddress = msg.path("serverAddress").asText(null);
		String pin = msg.path("pin").asText(null);
		printerIo.submit(() ->
		{
			try
			{
				callback.success(printerDiscoveryCoordinator.pairRoot(serverAddress, pin).toString());
			}
			catch (NoSuchElementException e)
			{
				callback.failure(404, e.getMessage());
			}
			catch (Exception e)
			{
				LOGGER.error("pairRoot failed for '{}'", serverAddress, e);
				callback.failure(500, String.valueOf(e.getMessage()));
			}
		});
	}

	/**
	 * Manual "add by IP or hostname" — a one-shot blocking probe. See
	 * {@link BridgeContract#CMD_PROBE_ROOT}.
	 */
	public void handleProbeRoot(JsonNode msg, CefQueryCallback callback)
	{
		String address = msg.path("address").asText(null);
		printerIo.submit(() ->
		{
			try
			{
				if (address == null || address.isBlank())
					throw new IllegalArgumentException("Missing address");
				callback.success(printerDiscoveryCoordinator.probeRoot(address).toString());
			}
			catch (NoSuchElementException e)
			{
				callback.failure(404, e.getMessage());
			}
			catch (IllegalArgumentException e)
			{
				callback.failure(400, e.getMessage());
			}
			catch (IOException e)
			{
				LOGGER.debug("probeRoot failed for '{}': {}", address, e.getMessage());
				callback.failure(500, "Could not reach a Root server at " + address);
			}
			catch (Exception e)
			{
				LOGGER.error("probeRoot failed for '{}'", address, e);
				callback.failure(500, String.valueOf(e.getMessage()));
			}
		});
	}

	/**
	 * Registers and persists a discovered network printer. See
	 * {@link BridgeContract#CMD_ADD_NETWORK_PRINTER}. The newly registered printer itself reaches
	 * the printers panel via {@link PrinterDiscoveryCoordinator}'s push, not this response.
	 */
	public void handleAddNetworkPrinter(JsonNode msg, CefQueryCallback callback)
	{
		String printerId = msg.path("printerId").asText(null);
		String serverAddress = msg.path("serverAddress").asText(null);
		printerIo.submit(() ->
		{
			try
			{
				callback.success(printerDiscoveryCoordinator.addNetworkPrinter(printerId, serverAddress).toString());
			}
			catch (NoSuchElementException e)
			{
				callback.failure(404, e.getMessage());
			}
			catch (Exception e)
			{
				LOGGER.error("addNetworkPrinter failed for '{}/{}'", printerId, serverAddress, e);
				callback.failure(500, String.valueOf(e.getMessage()));
			}
		});
	}

	/**
	 * Adds and connects an in-process virtual printer. See
	 * {@link BridgeContract#CMD_ADD_VIRTUAL_PRINTER}. The newly registered printer itself reaches
	 * the printers panel via {@link PrinterDiscoveryCoordinator}'s push, not this response.
	 */
	public void handleAddVirtualPrinter(JsonNode msg, CefQueryCallback callback)
	{
		String model = textOrNull(msg, "model");
		String displayName = textOrNull(msg, "displayName");
		String head = textOrNull(msg, "head");
		if (model == null || model.isBlank())
		{
			callback.failure(400, "model is required");
			return;
		}
		submitPrinterIo(callback, "addVirtualPrinter for model '" + model + "'",
			() -> printerDiscoveryCoordinator.addVirtualPrinter(model, displayName, head).toString());
	}

	/**
	 * Sets the active printer in the panel. See {@link BridgeContract#CMD_SET_ACTIVE_PRINTER}.
	 */
	public void handleSetActivePrinter(JsonNode msg, CefQueryCallback callback)
	{
		String identity = textOrNull(msg, "identity");
		submitPrinterIo(callback, "setActivePrinter for '" + identity + "'", () ->
		{
			printerPanelCoordinator.selectPrinter(identity);
			ObjectNode response = MAPPER.createObjectNode();
			response.put("activePrinterId", printerPanelCoordinator.activePrinterId());
			return response.toString();
		});
	}

	/**
	 * Removes ("ejects") a tracked printer. See {@link BridgeContract#CMD_REMOVE_PRINTER}. The
	 * refreshed printers panel itself reaches the UI via {@link PrinterPanelCoordinator}'s
	 * push, not this response.
	 */
	public void handleRemovePrinter(JsonNode msg, CefQueryCallback callback)
	{
		String identity = textOrNull(msg, "identity");
		submitPrinterIo(callback, "removePrinter for '" + identity + "'",
			() -> printerPanelCoordinator.removePrinter(identity).toString());
	}

	/**
	 * Closes one project on the active printer's project list. See
	 * {@link BridgeContract#CMD_CLOSE_PROJECT}. The refreshed project list itself reaches the UI
	 * via {@link ProjectCoordinator}'s push, not this response.
	 */
	public void handleCloseProject(JsonNode msg, CefQueryCallback callback)
	{
		String path = textOrNull(msg, "path");
		submitPrinterIo(callback, "closeProject for '" + path + "'", () ->
		{
			projectCoordinator.closeProject(path);
			return "{}";
		});
	}

	/**
	 * Makes one of the active printer's open projects its active (loaded) one. See
	 * {@link BridgeContract#CMD_SET_ACTIVE_PROJECT}. The refreshed project list itself reaches the
	 * UI via {@link ProjectCoordinator}'s push, not this response.
	 */
	public void handleSetActiveProject(JsonNode msg, CefQueryCallback callback)
	{
		String path = textOrNull(msg, "path");
		submitPrinterIo(callback, "setActiveProject for '" + path + "'", () ->
		{
			projectCoordinator.setActiveProject(path);
			return "{}";
		});
	}

	/**
	 * Selects a print profile on the active project. See
	 * {@link BridgeContract#CMD_SET_PRINT_PROFILE}. The refreshed picker state reaches the UI via
	 * {@link ProjectCoordinator}'s push, not this response.
	 */
	public void handleSetPrintProfile(JsonNode msg, CefQueryCallback callback)
	{
		String id = textOrNull(msg, "id");
		submitPrinterIo(callback, "setPrintProfile for '" + id + "'", () ->
		{
			if (id == null || id.isBlank())
				throw new IllegalArgumentException("id is required");
			projectCoordinator.setPrintProfile(id);
			return "{}";
		});
	}

	/**
	 * Sets or clears print setting overrides. See {@link BridgeContract#CMD_SET_PRINT_SETTINGS}. The
	 * refreshed panel state reaches the UI via {@link ProjectCoordinator}'s push, not this response.
	 */
	public void handleSetPrintSettings(JsonNode msg, CefQueryCallback callback)
	{
		JsonNode overrides = msg.get("overrides");
		submitPrinterIo(callback, "setPrintSettings", () ->
		{
			if (overrides == null || !overrides.isObject())
				throw new IllegalArgumentException("overrides is required");
			Map<String, Object> changes = new LinkedHashMap<>();
			for (Map.Entry<String, JsonNode> field : overrides.properties())
			{
				JsonNode value = field.getValue();
				if (value.isNull())
					changes.put(field.getKey(), null);
				else if (value.isBoolean())
					changes.put(field.getKey(), value.booleanValue());
				else if (value.isNumber())
					changes.put(field.getKey(), value.numberValue());
				else if (value.isTextual())
					changes.put(field.getKey(), value.textValue());
				else
					throw new IllegalArgumentException("'" + field.getKey() + "' must be a number, boolean, string or null");
			}
			projectCoordinator.setPrintSettings(changes);
			return "{}";
		});
	}

	/**
	 * Assigns a project model to an extruder. See {@link BridgeContract#CMD_SET_PROJECT_MODEL_EXTRUDER}.
	 * The refreshed model list reaches the UI via {@link ProjectCoordinator}'s push, not this response.
	 */
	public void handleSetProjectModelExtruder(JsonNode msg, CefQueryCallback callback)
	{
		JsonNode index = msg.path("index");
		JsonNode extruder = msg.path("extruder");
		if (!index.isInt() || !extruder.isInt())
		{
			callback.failure(400, "'index' and 'extruder' must be integers");
			return;
		}
		List<Integer> path = nodePath(msg.path("path"));
		if (path == null)
		{
			callback.failure(400, "'path' must be an array of integers when present");
			return;
		}
		submitPrinterIo(callback, "setProjectModelExtruder " + index.asInt(), () ->
		{
			projectCoordinator.setModelExtruder(index.asInt(), path, extruder.asInt());
			return "{}";
		});
	}

	/**
	 * The integers of {@code node} (an array), empty when it is absent or {@code null}; {@code null}
	 * when it is anything else — which the caller reports as a 400.
	 */
	static List<Integer> nodePath(JsonNode node)
	{
		if (node.isMissingNode() || node.isNull())
			return List.of();
		if (!node.isArray())
			return null;
		List<Integer> path = new ArrayList<>();
		for (JsonNode position : node)
		{
			if (!position.isInt())
				return null;
			path.add(position.asInt());
		}
		return path;
	}

	/**
	 * Groups project models. See {@link BridgeContract#CMD_GROUP_PROJECT_MODELS}. The group itself
	 * reaches the UI via {@link ProjectCoordinator}'s push; the response carries only its index.
	 */
	public void handleGroupProjectModels(JsonNode msg, CefQueryCallback callback)
	{
		List<Integer> indices = nodePath(msg.path("indices"));
		JsonNode name = msg.path("name");
		if (indices == null || indices.isEmpty() || !name.isTextual())
		{
			callback.failure(400, "'indices' must be an array of integers and 'name' a string");
			return;
		}
		submitPrinterIo(callback, "groupProjectModels", () ->
		{
			int index = projectCoordinator.groupModels(indices, name.asText());
			return MAPPER.createObjectNode().put("index", index).toString();
		});
	}

	/**
	 * Uniformly rescales a project model. See {@link BridgeContract#CMD_SET_PROJECT_MODEL_SCALE}.
	 * The refreshed model list reaches the UI via {@link ProjectCoordinator}'s push, not this response.
	 */
	public void handleSetProjectModelScale(JsonNode msg, CefQueryCallback callback)
	{
		JsonNode index = msg.path("index");
		JsonNode scale = msg.path("scale");
		if (!index.isInt() || !scale.isNumber())
		{
			callback.failure(400, "'index' must be an integer and 'scale' a number");
			return;
		}
		submitPrinterIo(callback, "setProjectModelScale " + index.asInt(), () ->
		{
			projectCoordinator.setModelScale(index.asInt(), scale.asDouble());
			return "{}";
		});
	}

	/**
	 * Arranges the active project's models on the build volume. See {@link BridgeContract#CMD_ARRANGE_PROJECT}.
	 * The new placements reach the UI via {@link ProjectCoordinator}'s push, not this response.
	 */
	public void handleArrangeProject(CefQueryCallback callback)
	{
		submitPrinterIo(callback, "arrangeProject", () ->
		{
			ProjectCoordinator.ArrangeOutcome outcome = projectCoordinator.arrange();
			ObjectNode out = MAPPER.createObjectNode();
			out.put("placed", outcome.placed());
			ArrayNode unplaced = out.putArray("unplaced");
			outcome.unplaced().forEach(unplaced::add);
			return out.toString();
		});
	}

	/** Reads the arrange preferences. See {@link BridgeContract#CMD_GET_ARRANGE_PREFERENCES}. */
	public void handleGetArrangePreferences(CefQueryCallback callback)
	{
		submitPrinterIo(callback, "getArrangePreferences", () -> projectCoordinator.arrangePreferencesJson().toString());
	}

	/** Sets arrange preferences. See {@link BridgeContract#CMD_SET_ARRANGE_PREFERENCE}. */
	public void handleSetArrangePreference(JsonNode msg, CefQueryCallback callback)
	{
		JsonNode spacing = msg.path("spacingMm");
		JsonNode rotation = msg.path("rotation");
		JsonNode anchor = msg.path("anchor");
		JsonNode regroup = msg.path("regroupUserGroups");
		if (spacing.isMissingNode() && rotation.isMissingNode() && anchor.isMissingNode() && regroup.isMissingNode())
		{
			callback.failure(400, "'spacingMm', 'rotation', 'anchor' or 'regroupUserGroups' is required");
			return;
		}
		if (!spacing.isMissingNode() && !spacing.isNumber())
		{
			callback.failure(400, "'spacingMm' must be a number");
			return;
		}
		if (!rotation.isMissingNode() && !rotation.isTextual())
		{
			callback.failure(400, "'rotation' must be a string");
			return;
		}
		if (!anchor.isMissingNode() && !anchor.isTextual())
		{
			callback.failure(400, "'anchor' must be a string");
			return;
		}
		if (!regroup.isMissingNode() && !regroup.isBoolean())
		{
			callback.failure(400, "'regroupUserGroups' must be a boolean");
			return;
		}
		submitPrinterIo(callback, "setArrangePreference", () -> projectCoordinator.setArrangePreferences(
				spacing.isNumber() ? spacing.asDouble() : null,
				rotation.isTextual() ? rotation.asText() : null,
				anchor.isTextual() ? anchor.asText() : null,
				regroup.isBoolean() ? regroup.asBoolean() : null).toString());
	}

	/** Reads the appearance preferences. See {@link BridgeContract#CMD_GET_APPEARANCE_PREFERENCES}. */
	public void handleGetAppearancePreferences(CefQueryCallback callback)
	{
		callback.success(appearancePreferencesJson().toString());
	}

	/**
	 * Sets appearance preferences. See {@link BridgeContract#CMD_SET_APPEARANCE_PREFERENCE}. Every
	 * value present is checked before any is written, so a refusal changes nothing.
	 */
	public void handleSetAppearancePreference(JsonNode msg, CefQueryCallback callback)
	{
		JsonNode theme = msg.path("theme");
		JsonNode darkTrayIcon = msg.path("darkTrayIcon");
		if (theme.isMissingNode() && darkTrayIcon.isMissingNode())
		{
			callback.failure(400, "Nothing to set: give 'theme' and/or 'darkTrayIcon'");
			return;
		}
		if (!theme.isMissingNode() && !(theme.isTextual() && SettingsStore.isTheme(theme.asText())))
		{
			callback.failure(400, "'theme' must be one of system, light, dark");
			return;
		}
		if (!darkTrayIcon.isMissingNode())
		{
			if (!darkTrayIcon.isBoolean())
			{
				callback.failure(400, "'darkTrayIcon' must be a boolean");
				return;
			}
			if (isMac())
			{
				callback.failure(400, "'darkTrayIcon' does not apply on macOS");
				return;
			}
		}
		if (!theme.isMissingNode())
			settingsStore.setTheme(theme.asText());
		if (!darkTrayIcon.isMissingNode())
			settingsStore.setDarkTrayIcon(darkTrayIcon.asBoolean());
		callback.success(appearancePreferencesJson().toString());
	}

	/** Reads the notification preferences. See {@link BridgeContract#CMD_GET_NOTIFICATION_PREFERENCES}. */
	public void handleGetNotificationPreferences(CefQueryCallback callback)
	{
		callback.success(notificationPreferencesJson().toString());
	}

	/** Sets notification preferences. See {@link BridgeContract#CMD_SET_NOTIFICATION_PREFERENCE}. */
	public void handleSetNotificationPreference(JsonNode msg, CefQueryCallback callback)
	{
		Map<String, Object> changes = new LinkedHashMap<>();
		for (var field : (Iterable<Map.Entry<String, JsonNode>>) msg::fields)
		{
			if ("command".equals(field.getKey()))
				continue;
			JsonNode value = field.getValue();
			if (value.isBoolean())
				changes.put(field.getKey(), value.asBoolean());
			else if (value.isNumber())
				changes.put(field.getKey(), value.numberValue());
			else if (value.isTextual())
				changes.put(field.getKey(), value.asText());
			else
			{
				callback.failure(400, "'" + field.getKey() + "' must be a boolean, number or string");
				return;
			}
		}
		if (changes.isEmpty())
		{
			callback.failure(400, "at least one notification preference is required");
			return;
		}
		try
		{
			notificationCoordinator.preferences().apply(changes);
		}
		catch (IllegalArgumentException e)
		{
			callback.failure(400, e.getMessage());
			return;
		}
		callback.success(notificationPreferencesJson().toString());
	}

	/** Removes one notification. See {@link BridgeContract#CMD_DISMISS_NOTIFICATION}. */
	public void handleDismissNotification(JsonNode msg, CefQueryCallback callback)
	{
		JsonNode id = msg.path("id");
		if (!id.isTextual())
		{
			callback.failure(400, "'id' must be a string");
			return;
		}
		notificationCoordinator.dismiss(id.asText());
		callback.success("{}");
	}

	/** Empties the notification list. See {@link BridgeContract#CMD_CLEAR_NOTIFICATIONS}. */
	public void handleClearNotifications(CefQueryCallback callback)
	{
		notificationCoordinator.clear();
		callback.success("{}");
	}

	/** Marks every notification read. See {@link BridgeContract#CMD_MARK_NOTIFICATIONS_SEEN}. */
	public void handleMarkNotificationsSeen(CefQueryCallback callback)
	{
		notificationCoordinator.markSeen();
		callback.success("{}");
	}

	private ObjectNode notificationPreferencesJson()
	{
		ObjectNode json = MAPPER.createObjectNode();
		notificationCoordinator.preferences().asMap().forEach((key, value) ->
		{
			if (value instanceof Boolean b)
				json.put(key, b);
			else if (value instanceof Integer i)
				json.put(key, i);
			else
				json.put(key, String.valueOf(value));
		});
		return json;
	}

	private ObjectNode appearancePreferencesJson()
	{
		ObjectNode json = MAPPER.createObjectNode().put("theme", settingsStore.getTheme());
		// macOS tints the tray icon itself, so there is no choice to make there: null hides the row.
		if (isMac())
			json.putNull("darkTrayIcon");
		else
			json.put("darkTrayIcon", settingsStore.isDarkTrayIcon());
		return json;
	}

	/**
	 * Removes a project model. See {@link BridgeContract#CMD_REMOVE_PROJECT_MODEL}.
	 * The refreshed model list reaches the UI via {@link ProjectCoordinator}'s push, not this response.
	 */
	public void handleRemoveProjectModel(JsonNode msg, CefQueryCallback callback)
	{
		JsonNode index = msg.path("index");
		if (!index.isInt())
		{
			callback.failure(400, "'index' must be an integer");
			return;
		}
		List<Integer> path = nodePath(msg.path("path"));
		if (path == null)
		{
			callback.failure(400, "'path' must be an array of integers when present");
			return;
		}
		submitPrinterIo(callback, "removeProjectModel " + index.asInt(), () ->
		{
			projectCoordinator.removeModel(index.asInt(), path);
			return "{}";
		});
	}

	/**
	 * Dissolves a user group. See {@link BridgeContract#CMD_UNGROUP_PROJECT_MODEL}.
	 * The refreshed model list reaches the UI via {@link ProjectCoordinator}'s push, not this response.
	 */
	public void handleUngroupProjectModel(JsonNode msg, CefQueryCallback callback)
	{
		JsonNode index = msg.path("index");
		if (!index.isInt())
		{
			callback.failure(400, "'index' must be an integer");
			return;
		}
		List<Integer> path = nodePath(msg.path("path"));
		if (path == null)
		{
			callback.failure(400, "'path' must be an array of integers when present");
			return;
		}
		submitPrinterIo(callback, "ungroupProjectModel " + index.asInt(), () ->
		{
			projectCoordinator.ungroupModel(index.asInt(), path);
			return "{}";
		});
	}

	/**
	 * Locks or unlocks a user group. See {@link BridgeContract#CMD_SET_PROJECT_GROUP_LOCKED}.
	 * The refreshed model list reaches the UI via {@link ProjectCoordinator}'s push, not this response.
	 */
	public void handleSetProjectGroupLocked(JsonNode msg, CefQueryCallback callback)
	{
		JsonNode index = msg.path("index");
		if (!index.isInt())
		{
			callback.failure(400, "'index' must be an integer");
			return;
		}
		JsonNode locked = msg.path("locked");
		if (!locked.isBoolean())
		{
			callback.failure(400, "'locked' must be a boolean");
			return;
		}
		submitPrinterIo(callback, "setProjectGroupLocked " + index.asInt(), () ->
		{
			projectCoordinator.setGroupLocked(index.asInt(), locked.asBoolean());
			return "{}";
		});
	}

	/**
	 * Undoes or redoes the active project's last model-tree edit. See
	 * {@link BridgeContract#CMD_UNDO_PROJECT}. The refreshed models reach the UI via
	 * {@link ProjectCoordinator}'s push; the response only says whether a step was taken.
	 */
	public void handleUndoRedoProject(boolean undo, CefQueryCallback callback)
	{
		submitPrinterIo(callback, undo ? "undoProject" : "redoProject", () ->
		{
			boolean done = undo ? projectCoordinator.undo() : projectCoordinator.redo();
			return MAPPER.createObjectNode().put("done", done).toString();
		});
	}

	/**
	 * Copies a top-level project model or group to the model clipboard. See
	 * {@link BridgeContract#CMD_COPY_PROJECT_MODEL}.
	 */
	public void handleCopyProjectModel(JsonNode msg, CefQueryCallback callback)
	{
		JsonNode index = msg.path("index");
		if (!index.isInt())
		{
			callback.failure(400, "'index' must be an integer");
			return;
		}
		submitPrinterIo(callback, "copyProjectModel " + index.asInt(), () ->
		{
			projectCoordinator.copyModel(index.asInt());
			return "{}";
		});
	}

	/**
	 * Pastes the model clipboard into the active project. See {@link BridgeContract#CMD_PASTE_PROJECT_MODEL}.
	 * The new model reaches the UI via {@link ProjectCoordinator}'s push; the response names its index.
	 */
	public void handlePasteProjectModel(CefQueryCallback callback)
	{
		submitPrinterIo(callback, "pasteProjectModel", () ->
				MAPPER.createObjectNode().put("index", projectCoordinator.pasteModel()).toString());
	}

	/**
	 * Places/orients a project model. See {@link BridgeContract#CMD_SET_PROJECT_MODEL_PLACEMENT}.
	 * The refreshed model list reaches the UI via {@link ProjectCoordinator}'s push, not this response.
	 */
	public void handleSetProjectModelPlacement(JsonNode msg, CefQueryCallback callback)
	{
		JsonNode index = msg.path("index");
		if (!index.isInt())
		{
			callback.failure(400, "'index' must be an integer");
			return;
		}
		String[] fields = { "x", "y", "z", "turn", "lean", "twist" };
		double[] v = new double[fields.length];
		for (int i = 0; i < fields.length; i++)
		{
			JsonNode n = msg.path(fields[i]);
			if (!n.isNumber())
			{
				callback.failure(400, "'" + fields[i] + "' must be a number");
				return;
			}
			v[i] = n.asDouble();
		}
		submitPrinterIo(callback, "setProjectModelPlacement " + index.asInt(), () ->
		{
			projectCoordinator.setModelPlacement(index.asInt(), v[0], v[1], v[2], v[3], v[4], v[5]);
			return "{}";
		});
	}

	/** The optional {@code projectId} of a project command — {@code null} selects the active printer's active project. */
	private static String projectIdOf(JsonNode msg)
	{
		JsonNode id = msg.path("projectId");
		return id.isTextual() ? id.asText() : null;
	}

	/**
	 * Slices a project (default: the active one). See {@link BridgeContract#CMD_SLICE_PROJECT}.
	 * Deliberately not {@link #submitPrinterIo}: that would hold {@code printerIo} for the whole
	 * slice. The reply is sent when the slice's future completes, on one of
	 * {@code ProjectCoordinator}'s slice-pool threads (or the project's own thread if it failed
	 * before reaching the pool).
	 */
	public void handleSliceProject(JsonNode msg, CefQueryCallback callback)
	{
		try
		{
			projectCoordinator.slice(projectIdOf(msg)).whenComplete((outcome, error) ->
			{
				if (error == null)
				{
					callback.success(MAPPER.createObjectNode()
							.put("status", outcome.status().name())
							.put("message", outcome.message())
							.toString());
					return;
				}
				failFromException(callback, "sliceProject", error instanceof CompletionException && error.getCause() != null
						? error.getCause() : error);
			});
		}
		catch (RuntimeException e)
		{
			failFromException(callback, "sliceProject", e);
		}
	}

	/**
	 * The active project's cached slice for the Preview screen. See
	 * {@link BridgeContract#CMD_GET_SLICE_PREVIEW}. Parsing a large gcode file takes long enough
	 * that it must not run on the CEF thread, hence {@link #submitPrinterIo}.
	 */
	public void handleGetSlicePreview(JsonNode msg, CefQueryCallback callback)
	{
		String projectId = projectIdOf(msg);
		submitPrinterIo(callback, "getSlicePreview", () -> projectCoordinator.slicePreviewJson(projectId).toString());
	}

	/**
	 * The slice a printer is printing, for the Monitor's live gcode view. See
	 * {@link BridgeContract#CMD_GET_PRINT_JOB_PREVIEW}. The slice is already parsed and kept by the job,
	 * so this is cheap enough for the caller's own thread, but it goes through {@link #submitPrinterIo}
	 * like its Preview sibling.
	 */
	public void handleGetPrintJobPreview(JsonNode msg, CefQueryCallback callback)
	{
		JsonNode id = msg.path("printerId");
		if (!id.isTextual() || id.asText().isBlank())
		{
			callback.failure(400, "printerId is required");
			return;
		}
		String printerId = id.asText();
		submitPrinterIo(callback, "getPrintJobPreview for '" + printerId + "'", () ->
		{
			ObjectNode json = printJobCoordinator.previewJson(printerId);
			if (json == null)
				throw new NoSuchElementException("No print job on " + printerId);
			return json.toString();
		});
	}

	/**
	 * Sends a project's slice to its printer and starts it. See {@link BridgeContract#CMD_SEND_TO_PRINTER}.
	 * Extracting the gcode takes long enough that it can't run on the CEF thread, so it runs on
	 * {@code printerIo}; the transfer itself runs on {@code PrinterSubsystem}'s own workers, so
	 * {@code printerIo} is free again as soon as it has started. The reply is sent when the printer has
	 * been told to start.
	 */
	public void handleSendToPrinter(JsonNode msg, CefQueryCallback callback)
	{
		String projectId = projectIdOf(msg);
		printerIo.submit(() ->
		{
			try
			{
				printJobCoordinator.sendToPrinter(projectId).whenComplete((ok, error) -> replyWhenDone(callback, "sendToPrinter", error));
			}
			catch (RuntimeException e)
			{
				failFromException(callback, "sendToPrinter", e);
			}
		});
	}

	/**
	 * Saves a project's slice to a file the user picks. See {@link BridgeContract#CMD_EXPORT_GCODE}.
	 * Three phases, so that nothing slow runs on the EDT or the CEF thread and a project that can't be
	 * exported is refused before a dialog is shown: check the project on {@code printerIo}, ask for a
	 * file on the EDT (Rule B-4), then write it on {@code printerIo}. The concrete project id from the
	 * first phase is used for the last, so switching projects while the dialog is open exports the
	 * project the user asked about. {@code .gcode} is appended here because
	 * {@link FileDialog#setFilenameFilter} has no effect in SAVE mode on at least macOS.
	 */
	public void handleExportGcode(JsonNode msg, CefQueryCallback callback)
	{
		String requestedId = projectIdOf(msg);
		printerIo.submit(() ->
		{
			ProjectCoordinator.GcodeExportTarget target;
			try
			{
				target = projectCoordinator.gcodeExportTarget(requestedId);
			}
			catch (RuntimeException e)
			{
				failFromException(callback, "exportGcode", e);
				return;
			}

			SwingUtilities.invokeLater(() -> {
				FileDialog dialog = new FileDialog(ownerFrame, "Export G-code", FileDialog.SAVE);
				dialog.setDirectory(target.directory().toString());
				dialog.setFile(target.projectName() + GCODE_EXTENSION);
				showNativeDialog(dialog);
				String fileName = dialog.getFile();
				if (fileName == null)
				{
					callback.failure(0, "cancelled");
					return;
				}

				String named = fileName.toLowerCase(java.util.Locale.ROOT).endsWith(GCODE_EXTENSION)
					? fileName
					: fileName + GCODE_EXTENSION;
				Path destination = Path.of(dialog.getDirectory(), named);
				submitPrinterIo(callback, "exportGcode to '" + destination + "'", () ->
				{
					projectCoordinator.exportGcode(target.projectId(), destination);
					return "{}";
				});
			});
		});
	}

	/** Pauses the active printer's print. See {@link BridgeContract#CMD_PAUSE_PRINT}. */
	public void handlePausePrint(CefQueryCallback callback)
	{
		submitPrinterIo(callback, "pausePrint", () ->
		{
			printJobCoordinator.pause();
			return "{}";
		});
	}

	/** Resumes the active printer's paused print. See {@link BridgeContract#CMD_RESUME_PRINT}. */
	public void handleResumePrint(CefQueryCallback callback)
	{
		submitPrinterIo(callback, "resumePrint", () ->
		{
			printJobCoordinator.resume();
			return "{}";
		});
	}

	/**
	 * Cancels the active printer's print. See {@link BridgeContract#CMD_CANCEL_PRINT}. Over USB the
	 * cancel waits for the printer to settle, so the reply comes from the future, not {@code printerIo}.
	 */
	public void handleCancelPrint(CefQueryCallback callback)
	{
		printerIo.submit(() ->
		{
			try
			{
				printJobCoordinator.cancel().whenComplete((ok, error) -> replyWhenDone(callback, "cancelPrint", error));
			}
			catch (RuntimeException e)
			{
				failFromException(callback, "cancelPrint", e);
			}
		});
	}

	/** Replies {@code {}} for a finished printer operation, or maps its failure like {@link #failFromException}. */
	static void replyWhenDone(CefQueryCallback callback, String opLabel, Throwable error)
	{
		if (error == null)
		{
			callback.success("{}");
			return;
		}
		Throwable cause = error;
		while (cause instanceof CompletionException && cause.getCause() != null)
			cause = cause.getCause();
		// A transfer stopped by the user, a Root that can't be reached and a printer that never settled are
		// conditions the user can act on, not faults in the app.
		if (cause instanceof java.util.concurrent.CancellationException)
			callback.failure(409, "The print was cancelled");
		else if (cause instanceof org.rbxslicer.printer.manager.PrinterConnectionException
				|| cause instanceof java.util.concurrent.TimeoutException)
			callback.failure(409, cause.getMessage());
		else
			failFromException(callback, opLabel, cause);
	}

	/** Stops one project's running slice. See {@link BridgeContract#CMD_CANCEL_SLICE}. */
	public void handleCancelSlice(JsonNode msg, CefQueryCallback callback)
	{
		projectCoordinator.cancelSlice(projectIdOf(msg));
		callback.success("{}");
	}

	/**
	 * Opens a native SAVE-mode file dialog and, on a typed name, creates a new project there
	 * against the active printer — the "Create new project" branch of the "Add project" sidebar
	 * footer action (see {@link #handleOpenProject} for its sibling "Open existing project"
	 * branch). See {@link BridgeContract#CMD_CREATE_PROJECT}. Same two-phase shape as
	 * {@link #handleCreateLibrary}: {@code setFilenameFilter} has no effect in SAVE mode on at
	 * least macOS, so {@code .rbxproj} is appended here rather than relied on from the dialog. The
	 * dialog runs on the EDT (Rule B-4); the actual {@link ProjectCoordinator#createProject} call
	 * is dispatched onto {@code printerIo} via {@link #submitPrinterIo}, which already maps
	 * {@link NoSuchElementException} (no active printer) to 404 and {@link IllegalArgumentException}
	 * (path already exists) to 400.
	 */
	public void handleCreateProject(JsonNode msg, CefQueryCallback callback)
	{
		SwingUtilities.invokeLater(() -> {
			FileDialog dialog = new FileDialog(ownerFrame, "New project", FileDialog.SAVE);
			showNativeDialog(dialog);
			String fileName = dialog.getFile();
			if (fileName == null)
			{
				callback.failure(0, "cancelled");
				return;
			}

			String baseName = fileName.toLowerCase(java.util.Locale.ROOT).endsWith(RbxprojFile.EXTENSION)
				? fileName.substring(0, fileName.length() - RbxprojFile.EXTENSION.length())
				: fileName;
			Path targetPath = Path.of(dialog.getDirectory(), baseName + RbxprojFile.EXTENSION);
			submitPrinterIo(callback, "createProject for '" + targetPath + "'", () ->
			{
				projectCoordinator.createProject(targetPath, baseName);
				return "{}";
			});
		});
	}

	/**
	 * Opens a native file dialog restricted to {@code .rbxproj} files and, on a selection,
	 * registers it on the active printer's project list — the "Open existing project" branch of
	 * the "Add project" sidebar footer action (see {@link #handleCreateProject} for its sibling
	 * "Create new project" branch). See {@link BridgeContract#CMD_OPEN_PROJECT}. Same two-phase
	 * shape as {@link #handleOpenLibrary}.
	 */
	public void handleOpenProject(JsonNode msg, CefQueryCallback callback)
	{
		ProjectCoordinator.OpenTarget target = null;
		if (msg.hasNonNull("target"))
		{
			String kind = msg.get("target").path("kind").asText("");
			String identity = textOrNull(msg.get("target"), "identity");
			if ("current".equals(kind))
				target = new ProjectCoordinator.OpenTarget.Current();
			else if ("virtual".equals(kind))
				target = new ProjectCoordinator.OpenTarget.NewVirtual();
			else if ("printer".equals(kind) && identity != null)
				target = new ProjectCoordinator.OpenTarget.Printer(identity);
			else
			{
				callback.failure(400, "'target' needs a kind of current, virtual, or printer with an identity");
				return;
			}
		}
		ProjectCoordinator.OpenTarget chosen = target;

		if (msg.hasNonNull("path"))
		{
			Path requested = requestedPath(msg.get("path").asText(), RbxprojFile.EXTENSION, callback);
			if (requested != null)
				openProjectArchive(requested, chosen, callback);
			return;
		}

		SwingUtilities.invokeLater(() -> {
			FileDialog dialog = new FileDialog(ownerFrame, "Open project", FileDialog.LOAD);
			dialog.setFilenameFilter((dir, name) -> name.toLowerCase(java.util.Locale.ROOT).endsWith(RbxprojFile.EXTENSION));
			showNativeDialog(dialog);
			String fileName = dialog.getFile();
			if (fileName == null)
			{
				callback.failure(0, "cancelled");
				return;
			}

			openProjectArchive(Path.of(dialog.getDirectory(), fileName), chosen, callback);
		});
	}

	private void openProjectArchive(Path rbxprojPath, ProjectCoordinator.OpenTarget target, CefQueryCallback callback)
	{
		submitPrinterIo(callback, "openProject for '" + rbxprojPath + "'", () ->
			projectCoordinator.openProject(rbxprojPath, target)
					.map(choice -> ProjectJson.printerChoiceResponse(choice).toString())
					.orElse("{}"));
	}

	/**
	 * Starts pushing the active printer's live temperature/head/reel/door detail for the Monitor
	 * idle status page. See {@link BridgeContract#CMD_START_PRINTER_DETAIL}.
	 */
	public void handleStartPrinterDetail(JsonNode msg, CefQueryCallback callback)
	{
		submitPrinterIo(callback, "startPrinterDetail", () -> monitorCoordinator.startPrinterDetail().toString());
	}

	/**
	 * Starts the Camera tab's snapshot feed for the active printer. See
	 * {@link BridgeContract#CMD_START_CAMERA_FEED}. Returns as soon as the feed is scheduled — the
	 * snapshots are taken on the feed's own thread, so nothing here waits on the Root.
	 */
	public void handleStartCameraFeed(CefQueryCallback callback)
	{
		submitPrinterIo(callback, "startCameraFeed", () ->
		{
			monitorCoordinator.startCameraFeed();
			return "{}";
		});
	}

	/**
	 * Stops the feed {@link #handleStartCameraFeed} started. See
	 * {@link BridgeContract#CMD_STOP_CAMERA_FEED}.
	 */
	public void handleStopCameraFeed(CefQueryCallback callback)
	{
		submitPrinterIo(callback, "stopCameraFeed", () ->
		{
			monitorCoordinator.stopCameraFeed();
			return "{}";
		});
	}

	/**
	 * Stops whatever detail push {@link #handleStartPrinterDetail} started. See
	 * {@link BridgeContract#CMD_STOP_PRINTER_DETAIL}. Every close/navigate-away route the
	 * Monitor idle status page has must call this — see that constant's Javadoc.
	 */
	public void handleStopPrinterDetail(JsonNode msg, CefQueryCallback callback)
	{
		submitPrinterIo(callback, "stopPrinterDetail", () ->
		{
			monitorCoordinator.stopPrinterDetail();
			return "{}";
		});
	}

	/**
	 * Sets the active printer's chamber light. See {@link BridgeContract#CMD_SET_CHAMBER_LIGHT}.
	 */
	public void handleSetChamberLight(JsonNode msg, CefQueryCallback callback)
	{
		JsonNode on = msg.path("on");
		if (!on.isBoolean())
		{
			callback.failure(400, "'on' must be a boolean");
			return;
		}
		boolean daylight = msg.path("daylight").asBoolean(false);
		submitPrinterIo(callback, "setChamberLight", () ->
		{
			monitorCoordinator.setChamberLight(on.asBoolean(), daylight);
			return "{}";
		});
	}

	/**
	 * Sets the active printer's head light. See {@link BridgeContract#CMD_SET_HEAD_LIGHT}.
	 */
	public void handleSetHeadLight(JsonNode msg, CefQueryCallback callback)
	{
		JsonNode on = msg.path("on");
		if (!on.isBoolean())
		{
			callback.failure(400, "'on' must be a boolean");
			return;
		}
		submitPrinterIo(callback, "setHeadLight", () ->
		{
			monitorCoordinator.setHeadLight(on.asBoolean());
			return "{}";
		});
	}

	/**
	 * Homes all axes of the active printer. See {@link BridgeContract#CMD_HOME_ALL}.
	 */
	public void handleHomeAll(CefQueryCallback callback)
	{
		submitPrinterIo(callback, "homeAll", () ->
		{
			monitorCoordinator.homeAll();
			return "{}";
		});
	}

	/** Largest jog the dial offers, mm — a bigger request is a client bug, not a long move. */
	private static final double MAX_JOG_MM = 50;

	/**
	 * Jogs one axis of the active printer. See {@link BridgeContract#CMD_JOG_AXIS}.
	 */
	public void handleJogAxis(JsonNode msg, CefQueryCallback callback)
	{
		String axis = msg.path("axis").asText("");
		if (!axis.matches("[xyzXYZ]"))
		{
			callback.failure(400, "'axis' must be x, y or z");
			return;
		}
		JsonNode distanceNode = msg.path("distance");
		double distance = distanceNode.asDouble(0);
		if (!distanceNode.isNumber() || !Double.isFinite(distance) || distance == 0 || Math.abs(distance) > MAX_JOG_MM)
		{
			callback.failure(400, "'distance' must be a non-zero number of at most " + (int) MAX_JOG_MM + " mm");
			return;
		}
		submitPrinterIo(callback, "jogAxis", () ->
		{
			monitorCoordinator.jogAxis(axis, distance);
			return "{}";
		});
	}

	/**
	 * Sets one heater's target on the active printer. See {@link BridgeContract#CMD_SET_HEATER_TARGET}.
	 */
	public void handleSetHeaterTarget(JsonNode msg, CefQueryCallback callback)
	{
		String heater = msg.path("heater").asText("");
		JsonNode targetNode = msg.path("target");
		if (!targetNode.isIntegralNumber())
		{
			callback.failure(400, "'target' must be an integer");
			return;
		}
		int target = targetNode.asInt();
		submitPrinterIo(callback, "setHeaterTarget", () ->
		{
			monitorCoordinator.setHeaterTarget(heater, target);
			return "{}";
		});
	}

	/**
	 * Switches a nozzle or the bed of the active printer on or off. See
	 * {@link BridgeContract#CMD_SET_HEATER_ON}.
	 */
	public void handleSetHeaterOn(JsonNode msg, CefQueryCallback callback)
	{
		String heater = msg.path("heater").asText("");
		JsonNode on = msg.path("on");
		if (!on.isBoolean())
		{
			callback.failure(400, "'on' must be a boolean");
			return;
		}
		submitPrinterIo(callback, "setHeaterOn", () ->
		{
			monitorCoordinator.setHeaterOn(heater, on.asBoolean());
			return "{}";
		});
	}

	/**
	 * Homes one axis of the active printer. See {@link BridgeContract#CMD_HOME_AXIS}.
	 */
	public void handleHomeAxis(JsonNode msg, CefQueryCallback callback)
	{
		String axis = msg.path("axis").asText("");
		if (!axis.matches("[xyzXYZ]"))
		{
			callback.failure(400, "'axis' must be x, y or z");
			return;
		}
		submitPrinterIo(callback, "homeAxis", () ->
		{
			monitorCoordinator.homeAxis(axis);
			return "{}";
		});
	}

	/**
	 * Ejects the filament on one reel of the active printer. See {@link BridgeContract#CMD_EJECT_FILAMENT}.
	 */
	public void handleEjectFilament(JsonNode msg, CefQueryCallback callback)
	{
		JsonNode reel = msg.path("reel");
		if (!reel.isInt() || reel.asInt() < 0 || reel.asInt() > 1)
		{
			callback.failure(400, "'reel' must be 0 or 1");
			return;
		}
		submitPrinterIo(callback, "ejectFilament", () ->
		{
			monitorCoordinator.ejectFilament(reel.asInt());
			return "{}";
		});
	}

	/**
	 * Ejects the active printer's print head. See {@link BridgeContract#CMD_REMOVE_HEAD}.
	 */
	public void handleRemoveHead(CefQueryCallback callback)
	{
		submitPrinterIo(callback, "removeHead", () ->
		{
			monitorCoordinator.removeHead();
			return "{}";
		});
	}

	/**
	 * Fits a library print head to the active virtual printer. See {@link BridgeContract#CMD_SET_VIRTUAL_HEAD}.
	 */
	public void handleSetVirtualHead(JsonNode msg, CefQueryCallback callback)
	{
		String head = textOrNull(msg, "head");
		if (head == null || head.isBlank())
		{
			callback.failure(400, "head is required");
			return;
		}
		submitPrinterIo(callback, "setVirtualHead '" + head + "'", () ->
		{
			printerDiscoveryCoordinator.setVirtualHead(head);
			return "{}";
		});
	}

	/**
	 * Loads or empties one reel of the active virtual printer. See {@link BridgeContract#CMD_SET_VIRTUAL_REEL}.
	 */
	public void handleSetVirtualReel(JsonNode msg, CefQueryCallback callback)
	{
		JsonNode reel = msg.path("reel");
		if (!reel.isInt() || reel.asInt() < 0 || reel.asInt() > 1)
		{
			callback.failure(400, "'reel' must be 0 or 1");
			return;
		}
		String material = textOrNull(msg, "material");
		submitPrinterIo(callback, "setVirtualReel " + reel.asInt(), () ->
		{
			printerDiscoveryCoordinator.setVirtualReel(reel.asInt(), material);
			return "{}";
		});
	}

	/** Reads the printing preferences. See {@link BridgeContract#CMD_GET_PRINTING_PREFERENCES}. */
	public void handleGetPrintingPreferences(CefQueryCallback callback)
	{
		submitPrinterIo(callback, "getPrintingPreferences",
			() -> printerDiscoveryCoordinator.printingPreferencesJson().toString());
	}

	/** Sets a printing preference. See {@link BridgeContract#CMD_SET_PRINTING_PREFERENCE}. */
	public void handleSetPrintingPreference(JsonNode msg, CefQueryCallback callback)
	{
		JsonNode enforce = msg.path("enforceHardenedHeadForFilled");
		JsonNode safety = msg.path("safetyFeaturesEnabled");
		if (enforce.isMissingNode() && safety.isMissingNode())
		{
			callback.failure(400, "'enforceHardenedHeadForFilled' or 'safetyFeaturesEnabled' is required");
			return;
		}
		if (!enforce.isMissingNode() && !enforce.isBoolean())
		{
			callback.failure(400, "'enforceHardenedHeadForFilled' must be a boolean");
			return;
		}
		if (!safety.isMissingNode() && !safety.isBoolean())
		{
			callback.failure(400, "'safetyFeaturesEnabled' must be a boolean");
			return;
		}
		submitPrinterIo(callback, "setPrintingPreference", () ->
		{
			if (enforce.isBoolean())
				printerDiscoveryCoordinator.setEnforceHardenedHeadForFilled(enforce.asBoolean());
			if (safety.isBoolean())
				printerDiscoveryCoordinator.setSafetyFeaturesEnabled(safety.asBoolean());
			return printerDiscoveryCoordinator.printingPreferencesJson().toString();
		});
	}

	/**
	 * A unit of work that touches {@link PrinterPanelCoordinator}/{@link PrinterDiscoveryCoordinator}/
	 * {@link ProjectCoordinator}/{@link MonitorCoordinator} and returns the JSON response body — the
	 * shape every {@code printerIo}-dispatched handler below reduces to.
	 */
	@FunctionalInterface
	private interface PrinterIoTask
	{
		String run() throws Exception;
	}

	/**
	 * Runs {@code task} on {@code printerIo} and replies with its result, mapping
	 * {@link NoSuchElementException} to 404, {@link IllegalArgumentException} to 400 and
	 * {@link IllegalStateException} to 409 (a printer command that can't run right now) — the
	 * submit/try-catch/log scaffold {@link #handleAddVirtualPrinter}/{@link #handleSetActivePrinter}/
	 * {@link #handleRemovePrinter}/{@link #handleCloseProject}/{@link #handleStartPrinterDetail}/
	 * {@link #handleStopPrinterDetail} would otherwise each repeat verbatim. A handler whose
	 * task never throws one of the mapped types simply never hits that branch — safe to share
	 * across handlers with different exception vocabularies.
	 */
	private void submitModelImport(CefQueryCallback callback, String opLabel, PrinterIoTask task)
	{
		modelImport.submit(() ->
		{
			try
			{
				callback.success(task.run());
			}
			catch (Exception e)
			{
				failFromException(callback, opLabel, e);
			}
		});
	}

	/**
	 * Shows a native file dialog (blocking) and, once it is dismissed, tells the page — which has
	 * kept itself greyed out since it issued the command — that it may stop. Runs on the EDT.
	 * See {@link BridgeContract#PUSH_NATIVE_DIALOG_CLOSED}.
	 */
	private void showNativeDialog(FileDialog dialog)
	{
		try
		{
			dialog.setVisible(true);
		}
		finally
		{
			browserPanel.pushNativeDialogClosed();
		}
	}

	/** Waits for work handed to another thread, rethrowing its own exception so failures map as usual. */
	private static <T> T result(Future<T> future) throws Exception
	{
		try
		{
			return future.get();
		}
		catch (java.util.concurrent.ExecutionException e)
		{
			if (e.getCause() instanceof Exception cause)
				throw cause;
			throw e;
		}
	}

	private void submitPrinterIo(CefQueryCallback callback, String opLabel, PrinterIoTask task)
	{
		printerIo.submit(() ->
		{
			try
			{
				callback.success(task.run());
			}
			catch (Exception e)
			{
				failFromException(callback, opLabel, e);
			}
		});
	}

	/** Maps {@link NoSuchElementException} to 404, {@link IllegalArgumentException} to 400,
	 *  {@link IllegalStateException} to 409 and anything else to a logged 500. */
	private static void failFromException(CefQueryCallback callback, String opLabel, Throwable e)
	{
		if (e instanceof NoSuchElementException)
			callback.failure(404, e.getMessage());
		else if (e instanceof IllegalArgumentException)
			callback.failure(400, e.getMessage());
		else if (e instanceof IllegalStateException)
			callback.failure(409, e.getMessage());
		else
		{
			LOGGER.error("{} failed", opLabel, e);
			callback.failure(500, String.valueOf(e.getMessage()));
		}
	}

	/** The full model library state, marshalled the same way for a plain read and after a write. */
	private String modelLibraryStateJson()
	{
		return ModelJson.modelLibraryStateJson(modelLibraryManager).toString();
	}

	/**
	 * Same as {@link #modelLibraryStateJson()}, stamped with an extra {@code libraryId} field
	 * naming {@code selectedLibraryId} — {@link #handleOpenLibrary}/{@link #handleCreateLibrary}'s
	 * response shape, so the UI can select the library it just opened/created in the sidebar
	 * (see {@link BridgeContract#CMD_OPEN_LIBRARY}).
	 */
	private String modelLibraryStateJson(String selectedLibraryId)
	{
		ObjectNode state = ModelJson.modelLibraryStateJson(modelLibraryManager);
		state.put("libraryId", selectedLibraryId);
		return state.toString();
	}

	/** The Settings &gt; Libraries page's data, marshalled the same way for a plain read and after a write. */
	private String libraryPreferencesJson()
	{
		return ModelJson.libraryPreferencesJson(modelLibraryManager, modelLibraryRegistryStore).toString();
	}

	/** {@code msg.path(field).asText(null)}, but treats an explicit JSON {@code null} the same as
	 *  a missing field: {@link JsonNode#asText(String)}'s fallback never fires for a
	 *  {@code NullNode}, which reports the literal string {@code "null"} instead of the real
	 *  {@code null} a caller checking for a required field would expect. */
	private static String textOrNull(JsonNode msg, String field)
	{
		JsonNode node = msg.path(field);
		return node.isNull() ? null : node.asText(null);
	}
}
