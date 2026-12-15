package org.rbxslicer.shell;

import java.awt.Toolkit;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;

import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.KeyStroke;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.rbxslicer.browser.BrowserPanel;
import org.rbxslicer.i18n.Messages;

/**
 * Builds the application menu: one {@link Action} per command id, and a {@code JMenuBar} of them
 * (see Rule M-1 in {@code jcef-lit-architecture.md}):
 *
 * <ul>
 * <li><b>macOS</b> — a genuine AppKit screen menu bar ({@code apple.laf.useScreenMenuBar=true}, set
 *     in {@code App.java}).
 * <li><b>Windows/Linux</b> — the same bar, placed in the title bar strip by {@link TitleStrip}.
 *     Settings, Quit and About are in its File and Help menus.
 * </ul>
 *
 * <p>Each {@code Action} becomes a {@code JMenuItem}, which stays in sync with the {@code Action}'s
 * enabled state and accelerator automatically (Rule M-3). A {@code JMenuItem} accelerator only
 * fires while Swing has focus, and the windowed browser owns key focus (Rule M-2), so off macOS the
 * handshake also sends each binding (see {@code AppBridge#acceleratorsJson}) and
 * {@code ui/src/state/accelerators.js} runs the matching command from a page {@code keydown}.
 *
 * <p>Either way, menu item handlers push actions to the JS layer via the bridge (Rule M-1); they
 * do not directly invoke business logic. There are four exceptions, all shell lifecycle/native
 * window concerns rather than JS state:
 * <ul>
 * <li><b>Quit/Exit</b> — its {@code Action} calls {@link MainWindow#requestClose} directly, and
 *     the page's own quit command reaches the identical close path through
 *     {@link org.rbxslicer.browser.BridgeContract#CMD_REQUEST_QUIT} (see {@code AppBridge}).
 * <li><b>Edit</b> — cut/select-all are native editing commands on the browser
 *     surface, so their {@code Action}s call {@link BrowserPanel#edit} directly. Chromium no-ops cut/paste on a
 *     read-only target, so read-only values stay copy-only.
 * <li><b>About</b> — the design specifies a native window (its own title bar, traffic lights), so
 *     its {@code Action} calls {@link MainWindow#showAbout} directly.
 * <li><b>Window</b> (macOS only) — Minimize and Zoom act on the frame directly.
 * </ul>
 *
 * <p>Actions whose availability depends on what the page shows start disabled (see
 * {@code statefulAction}) and follow the page's {@code setMenuState} calls.
 */
public final class MenuBarFactory
{
	private static final Logger LOGGER = LogManager.getLogger();

	private MenuBarFactory() {}

	/**
	 * Builds the menu actions for the given frame and browser panel.
	 *
	 * @param frame        the primary frame (for the close-request fired by Quit)
	 * @param browserPanel used to push menu actions to the JS layer
	 * @return the built menu
	 */
	public static AppMenus build(MainWindow frame, BrowserPanel browserPanel)
	{
		return build(frame, browserPanel, isMac());
	}

