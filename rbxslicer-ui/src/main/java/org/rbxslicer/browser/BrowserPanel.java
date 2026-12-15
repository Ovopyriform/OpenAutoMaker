package org.rbxslicer.browser;

import java.awt.AWTEvent;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Frame;
import java.awt.IllegalComponentStateException;
import java.awt.Point;
import java.awt.Toolkit;
import java.awt.event.AWTEventListener;
import java.awt.event.MouseEvent;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import javax.swing.Action;
import javax.swing.JPanel;
import javax.swing.RootPaneContainer;
import javax.swing.SwingUtilities;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.cef.CefApp;
import org.cef.CefClient;
import org.cef.CefSettings.LogSeverity;
import org.cef.browser.CefBrowser;
import org.cef.browser.CefFrame;
import org.cef.browser.CefMessageRouter;
import org.cef.browser.CefMessageRouter.CefMessageRouterConfig;
import org.cef.handler.CefContextMenuHandlerAdapter;
import org.cef.handler.CefDisplayHandlerAdapter;
import org.cef.handler.CefLifeSpanHandlerAdapter;
import org.cef.handler.CefLoadHandlerAdapter;
import org.cef.handler.CefRequestHandler;
import org.cef.handler.CefRequestHandlerAdapter;
import org.cef.handler.CefResourceHandler;
import org.cef.handler.CefResourceRequestHandler;
import org.cef.handler.CefResourceRequestHandlerAdapter;
import org.cef.callback.CefContextMenuParams;
import org.cef.callback.CefMenuModel;
import org.cef.misc.BoolRef;
import org.cef.network.CefRequest;

import com.jetbrains.WindowDecorations.CustomTitleBar;

import org.rbxslicer.material.MaterialLibraryManager;
import org.rbxslicer.printhead.PrintHeadLibraryManager;
import org.rbxslicer.settings.SettingsStore;
import org.rbxslicer.model.ModelLibraryManager;
import org.rbxslicer.model.ModelLibraryRegistryStore;

/**
 * Swing panel hosting the JCEF browser (windowed / heavyweight rendering).
 *
 * <p>Architectural rules honoured:
 * <ul>
 *   <li>J-1: windowed mode ({@code windowless_rendering_enabled = false}), set in
 *       {@link org.rbxslicer.App}; JCEF renders natively and delivers a ready-to-use
 *       AWT {@link java.awt.Component} via {@link CefBrowser#getUIComponent()}
 *   <li>J-2: single browser instance per app lifetime
 *   <li>J-3: CEF singleton built before this panel; {@link CefApp} calls run on the EDT
 *   <li>J-4: {@code app://} scheme served via {@link CefResourceRequestHandler#getResourceHandler}
 *   <li>J-5: clean shutdown via {@link #dispose()}
 *   <li>J-6: render-process crash recovery with reload-loop guard
 *   <li>J-7: JS console forwarded to Java logger
 *   <li>J-8: default context menu suppressed in production; popups refused
 *   <li>J-9: loading overlay hidden on {@code onLoadEnd}
 *   <li>B-2: single named {@code javaCall} router
 *   <li>S-1: navigation allowlist (app:// + localhost)
 *   <li>S-4: remote DevTools only in dev mode
 * </ul>
 *
 * <p>Browser creation happens synchronously on the EDT in the constructor — JCEF's
 * {@code CefBrowser} calls are thread-safe and do not require deferring to a separate
 * CEF thread the way the previous CEFFX binding did.
 */
public class BrowserPanel extends JPanel
{
	private static final Logger LOGGER = LogManager.getLogger();
	private static final ObjectMapper MAPPER = new ObjectMapper();

	/** Guard against infinite crash-reload loops (Rule J-6). */
	private static final int MAX_CRASH_RELOADS = 3;
	private static final long CRASH_WINDOW_MS = 10_000;

	private final CefClient client;
	private final CefBrowser browser;
	private final AppBridge appBridge;
	private final boolean isDev;
	private final MaterialLibraryManager materialLibraryManager;
	private final PrintHeadLibraryManager printHeadLibraryManager;
	private final ModelLibraryManager modelLibraryManager;
	private final ModelLibraryRegistryStore modelLibraryRegistryStore;
	private final PrinterPanelCoordinator printerPanelCoordinator;
	private final PrinterDiscoveryCoordinator printerDiscoveryCoordinator;
	private final ProjectCoordinator projectCoordinator;
	private final SettingsStore settingsStore;
	private final MonitorCoordinator monitorCoordinator;
	private final PrintJobCoordinator printJobCoordinator;
	private final NotificationCoordinator notificationCoordinator;
	/** The strip's clickable page parts; {@code null} off JBR, where there is no custom title bar. */
	private volatile Consumer<ChromePalette> paletteSink;
	private final TitleBarHotspots titleBarHotspots;
	private final AWTEventListener titleBarMouseListener;
	private final Frame ownerFrame;

