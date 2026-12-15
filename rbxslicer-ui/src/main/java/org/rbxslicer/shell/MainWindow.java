package org.rbxslicer.shell;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.Frame;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;

import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.cef.CefApp;
import org.rbxslicer.browser.BrowserPanel;
import org.rbxslicer.browser.ChromePalette;
import org.rbxslicer.browser.MonitorCoordinator;
import org.rbxslicer.browser.NotificationCoordinator;
import org.rbxslicer.browser.OpenFileQueue;
import org.rbxslicer.browser.PrintJobCoordinator;
import org.rbxslicer.browser.PrinterDiscoveryCoordinator;
import org.rbxslicer.browser.PrinterEventWatcher;
import org.rbxslicer.browser.PrinterPanelCoordinator;
import org.rbxslicer.browser.ProjectCoordinator;
import org.rbxslicer.i18n.Messages;
import org.rbxslicer.material.MaterialLibraryManager;
import org.rbxslicer.printhead.PrintHeadLibraryManager;
import org.rbxslicer.settings.SettingsStore;
import org.rbxslicer.model.ModelLibraryManager;
import org.rbxslicer.model.ModelLibraryRegistryStore;

import com.jetbrains.JBR;
import com.jetbrains.WindowDecorations.CustomTitleBar;

/**
 * Primary application window.
 *
 * <p>Owns the {@link JFrame}, the menu bar, the {@link BrowserPanel} that hosts the JCEF
 * browser, and the system tray icon (Rule J-3 / Rule M-1). A heavyweight loading overlay
 * (see {@link LoadingOverlay}) is shown until the browser fires {@code onLoadEnd} for the
 * first time (Rule J-9).
 *
 * <p>On JBR, the system title bar is replaced with a {@link CustomTitleBar}. On macOS the client
 * area (including {@link #browserPanel}) extends to the top of the frame, full-bleed, with
 * the native traffic lights painted over it. On Windows/Linux the strip is {@link TitleStrip}
 * (app icon and menus) with the browser below it, because a browser covering the strip would take
 * the caption buttons' mouse events. {@code JBR.isWindowDecorationsSupported()}
 * gates this off a non-JBR runtime, where the system title bar is kept instead — the
 * supported degraded path, not an error. On macOS the browser surface is a heavyweight native
 * NSView (Rule J-1) under JBR's own drag view, so the strip stays natively draggable but the page
 * never hears a click in it (see {@code TitleBarHotspots}, Rule J-10); the Lit UI's own header just
 * needs to avoid painting under the traffic lights (see {@code CMD_GET_TITLE_BAR} / {@code AppBridge}).
 *
 * <p>Window geometry is persisted/restored via {@link WindowStateStore} (Rule P-2). CEF is
 * disposed cleanly on close (Rule J-5).
 */
public class MainWindow
{
	private static final Logger LOGGER = LogManager.getLogger();

	/** Client-area height reserved for the custom title bar strip, in pixels. */
	private static final float TITLE_BAR_HEIGHT = 38f;

	private final JFrame frame;
	private final CefApp cefApp;
	private final BrowserPanel browserPanel;
	private final TrayManager trayManager;
	private final WindowStateStore windowStateStore;
	private final PrinterPanelCoordinator printerPanelCoordinator;
	private final PrinterDiscoveryCoordinator printerDiscoveryCoordinator;
	private final ProjectCoordinator projectCoordinator;
	private final MonitorCoordinator monitorCoordinator;
	private final PrintJobCoordinator printJobCoordinator;
	private final PrinterEventWatcher printerEventWatcher;
	private final SettingsStore settingsStore;

