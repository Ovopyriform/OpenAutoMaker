package org.rbxslicer.settings;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;
import java.util.regex.Pattern;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Application user preferences (theme, locale, feature toggles).
 *
 * <p>Separate from {@link org.rbxslicer.shell.WindowStateStore} per Rule P-2:
 * window geometry and user preferences are distinct concerns.
 *
 * <p>Written to the OS-appropriate config location via {@link Preferences}
 * (Rule P-3). A schema version enables forward migration (Rule P-4).
 *
 * <p>The UI is stateless across restarts — all durable state is owned here
 * by Java and pushed to the UI on startup via the bridge (Rule P-1).
 */
@Singleton
public class SettingsStore
{
	private static final Logger LOGGER = LogManager.getLogger();

	private static final int SCHEMA_VERSION = 1;
	private static final String PREF_NODE = "/org/rbxslicer/settings";

	private static final String KEY_SCHEMA = "schema";
	private static final String KEY_THEME = "theme";
	private static final String KEY_LOCALE = "locale";
	private static final String KEY_DARK_TRAY_ICON = "darkTrayIcon";
	private static final String KEY_WINDOW_BACKGROUND = "windowBackground";
	private static final String KEY_CHROME_PALETTE = "chromePalette";
	//TODO: Check if this is still needed, or if we can just use the printer identity and active printerdirectly
	private static final String KEY_ACTIVE_PRINTER_ID = "activePrinterId";

	// Default values
	public static final String THEME_SYSTEM = "system";
	public static final String THEME_LIGHT = "light";
	public static final String THEME_DARK = "dark";

	/** {@code --surface-3} of the light theme in {@code app-theme.css}: what a first run shows. */
	private static final String DEFAULT_WINDOW_BACKGROUND = "#ECEAE2";
	private static final Pattern COLOUR = Pattern.compile("#[0-9a-fA-F]{6}");

	private final Preferences prefs;
	private final List<Consumer<Boolean>> darkTrayIconListeners = new CopyOnWriteArrayList<>();

	@Inject
	public SettingsStore()
	{
		this(Preferences.userRoot().node(PREF_NODE));
	}

	/** Points this store at {@code prefsNode} — a throwaway node, for tests. */
	public SettingsStore(Preferences prefsNode)
	{
		this.prefs = prefsNode;
		migrate();
	}

	// -------------------------------------------------------------------------
	// Public accessors
	// -------------------------------------------------------------------------

	/**
	 * @return the active theme name: {@code "system"}, {@code "light"}, or {@code "dark"}
	 */
	public String getTheme()
	{
		String stored = prefs.get(KEY_THEME, THEME_SYSTEM);
		return isTheme(stored) ? stored : THEME_SYSTEM;
	}

	/**
	 * Persists the chosen theme.
	 *
	 * @throws IllegalArgumentException if {@code theme} is not {@link #THEME_SYSTEM}, {@link #THEME_LIGHT} or {@link #THEME_DARK}
	 */
	public void setTheme(String theme)
	{
		if (!isTheme(theme))
			throw new IllegalArgumentException("'theme' must be one of system, light, dark");
		prefs.put(KEY_THEME, theme);
		flush();
	}

	/** @return whether {@code theme} is one of {@link #THEME_SYSTEM}, {@link #THEME_LIGHT}, {@link #THEME_DARK} */
	public static boolean isTheme(String theme)
	{
		return THEME_SYSTEM.equals(theme) || THEME_LIGHT.equals(theme) || THEME_DARK.equals(theme);
	}

	/**
	 * @return whether the user wants the tray icon drawn as black line art on Windows/Linux (for a
	 *         light taskbar or panel) rather than the white default. Not consulted on macOS, where
	 *         the OS tints the icon.
	 */
	public boolean isDarkTrayIcon()
	{
		return prefs.getBoolean(KEY_DARK_TRAY_ICON, false);
	}

	/**
	 * Persists the tray icon colour choice and, if it changed, tells the listeners added with
	 * {@link #addDarkTrayIconListener(Consumer)}.
	 */
	public void setDarkTrayIcon(boolean dark)
	{
		boolean changed = dark != isDarkTrayIcon();
		prefs.putBoolean(KEY_DARK_TRAY_ICON, dark);
		flush();
		if (changed)
			darkTrayIconListeners.forEach(l -> l.accept(dark));
	}