	private int crashCount = 0;
	private long lastCrashTimeMs = 0;

	/** Files the OS asked the app to open; set once by MainWindow, drained once the page is ready. */
	private volatile OpenFileQueue openFiles;

	/**
	 * Creates the panel and its browser.
	 *
	 * @param cefApp         the already-initialised {@link CefApp} singleton (see {@code App.java})
	 * @param ownerFrame     used by bridge commands that open native dialogs
	 * @param loadUrl        URL to load (production: {@code app://ui/index.html};
	 *                       dev: {@code http://localhost:5173})
	 * @param titleBar       the frame's custom title bar, or {@code null} off JBR (see
	 *                       {@link org.rbxslicer.shell.MainWindow})
	 * @param loadingOverlay overlay hidden when the first load completes (Rule J-9)
	 * @param showAboutAction shows the native About dialog (win/linux's {@code CMD_SHOW_ABOUT})
	 * @param materialLibraryManager backs {@code CMD_GET_MATERIALS} (Rule B-5)
	 * @param printHeadLibraryManager backs {@code CMD_GET_PRINT_HEADS} (Rule B-5)
	 * @param modelLibraryManager backs {@code CMD_GET_MODEL_LIBRARIES} (Rule B-5)
	 * @param modelLibraryRegistryStore backs {@code CMD_GET_LIBRARY_PREFERENCES} (Rule B-5)
	 * @param printerPanelCoordinator backs the printers-panel commands and pushes
	 *        {@code printers}/{@code activePrinterId} state via {@link #pushStateUpdate} (Rule B-6)
	 * @param printerDiscoveryCoordinator backs the printer-discovery commands and pushes
	 *        {@code discovery} state via {@link #pushStateUpdate} (Rule B-6)
	 * @param projectCoordinator backs {@code CMD_CLOSE_PROJECT} and pushes {@code projects} state
	 *        via {@link #pushStateUpdate} (Rule B-6)
	 * @param monitorCoordinator backs the Monitor idle status page's printer-detail commands
	 *        and pushes {@code printerState} state via {@link #pushStateUpdate} (Rule B-6)
	 * @param printJobCoordinator backs the send-to-printer and pause/resume/cancel commands and pushes
	 *        {@code printJobs} state via {@link #pushStateUpdate} (Rule B-6)
	 * @param notificationCoordinator backs the notification commands and pushes {@code notifications}
	 *        state via {@link #pushStateUpdate} (Rule B-6)
	 * @param settingsStore backs {@code CMD_GET_APPEARANCE_PREFERENCES} and the handshake's {@code theme}
	 */
	public BrowserPanel(CefApp cefApp, Frame ownerFrame, String loadUrl, CustomTitleBar titleBar,
		Runnable loadingOverlay, Runnable showAboutAction, MaterialLibraryManager materialLibraryManager,
		PrintHeadLibraryManager printHeadLibraryManager, ModelLibraryManager modelLibraryManager,
		ModelLibraryRegistryStore modelLibraryRegistryStore,
		PrinterPanelCoordinator printerPanelCoordinator, PrinterDiscoveryCoordinator printerDiscoveryCoordinator,
		ProjectCoordinator projectCoordinator, MonitorCoordinator monitorCoordinator,
		PrintJobCoordinator printJobCoordinator, NotificationCoordinator notificationCoordinator,
		SettingsStore settingsStore)
	{
		super(new BorderLayout());
		this.isDev = loadUrl.startsWith("http://");
		this.materialLibraryManager = materialLibraryManager;
		this.printHeadLibraryManager = printHeadLibraryManager;
		this.modelLibraryManager = modelLibraryManager;
		this.modelLibraryRegistryStore = modelLibraryRegistryStore;
		this.printerPanelCoordinator = printerPanelCoordinator;
		this.printerDiscoveryCoordinator = printerDiscoveryCoordinator;
		this.projectCoordinator = projectCoordinator;
		this.monitorCoordinator = monitorCoordinator;
		this.printJobCoordinator = printJobCoordinator;
		this.notificationCoordinator = notificationCoordinator;
		this.settingsStore = settingsStore;
		this.ownerFrame = ownerFrame;
		this.titleBarHotspots = titleBar == null ? null : new TitleBarHotspots(titleBar, this::pushTitleBarPress);
		this.titleBarMouseListener = this::onAwtMouse;

		LOGGER.info("Creating client for {}", loadUrl);
		client = cefApp.createClient();

		wireDisplayHandler();
		wireLoadHandler(loadingOverlay);
		appBridge = wireMessageRouter(ownerFrame, titleBar, showAboutAction);
		wireRequestHandler();
		wireContextMenuHandler();
		wirePopupBlocker();

		// windowed browser — false = not OSR (Rule J-1)
		browser = client.createBrowser(loadUrl, false, false);
		LOGGER.info("Browser created: {}", browser);

		// Now that browser exists, pushStateUpdate is safe to call — wire both coordinators' push
		// sinks here rather than in wireMessageRouter (Rule B-6). A push before the page's JS has
		// registered window.__appBridge is silently lost either way; CMD_GET_APP_STATE's handshake
		// hydration (see AppBridge#handleGetAppState) is what covers that gap, not wiring timing.
		printerPanelCoordinator.setStateSink(this::pushStateUpdate);
		printerDiscoveryCoordinator.setStateSink(this::pushStateUpdate);
		projectCoordinator.setStateSink(this::pushStateUpdate);
		monitorCoordinator.setStateSink(this::pushStateUpdate);
		printJobCoordinator.setStateSink(this::pushStateUpdate);
		notificationCoordinator.setStateSink(this::pushStateUpdate);

		add(browser.getUIComponent(), BorderLayout.CENTER);
		applyWindowBackground(Color.decode(settingsStore.getWindowBackground()));

		if (titleBarHotspots != null)
			Toolkit.getDefaultToolkit().addAWTEventListener(titleBarMouseListener,
				AWTEvent.MOUSE_EVENT_MASK | AWTEvent.MOUSE_MOTION_EVENT_MASK);
	}