	static AppMenus build(MainWindow frame, BrowserPanel browserPanel, boolean mac)
	{
		Map<String, Action> items = new LinkedHashMap<>();

		items.put("file.newProject", pushAction("file.newProject",
			Messages.get("menu.file.newProject"), KeyEvent.VK_N, browserPanel));
		items.put("file.openProject", pushAction("file.openProject",
			Messages.get("menu.file.openProject"), KeyEvent.VK_O, browserPanel));
		items.put("file.closeProject", statefulAction("file.closeProject", KeyEvent.VK_W, false, browserPanel));
		items.put("file.newLibrary", pushAction("file.newLibrary",
			Messages.get("menu.file.newLibrary"), null, browserPanel));
		items.put("file.openLibrary", pushAction("file.openLibrary",
			Messages.get("menu.file.openLibrary"), null, browserPanel));

		items.put("edit.undo", undoRedoAction("edit.undo", "menu.edit.undo", false, browserPanel));
		items.put("edit.redo", undoRedoAction("edit.redo", "menu.edit.redo", true, browserPanel));
		items.put("edit.cut", editAction("cut", "menu.edit.cut", KeyEvent.VK_X, false, browserPanel));
		items.put("edit.copy", pushedEditAction("edit.copy", "menu.edit.copy", KeyEvent.VK_C, browserPanel));
		items.put("edit.paste", pushedEditAction("edit.paste", "menu.edit.paste", KeyEvent.VK_V, browserPanel));
		// No accelerator: the Prepare canvas already takes Delete/Backspace, and a window-wide binding
		// would take them from text fields.
		items.put("edit.delete", statefulAction("edit.delete", null, false, browserPanel));
		items.put("edit.selectAll", editAction("selectAll", "menu.edit.selectAll", KeyEvent.VK_A, false,
			browserPanel));

		items.put("view.workspace", pushAction("view.workspace",
			Messages.get("menu.view.workspace"), KeyEvent.VK_1, browserPanel));
		items.put("view.library", pushAction("view.library",
			Messages.get("menu.view.library"), KeyEvent.VK_2, browserPanel));
		items.put("view.materials", pushAction("view.materials",
			Messages.get("menu.view.materials"), KeyEvent.VK_3, browserPanel));
		items.put("view.heads", pushAction("view.heads",
			Messages.get("menu.view.heads"), KeyEvent.VK_4, browserPanel));
		items.put("view.prepare", statefulAction("view.prepare", null, false, browserPanel));
		items.put("view.preview", statefulAction("view.preview", null, false, browserPanel));
		items.put("view.monitor", statefulAction("view.monitor", null, false, browserPanel));
		items.put("view.togglePrinters", statefulAction("view.togglePrinters", null, false, browserPanel));

		items.put("project.addFromFile", statefulAction("project.addFromFile", KeyEvent.VK_I, false, browserPanel));
		items.put("project.addFromLibrary", statefulAction("project.addFromLibrary", null, false, browserPanel));
		items.put("project.group", statefulAction("project.group", KeyEvent.VK_G, false, browserPanel));
		items.put("project.ungroup", statefulAction("project.ungroup", KeyEvent.VK_G, true, browserPanel));
		items.put("project.arrange", statefulAction("project.arrange", null, false, browserPanel));
		items.put("project.slice", statefulAction("project.slice", KeyEvent.VK_R, false, browserPanel));
		items.put("project.exportGcode", statefulAction("project.exportGcode", KeyEvent.VK_E, false, browserPanel));

		items.put("printer.add", pushAction("printer.add",
			Messages.get("menu.printer.add"), null, browserPanel));
		items.put("printer.send", statefulAction("printer.send", null, false, browserPanel));
		items.put("printer.pause", statefulAction("printer.pause", null, false, browserPanel));
		items.put("printer.resume", statefulAction("printer.resume", null, false, browserPanel));
		items.put("printer.cancel", statefulAction("printer.cancel", null, false, browserPanel));

		// On macOS, Settings/Quit/About live in the screen menu bar's application menu (java.awt.Desktop
		// preferences/quit/about handlers, wired in MainWindow) — a second entry here would duplicate them.
		if (!mac)
		{
			items.put("app.settings", pushAction("app.settings",
				Messages.get("menu.file.settings"), KeyEvent.VK_COMMA, browserPanel));

			AbstractAction quit = new AbstractAction(Messages.get("menu.file.quit"))
			{
				@Override
				public void actionPerformed(ActionEvent e)
				{
					LOGGER.debug("Quit triggered from menu");
					frame.requestClose();
				}
			};
			quit.putValue(Action.ACCELERATOR_KEY, shortcut(KeyEvent.VK_Q));
			items.put("file.quit", quit);

			AbstractAction about = new AbstractAction(Messages.get("menu.help.about"))
			{
				@Override
				public void actionPerformed(ActionEvent e)
				{
					LOGGER.debug("About triggered from menu");
					frame.showAbout();
				}
			};
			items.put("help.about", about);
		}

		JMenuBar bar = new JMenuBar();
		String[] file = {"file.newProject", "file.openProject", "file.closeProject", null, "file.newLibrary",
			"file.openLibrary"};
		if (!mac)
			file = Stream.concat(Arrays.stream(file), Stream.of(null, "app.settings", "file.quit"))
				.toArray(String[]::new);
		bar.add(buildMenu(Messages.get("menu.file"), items, file));
		bar.add(buildMenu(Messages.get("menu.edit"), items, "edit.undo", "edit.redo", null, "edit.cut",
			"edit.copy", "edit.paste", "edit.delete", null, "edit.selectAll"));
		bar.add(buildMenu(Messages.get("menu.view"), items, "view.workspace", "view.library",
			"view.materials", "view.heads", null, "view.prepare", "view.preview", "view.monitor", null,
			"view.togglePrinters"));
		bar.add(buildMenu(Messages.get("menu.project"), items, "project.addFromFile", "project.addFromLibrary",
			null, "project.group", "project.ungroup", "project.arrange", null, "project.slice",
			"project.exportGcode"));
		bar.add(buildMenu(Messages.get("menu.printer"), items, "printer.add", null, "printer.send",
			"printer.pause", "printer.resume", "printer.cancel"));
		bar.add(mac ? buildWindowMenu(frame) : buildMenu(Messages.get("menu.help"), items, "help.about"));

		return new AppMenus(bar, items);
	}

	// -------------------------------------------------------------------------
	// Helpers
	// -------------------------------------------------------------------------