	public MainWindow(CefApp cefApp, String loadUrl, WindowStateStore windowStateStore,
		MaterialLibraryManager materialLibraryManager, PrintHeadLibraryManager printHeadLibraryManager,
		ModelLibraryManager modelLibraryManager, ModelLibraryRegistryStore modelLibraryRegistryStore,
		PrinterPanelCoordinator printerPanelCoordinator, PrinterDiscoveryCoordinator printerDiscoveryCoordinator,
		ProjectCoordinator projectCoordinator, MonitorCoordinator monitorCoordinator,
		PrintJobCoordinator printJobCoordinator, NotificationCoordinator notificationCoordinator,
		PrinterEventWatcher printerEventWatcher, SettingsStore settingsStore)
	{
		this.cefApp = cefApp;
		this.settingsStore = settingsStore;
		this.windowStateStore = windowStateStore;
		this.printerPanelCoordinator = printerPanelCoordinator;
		this.printerDiscoveryCoordinator = printerDiscoveryCoordinator;
		this.projectCoordinator = projectCoordinator;
		this.monitorCoordinator = monitorCoordinator;
		this.printJobCoordinator = printJobCoordinator;
		this.printerEventWatcher = printerEventWatcher;
		this.frame = new JFrame(Messages.get("app.title"));
		frame.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
		frame.setPreferredSize(new Dimension(1280, 800));

		CustomTitleBar titleBar = null;
		if (JBR.isWindowDecorationsSupported())
		{
			titleBar = JBR.getWindowDecorations().createCustomTitleBar();
			titleBar.setHeight(TITLE_BAR_HEIGHT); // must be set before setCustomTitleBar
			JBR.getWindowDecorations().setCustomTitleBar(frame, titleBar);
			LOGGER.info("Custom title bar installed (height={})", TITLE_BAR_HEIGHT);
		}
		else
		{
			LOGGER.info("WindowDecorations unsupported (not running on JBR) - system title bar kept");
		}

		// Loading overlay shown until the browser fires onLoadEnd (Rule J-9). Heavyweight —
		// a lightweight overlay would be painted behind the heavyweight windowed browser.
		LoadingOverlay loadingOverlay = new LoadingOverlay(frame, Color.decode(settingsStore.getWindowBackground()));

		// App-lifetime: USB monitoring, the Root heartbeat, and persisted-set restore all start
		// here, before the browser exists — BrowserPanel wires the push sink once it's ready
		// (Rule B-6); nothing here depends on that sink being live yet. printerPanelCoordinator
		// registers its printer-set listener before printerDiscoveryCoordinator.start() actually
		// starts the subsystem (restore, USB monitor, heartbeats), so its own persisted-set restore
		// is observed from the very first change rather than racing it. That restore may already
		// pick and fire an initial active-printer selection before projectCoordinator.start() has
		// subscribed to hear it, but that's harmless: no sink is wired yet for any coordinator to
		// push through, and CMD_GET_APP_STATE's later hydration (see AppBridge#handleGetAppState)
		// reads every coordinator fresh rather than relying on listener history.
		printerPanelCoordinator.start();
		printerDiscoveryCoordinator.start();
		projectCoordinator.start();
		monitorCoordinator.start();
		printJobCoordinator.start();
		printerEventWatcher.start();

		// Only macOS has the page under the title bar; elsewhere it is told there is no strip.
		boolean mac = MenuBarFactory.isMac();
		CustomTitleBar pageTitleBar = mac ? titleBar : null;

		this.browserPanel = new BrowserPanel(cefApp, frame, loadUrl, pageTitleBar, loadingOverlay::hideOverlay,
			this::showAbout, materialLibraryManager, printHeadLibraryManager, modelLibraryManager,
			modelLibraryRegistryStore,
			printerPanelCoordinator, printerDiscoveryCoordinator, projectCoordinator, monitorCoordinator,
			printJobCoordinator, notificationCoordinator, settingsStore);
		frame.getContentPane().add(browserPanel);

		AppMenus menus = MenuBarFactory.build(this, browserPanel);
		if (mac)
			frame.setJMenuBar(menus.bar());
		else
		{
			// The last palette the page reported, else a guess from its background colour.
			ChromePalette palette = ChromePalette.fromJson(settingsStore.getChromePalette());
			if (palette == null)
				palette = ChromePalette.guess(Color.decode(settingsStore.getWindowBackground()));
			TitleStrip strip = new TitleStrip(menus.bar(), titleBar, palette);
			frame.getContentPane().add(strip, BorderLayout.NORTH);
			browserPanel.setPaletteSink(strip::applyPalette);
		}
		browserPanel.setMenuItems(menus.items());

		installDesktopHandlers();

		// macOS tints the icon itself, so it is always drawn black there; elsewhere it is white
		// unless the user chose dark line art (Settings > Appearance), which applies at once.
		this.trayManager = new TrayManager(frame, mac || settingsStore.isDarkTrayIcon());
		if (!mac)
			settingsStore.addDarkTrayIconListener(trayManager::setDark);
		trayManager.install();
		notificationCoordinator.setNativeSink(trayManager);

		frame.addWindowListener(new WindowAdapter()
		{
			@Override
			public void windowClosing(WindowEvent e)
			{
				onClose();
			}
		});

		if (pageTitleBar != null)
		{
			// Insets change when the window enters/leaves macOS fullscreen (the traffic lights
			// hide) or is maximized/restored — re-push the current metrics to the UI so its
			// header padding stays correct.
			frame.addWindowStateListener(e -> browserPanel.pushTitleBarChanged());
		}

		// pack() first to establish default sizing from setPreferredSize above; restore()
		// then overwrites with saved bounds if a valid one exists, so it must run after —
		// otherwise pack() would clobber the restored geometry.
		frame.pack();
		windowStateStore.restore(frame);

		SwingUtilities.invokeLater(loadingOverlay::showRelativeTo);
	}

	public void show()
	{
		frame.setVisible(true);
	}