	// -------------------------------------------------------------------------
	// Public API
	// -------------------------------------------------------------------------

	/**
	 * Pushes a menu action to the JS layer (Rule M-1).
	 * Safe to call from any thread.
	 */
	public void pushMenuAction(String action)
	{
		LOGGER.debug("Pushing menu action to JS: {}", action);
		browser.executeJavaScript(
			BridgeContract.PUSH_MENU_ACTION + "(" + quote(action) + ")",
			browser.getURL(), 0);
	}

	/**
	 * Runs a native editing command on the focused frame (falling back to the main frame). Chromium
	 * itself no-ops cut/paste/undo/redo on a non-editable target, so a read-only value still only
	 * supports copy. Safe to call from any thread.
	 *
	 * @param op one of {@link BridgeContract#EDIT_OPS}
	 */
	public void edit(String op)
	{
		CefFrame frame = browser.getFocusedFrame();
		if (frame == null)
			frame = browser.getMainFrame();
		LOGGER.debug("Edit command: {}", op);
		switch (op)
		{
			case "undo" -> frame.undo();
			case "redo" -> frame.redo();
			case "cut" -> frame.cut();
			case "copy" -> frame.copy();
			case "paste" -> frame.paste();
			case "selectAll" -> frame.selectAll();
			default -> LOGGER.warn("Unknown edit op: {}", op);
		}
	}

	/**
	 * Colours the frame, this panel and the browser's AWT component, which show wherever the page has
	 * not painted. Safe to call from any thread.
	 */
	public void setWindowBackground(Color colour)
	{
		SwingUtilities.invokeLater(() -> applyWindowBackground(colour));
	}

	/** Sets what paints the shell's own chrome from the page's palette; none on macOS. */
	public void setPaletteSink(Consumer<ChromePalette> sink)
	{
		this.paletteSink = sink;
	}

	/** Hands the page's palette to the shell's chrome. Safe to call from any thread. */
	void applyChromePalette(ChromePalette palette)
	{
		Consumer<ChromePalette> sink = paletteSink;
		if (sink != null)
			SwingUtilities.invokeLater(() -> sink.accept(palette));
	}

	private void applyWindowBackground(Color colour)
	{
		if (ownerFrame instanceof RootPaneContainer window)
			window.getContentPane().setBackground(colour);
		ownerFrame.setBackground(colour);
		setBackground(colour);
		browser.getUIComponent().setBackground(colour);
	}