	/** An {@link Action} whose handler just pushes {@code commandId} to the JS layer (Rule M-1). */
	private static AbstractAction pushAction(String commandId, String label, Integer keyEvent,
		BrowserPanel browserPanel)
	{
		AbstractAction action = new AbstractAction(label)
		{
			@Override
			public void actionPerformed(ActionEvent e)
			{
				browserPanel.pushMenuAction(commandId);
			}
		};
		if (keyEvent != null)
			action.putValue(Action.ACCELERATOR_KEY, shortcut(keyEvent));
		return action;
	}

	/**
	 * A pushed {@link Action} whose availability depends on what the page shows: it starts disabled,
	 * and the page enables it through {@link org.rbxslicer.browser.BridgeContract#CMD_SET_MENU_STATE}
	 * (Rule M-3). Its label is the {@code menu.<commandId>} message.
	 */
	private static AbstractAction statefulAction(String commandId, Integer keyEvent, boolean shift,
		BrowserPanel browserPanel)
	{
		AbstractAction action = pushAction(commandId, Messages.get("menu." + commandId), null, browserPanel);
		if (keyEvent != null)
		{
			int mask = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx() | (shift ? InputEvent.SHIFT_DOWN_MASK : 0);
			action.putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(keyEvent, mask));
		}
		action.setEnabled(false);
		return action;
	}

	/** macOS's Window menu. Both items are native window operations, so they never reach the page. */
	private static JMenu buildWindowMenu(MainWindow frame)
	{
		JMenu menu = new JMenu(Messages.get("menu.window"));

		JMenuItem minimize = new JMenuItem(Messages.get("menu.window.minimize"));
		minimize.setAccelerator(shortcut(KeyEvent.VK_M));
		minimize.addActionListener(e -> frame.minimize());
		menu.add(minimize);

		JMenuItem zoom = new JMenuItem(Messages.get("menu.window.zoom"));
		zoom.addActionListener(e -> frame.toggleZoom());
		menu.add(zoom);

		return menu;
	}

	/** An {@link Action} that runs a native editing command on the browser (see class Javadoc). */
	private static AbstractAction editAction(String op, String labelKey, int keyEvent, boolean shift,
		BrowserPanel browserPanel)
	{
		AbstractAction action = new AbstractAction(Messages.get(labelKey))
		{
			@Override
			public void actionPerformed(ActionEvent e)
			{
				browserPanel.edit(op);
			}
		};
		int mask = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx() | (shift ? InputEvent.SHIFT_DOWN_MASK : 0);
		action.putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(keyEvent, mask));
		return action;
	}

	/**
	 * Undo/Redo: pushed to the JS layer like any other menu command, because what they undo depends
	 * on the page — the focused text field's own text, else the Prepare view's active project (see
	 * {@code app-root.js}'s {@code _handleMenuAction}).
	 */
	private static AbstractAction undoRedoAction(String commandId, String labelKey, boolean shift,
		BrowserPanel browserPanel)
	{
		AbstractAction action = new AbstractAction(Messages.get(labelKey))
		{
			@Override
			public void actionPerformed(ActionEvent e)
			{
				browserPanel.pushMenuAction(commandId);
			}
		};
		int mask = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx() | (shift ? InputEvent.SHIFT_DOWN_MASK : 0);
		action.putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_Z, mask));
		return action;
	}

	/**
	 * Copy/Paste: pushed to the JS layer like Undo/Redo, because a focused text field and the Prepare
	 * view's selected model both claim them (see {@code app-root.js}'s {@code _handleMenuAction}, which
	 * falls back to {@link BrowserPanel#edit} when neither applies).
	 */
	private static AbstractAction pushedEditAction(String commandId, String labelKey, int keyEvent,
		BrowserPanel browserPanel)
	{
		AbstractAction action = new AbstractAction(Messages.get(labelKey))
		{
			@Override
			public void actionPerformed(ActionEvent e)
			{
				browserPanel.pushMenuAction(commandId);
			}
		};
		action.putValue(Action.ACCELERATOR_KEY, shortcut(keyEvent));
		return action;
	}

	private static KeyStroke shortcut(int keyEvent)
	{
		int shortcutMask = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
		return KeyStroke.getKeyStroke(keyEvent, shortcutMask);
	}

	/** A {@code null} id inserts a separator instead of a {@link JMenuItem}. */
	private static JMenu buildMenu(String label, Map<String, Action> items, String... ids)
	{
		JMenu menu = new JMenu(label);
		for (String id : ids)
		{
			if (id == null)
				menu.addSeparator();
			else
				menu.add(new JMenuItem(items.get(id)));
		}
		return menu;
	}

	static boolean isMac()
	{
		return System.getProperty("os.name", "").toLowerCase().contains("mac");
	}
}