	/** Registers a listener told the new value whenever {@link #setDarkTrayIcon(boolean)} changes it. */
	public void addDarkTrayIconListener(Consumer<Boolean> listener)
	{
		darkTrayIconListeners.add(listener);
	}

	/**
	 * @return the page's chrome colour as last reported, {@code #RRGGBB}
	 */
	public String getWindowBackground()
	{
		String stored = prefs.get(KEY_WINDOW_BACKGROUND, DEFAULT_WINDOW_BACKGROUND);
		return COLOUR.matcher(stored).matches() ? stored : DEFAULT_WINDOW_BACKGROUND;
	}

	/**
	 * Persists the page's chrome colour, so the next launch's window starts out matching it.
	 *
	 * @throws IllegalArgumentException if {@code colour} is not {@code #RRGGBB}
	 */
	public void setWindowBackground(String colour)
	{
		if (colour == null || !COLOUR.matcher(colour).matches())
			throw new IllegalArgumentException("'colour' must be #RRGGBB");
		prefs.put(KEY_WINDOW_BACKGROUND, colour);
		flush();
	}

	/**
	 * @return the page's chrome palette as last reported (JSON, see
	 *         {@code org.rbxslicer.browser.ChromePalette#toJson}), or {@code null} before the first
	 *         report; the caller validates it
	 */
	public String getChromePalette()
	{
		return prefs.get(KEY_CHROME_PALETTE, null);
	}

	/** Persists the chrome palette, so the next launch's title bar strip starts out matching it. */
	public void setChromePalette(String paletteJson)
	{
		prefs.put(KEY_CHROME_PALETTE, paletteJson);
		flush();
	}

	/**
	 * @return BCP-47 locale tag (e.g. {@code "en"}, {@code "de"}), or {@code null}
	 *         meaning "use OS default"
	 */
	public String getLocale()
	{
		return prefs.get(KEY_LOCALE, null);
	}

	/** Persists the chosen locale tag. Pass {@code null} to reset to OS default. */
	public void setLocale(String localeTag)
	{
		if (localeTag == null)
			prefs.remove(KEY_LOCALE);
		else
			prefs.put(KEY_LOCALE, localeTag);
		flush();
	}

	/**
	 * @return the identity of the printer selected in the Workspace printers panel, or
	 *         {@code null} if none has ever been selected (or the persisted one no longer names a
	 *         tracked printer — {@code PrinterDiscoveryCoordinator} reconciles that case, not this
	 *         class)
	 */
	public String getActivePrinterId()
	{
		return prefs.get(KEY_ACTIVE_PRINTER_ID, null);
	}

	/** Persists the selected printer's identity. Pass {@code null} to clear the selection. */
	public void setActivePrinterId(String identity)
	{
		if (identity == null)
			prefs.remove(KEY_ACTIVE_PRINTER_ID);
		else
			prefs.put(KEY_ACTIVE_PRINTER_ID, identity);
		flush();
	}

	// -------------------------------------------------------------------------
	// Schema migration (Rule P-4)
	// -------------------------------------------------------------------------

	private void migrate()
	{
		int stored = prefs.getInt(KEY_SCHEMA, 0);
		if (stored == SCHEMA_VERSION)
			return;

		if (stored == 0)
		{
			// Fresh install — stamp the version and leave defaults
			LOGGER.debug("First run - writing settings schema version {}", SCHEMA_VERSION);
		}
		else
		{
			// Future: migrate stored < SCHEMA_VERSION forward here
			LOGGER.info("Settings schema migration: {} -> {}", stored, SCHEMA_VERSION);
		}

		prefs.putInt(KEY_SCHEMA, SCHEMA_VERSION);
		flush();
	}

	private void flush()
	{
		try
		{
			prefs.flush();
		}
		catch (BackingStoreException e)
		{
			LOGGER.warn("Failed to flush settings preferences", e);
		}
	}
}