	/**
	 * Pushes a state update JSON to the JS layer (Rule B-6).
	 * Safe to call from any thread.
	 *
	 * @param stateJson a JSON string (serialise via Jackson — never raw user input, Rule S-2)
	 */
	public void pushStateUpdate(String stateJson)
	{
		LOGGER.debug("Pushing state update to JS");
		browser.executeJavaScript(
			BridgeContract.PUSH_STATE_UPDATE + "(" + stateJson + ")",
			browser.getURL(), 0);
	}

	/** Wires built menu items into the bridge so JS {@code setMenuState} calls can reach them (Rule M-3). */
	public void setMenuItems(Map<String, Action> menuItems)
	{
		appBridge.setMenuItems(menuItems);
	}

	/** Sets where files the OS asked the app to open are delivered once the page is ready. */
	public void setOpenFileQueue(OpenFileQueue openFiles)
	{
		this.openFiles = openFiles;
	}

	/**
	 * The page has completed the bridge handshake (called by {@link AppBridge#handleHandshake}), so
	 * {@link BridgeContract#PUSH_OPEN_FILES} has a receiver: deliver everything held so far, and
	 * everything from now on, straight through. Safe to call again if the page reloads.
	 */
	void bridgeReady()
	{
		OpenFileQueue queue = openFiles;
		if (queue != null)
			queue.setSink(this::pushOpenFiles);
	}

	/**
	 * Pushes files the OS asked the app to open to the JS layer, which opens each by type.
	 * Safe to call from any thread.
	 */
	void pushOpenFiles(List<Path> files)
	{
		LOGGER.debug("Pushing {} file(s) to open to JS", files.size());
		String json;
		try
		{
			json = MAPPER.writeValueAsString(files.stream().map(Path::toString).toList());
		}
		catch (Exception e)
		{
			LOGGER.error("Could not serialise the files to open", e);
			return;
		}
		browser.executeJavaScript(BridgeContract.PUSH_OPEN_FILES + "(" + json + ")", browser.getURL(), 0);
	}

	/**
	 * Tells the page a native file dialog has closed, so it can stop greying itself out (see
	 * {@link BridgeContract#PUSH_NATIVE_DIALOG_CLOSED}). Safe to call from any thread.
	 */
	void pushNativeDialogClosed()
	{
		browser.executeJavaScript(BridgeContract.PUSH_NATIVE_DIALOG_CLOSED + "()", browser.getURL(), 0);
	}

	/**
	 * Replaces the clickable parts of the page that sit in the custom title bar strip. A no-op off JBR.
	 * Safe to call from any thread.
	 */
	void setTitleBarHotspots(List<TitleBarHotspots.Hotspot> hotspots)
	{
		if (titleBarHotspots != null)
			titleBarHotspots.set(hotspots);
	}

	/** Tells the page a press landed on one of its reported title bar hotspots. Safe from any thread. */
	private void pushTitleBarPress(String id)
	{
		browser.executeJavaScript(BridgeContract.PUSH_TITLE_BAR_PRESS + "(" + quote(id) + ")", browser.getURL(), 0);
	}

	/**
	 * Every AWT mouse event in the app. JBR's native title bar view takes the strip's mouse events and
	 * hands them to AWT instead of the browser, so this is the only place the strip's presses show up
	 * (see {@link TitleBarHotspots}).
	 */
	private void onAwtMouse(AWTEvent event)
	{
		if (!(event instanceof MouseEvent mouse) || !(mouse.getSource() instanceof Component source))
			return;
		if (SwingUtilities.getRoot(source) != ownerFrame)
			return;
		Component surface = browser.getUIComponent();
		Point at;
		try
		{
			at = mouse.getLocationOnScreen();
			SwingUtilities.convertPointFromScreen(at, surface);
		}
		catch (IllegalComponentStateException e)
		{
			return; // not on screen (yet, or any more) — nothing to test
		}
		switch (mouse.getID())
		{
			case MouseEvent.MOUSE_MOVED, MouseEvent.MOUSE_DRAGGED, MouseEvent.MOUSE_ENTERED,
				MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED -> titleBarHotspots.moved(at.x, at.y);
			case MouseEvent.MOUSE_PRESSED ->
			{
				if (mouse.getButton() == MouseEvent.BUTTON1)
					titleBarHotspots.pressed(at.x, at.y);
				else
					titleBarHotspots.moved(at.x, at.y);
			}
			default ->
			{
			}
		}
	}