	/**
	 * Sets where files the OS asked the app to open (a double-click on an associated file) are
	 * delivered. Held by the queue until the page has completed its bridge handshake, so this can be
	 * called as soon as the window exists — even though the files may have arrived long before it.
	 */
	public void attachOpenFiles(OpenFileQueue openFiles)
	{
		browserPanel.setOpenFileQueue(openFiles);
	}

	/**
	 * Brings the window forward, restoring it if minimised — what a second launch on Windows/Linux
	 * (forwarded by {@link SingleInstance}) does instead of opening a second window. Safe from any thread.
	 */
	public void bringToFront()
	{
		SwingUtilities.invokeLater(() ->
		{
			if ((frame.getExtendedState() & Frame.ICONIFIED) != 0)
				frame.setExtendedState(frame.getExtendedState() & ~Frame.ICONIFIED);
			frame.toFront();
			frame.requestFocus();
		});
	}

	/** Triggers the same close path as clicking the window's close button (Rule M-1's Quit action). */
	public void requestClose()
	{
		frame.dispatchEvent(new WindowEvent(frame, WindowEvent.WINDOW_CLOSING));
	}

	/** Minimises the frame — macOS's Window > Minimize. */
	void minimize()
	{
		frame.setExtendedState(frame.getExtendedState() | Frame.ICONIFIED);
	}

	/** Toggles between maximised and the previous bounds — macOS's Window > Zoom. */
	void toggleZoom()
	{
		frame.setExtendedState(frame.getExtendedState() ^ Frame.MAXIMIZED_BOTH);
	}

	/** Shows the native About dialog (Rule M-1's second carve-out — see {@link MenuBarFactory}). */
	public void showAbout()
	{
		AboutDialog.show(frame, cefApp, settingsStore.getTheme());
	}

	/** Disposes CEF and the tray icon cleanly, then exits the JVM (Rule J-5). */
	private void onClose()
	{
		LOGGER.info("Window closing - disposing CEF");
		windowStateStore.save(frame);
		trayManager.uninstall();
		printerEventWatcher.stop();
		printJobCoordinator.stop();
		monitorCoordinator.stop();
		projectCoordinator.stop();
		printerDiscoveryCoordinator.stop();
		printerPanelCoordinator.stop();
		browserPanel.dispose();
		cefApp.dispose();
		System.exit(0);
	}

	/**
	 * On macOS, About/Quit live in the screen menu bar's application menu rather than in the
	 * File/Help menus (see {@link MenuBarFactory}).
	 */
	private void installDesktopHandlers()
	{
		if (!Desktop.isDesktopSupported())
			return;

		Desktop desktop = Desktop.getDesktop();
		if (desktop.isSupported(Desktop.Action.APP_ABOUT))
			desktop.setAboutHandler(e -> showAbout());
		if (desktop.isSupported(Desktop.Action.APP_PREFERENCES))
			desktop.setPreferencesHandler(e -> browserPanel.pushMenuAction("app.settings"));
		if (desktop.isSupported(Desktop.Action.APP_QUIT_HANDLER))
			desktop.setQuitHandler((e, response) -> {
				onClose();
				response.performQuit();
			});
	}

	// -------------------------------------------------------------------------
	// Loading overlay
	// -------------------------------------------------------------------------

	/**
	 * Borderless heavyweight window shown over the frame while the browser loads. A lightweight
	 * component cannot be used here — it would paint behind the heavyweight windowed CEF surface.
	 */
	private static final class LoadingOverlay extends javax.swing.JWindow
	{
		private static final long TIMEOUT_MS = 15_000;

		LoadingOverlay(JFrame owner, Color background)
		{
			super(owner);
			javax.swing.JLabel label = new javax.swing.JLabel(Messages.get("loading.message"));
			label.setHorizontalAlignment(javax.swing.SwingConstants.CENTER);
			javax.swing.JProgressBar spinner = new javax.swing.JProgressBar();
			spinner.setIndeterminate(true);

			javax.swing.Box content = javax.swing.Box.createVerticalBox();
			content.add(spinner);
			content.add(javax.swing.Box.createVerticalStrut(8));
			content.add(label);
			content.setBorder(javax.swing.BorderFactory.createEmptyBorder(24, 24, 24, 24));

			// Chrome colour, with text that stays readable on either theme's.
			getContentPane().setBackground(background);
			content.setOpaque(false);
			spinner.setOpaque(false);
			boolean dark = background.getRed() + background.getGreen() + background.getBlue() < 384;
			label.setForeground(dark ? Color.WHITE : Color.BLACK);

			getContentPane().add(content);
			setSize(280, 100);

			// Failsafe: don't strand the overlay forever if the load never completes.
			new javax.swing.Timer((int) TIMEOUT_MS, e -> hideOverlay()).start();
		}

		void showRelativeTo()
		{
			setLocationRelativeTo(getOwner());
			setVisible(true);
		}

		void hideOverlay()
		{
			setVisible(false);
			dispose();
		}
	}
}