	/**
	 * Pushes the current title bar metrics to the JS layer, e.g. after a maximize/restore or
	 * fullscreen transition changes the traffic-light insets (see {@code MainWindow}).
	 * Safe to call from any thread.
	 */
	public void pushTitleBarChanged()
	{
		LOGGER.debug("Pushing title bar change to JS");
		browser.executeJavaScript(
			BridgeContract.PUSH_TITLE_BAR_CHANGED + "(" + appBridge.titleBarStateJson() + ")",
			browser.getURL(), 0);
	}

	/**
	 * Disposes the browser and client cleanly (Rule J-5).
	 * The owning {@link CefApp} is disposed separately by the caller (see {@code App.java}).
	 */
	public void dispose()
	{
		LOGGER.info("BrowserPanel disposing CEF resources");
		Toolkit.getDefaultToolkit().removeAWTEventListener(titleBarMouseListener);
		appBridge.dispose();
		browser.close(true);
		client.dispose();
	}

	// -------------------------------------------------------------------------
	// Handler wiring
	// -------------------------------------------------------------------------

	/** Forwards browser console output to the Java logger (Rule J-7). */
	private void wireDisplayHandler()
	{
		client.addDisplayHandler(new CefDisplayHandlerAdapter()
		{
			@Override
			public boolean onConsoleMessage(CefBrowser browser, LogSeverity level,
				String message, String source, int line)
			{
				String loc = source != null ? source + ":" + line : "?";
				switch (level)
				{
					case LOGSEVERITY_ERROR -> LOGGER.error("[ui] {} ({})", message, loc);
					case LOGSEVERITY_WARNING -> LOGGER.warn("[ui] {} ({})", message, loc);
					case LOGSEVERITY_INFO -> LOGGER.info("[ui] {} ({})", message, loc);
					default -> LOGGER.debug("[ui] {} ({})", message, loc);
				}
				return false;
			}
		});
	}

	/** Hides the loading overlay on first successful load (Rule J-9). */
	private void wireLoadHandler(Runnable loadingOverlay)
	{
		client.addLoadHandler(new CefLoadHandlerAdapter()
		{
			@Override
			public void onLoadStart(CefBrowser browser, CefFrame frame,
				CefRequest.TransitionType transitionType)
			{
				if (frame.isMain())
					LOGGER.info("Browser load started: {}", browser.getURL());
			}

			@Override
			public void onLoadEnd(CefBrowser browser, CefFrame frame, int httpStatusCode)
			{
				if (frame.isMain())
				{
					LOGGER.info("Browser load completed (status={})", httpStatusCode);
					SwingUtilities.invokeLater(loadingOverlay);
				}
			}

			@Override
			public void onLoadError(CefBrowser browser, CefFrame frame,
				CefLoadHandlerAdapter.ErrorCode errorCode, String errorText, String failedUrl)
			{
				if (frame.isMain())
					LOGGER.error("Browser load error: {} - {} ({})", errorCode, errorText, failedUrl);
			}
		});
	}

	/**
	 * Navigation allowlist + {@code app://} resource handler + render-process crash
	 * recovery (Rule S-1 / Rule J-4 / Rule J-6).
	 */
	private void wireRequestHandler()
	{
		client.addRequestHandler(new CefRequestHandlerAdapter()
		{
			@Override
			public boolean onBeforeBrowse(CefBrowser browser, CefFrame frame,
				CefRequest request, boolean userGesture, boolean isRedirect)
			{
				String url = request.getURL();
				boolean allowed = url.startsWith("app://")
					|| url.startsWith("http://localhost")
					|| url.startsWith("about:");
				LOGGER.info("onBeforeBrowse: {} allowed={}", url, allowed);
				if (!allowed)
					LOGGER.warn("Navigation blocked: {}", url);
				return !allowed; // return true to CANCEL (Rule S-1)
			}

			@Override
			public CefResourceRequestHandler getResourceRequestHandler(CefBrowser browser,
				CefFrame frame, CefRequest request, boolean isNavigation, boolean isDownload,
				String requestInitiator, BoolRef disableDefaultHandling)
			{
				LOGGER.debug("getResourceRequestHandler: {}", request.getURL());
				if (!request.getURL().startsWith("app://"))
					return null;

				return new CefResourceRequestHandlerAdapter()
				{
					@Override
					public CefResourceHandler getResourceHandler(CefBrowser browser,
						CefFrame frame, CefRequest request)
					{
						String url = request.getURL();
						// Further app:// hosts (Rule J-4) — model-mesh serves parsed geometry for the
						// library preview, model-thumbnail serves a saved snapshot PNG; everything
						// else is a classpath UI asset as before.
						String host = URI.create(url).getHost();
						if ("model-mesh".equals(host))
							return new ModelMeshResourceHandler(modelLibraryManager, appBridge, url,
								appBridge.libraryPreviews());
						if ("project-mesh".equals(host))
							return new ProjectMeshResourceHandler(projectCoordinator, url);
						if (SlicePreviewResourceHandler.HOST.equals(host))
							return new SlicePreviewResourceHandler(projectCoordinator, url);
					if (PrintJobPreviewResourceHandler.HOST.equals(host))
						return new PrintJobPreviewResourceHandler(printJobCoordinator, url);
						if (PrinterCameraResourceHandler.HOST.equals(host))
							return new PrinterCameraResourceHandler(monitorCoordinator::cameraFrame, url);
						if ("model-thumbnail".equals(host))
							return new ModelThumbnailResourceHandler(modelLibraryManager, appBridge, url);
						return new ClasspathResourceHandler("/ui", url);
					}
				};
			}

			@Override
			public void onRenderProcessTerminated(CefBrowser browser,
				CefRequestHandler.TerminationStatus status, int errorCode, String errorDescription)
			{
				LOGGER.error("Render process terminated: {} ({}: {})", status, errorCode, errorDescription);

				long now = System.currentTimeMillis();
				if (now - lastCrashTimeMs < CRASH_WINDOW_MS)
					crashCount++;
				else
					crashCount = 1;
				lastCrashTimeMs = now;

				if (crashCount <= MAX_CRASH_RELOADS)
				{
					LOGGER.warn("Reloading after crash (attempt {}/{})", crashCount, MAX_CRASH_RELOADS);
					browser.reload();
				}
				else
				{
					LOGGER.error("Too many render crashes - not reloading automatically");
				}
			}
		});
	}

	/** Suppresses Chromium's default context menu in production (Rule J-8). */
	private void wireContextMenuHandler()
	{
		client.addContextMenuHandler(new CefContextMenuHandlerAdapter()
		{
			@Override
			public void onBeforeContextMenu(CefBrowser browser, CefFrame frame,
				CefContextMenuParams params, CefMenuModel model)
			{
				if (!isDev)
					model.clear();
			}
		});
	}

	/**
	 * Refuses every popup window (Rule J-8): a Cmd/Ctrl/middle-click on a link would otherwise open a
	 * bare Chromium window outside the app. External links go through the bridge instead.
	 */
	private void wirePopupBlocker()
	{
		client.addLifeSpanHandler(new CefLifeSpanHandlerAdapter()
		{
			@Override
			public boolean onBeforePopup(CefBrowser browser, CefFrame frame, String targetUrl,
				String targetFrameName)
			{
				LOGGER.debug("Popup blocked: {}", targetUrl);
				return true;
			}
		});
	}

	/** Registers the single {@code javaCall} message router (Rule B-2). */
	private AppBridge wireMessageRouter(Frame ownerFrame, CustomTitleBar titleBar, Runnable showAboutAction)
	{
		CefMessageRouterConfig config = new CefMessageRouterConfig();
		config.jsQueryFunction = "javaCall";
		config.jsCancelFunction = "javaCallCancel";

		AppBridge bridge = new AppBridge(ownerFrame, this, titleBar, showAboutAction, materialLibraryManager,
			printHeadLibraryManager, modelLibraryManager, modelLibraryRegistryStore, printerPanelCoordinator, printerDiscoveryCoordinator,
			projectCoordinator, monitorCoordinator, printJobCoordinator, notificationCoordinator, settingsStore);
		CefMessageRouter router = CefMessageRouter.create(config);
		router.addHandler(bridge, true);
		client.addMessageRouter(router);
		return bridge;
	}

	// -------------------------------------------------------------------------
	// Helpers
	// -------------------------------------------------------------------------

	/** Returns a JSON-safe quoted string. Use Jackson for any user-supplied input (Rule S-2). */
	private static String quote(String value)
	{
		try
		{
			return MAPPER.writeValueAsString(value);
		}
		catch (Exception e)
		{
			return "\"" + value.replace("\"", "\\\"") + "\"";
		}
	}
}
