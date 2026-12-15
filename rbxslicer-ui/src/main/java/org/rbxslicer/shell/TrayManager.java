package org.rbxslicer.shell;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Frame;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;

import javax.swing.SwingUtilities;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.rbxslicer.browser.NotificationCoordinator;
import org.rbxslicer.i18n.Messages;

/**
 * Manages the system tray icon.
 *
 * <p>Guards on {@link SystemTray#isSupported()} rather than throwing — the platform tray is
 * absent on some Linux setups (notably GNOME 3.26+ without a shell extension), and that must
 * degrade quietly rather than break the app.
 *
 * <p>The icon is the rbxslicer glyph alone (no background tile) as line art, drawn
 * programmatically at {@link SystemTray#getTrayIconSize()} so it stays crisp at any size. It is
 * black on macOS, where the OS tints it as a template image, and white elsewhere (a dark taskbar
 * or panel is the common case) unless the user asks for dark line art for a light one — see
 * {@link #setDark(boolean)}.
 */
public class TrayManager implements NotificationCoordinator.NativeSink
{
	private static final Logger LOGGER = LogManager.getLogger();

	/** Top-left corner (x, y) of each slab's top face, bottom slab first. */
	private static final double[][] SLABS = {{18, 60}, {18, 44}, {26, 28}};

	private final Frame ownerFrame;
	private TrayIcon trayIcon;
	private volatile boolean dark;

	/**
	 * @param ownerFrame the window the tray's Show/Quit items act on
	 * @param dark       whether to draw black line art ({@code true}) or white ({@code false})
	 */
	public TrayManager(Frame ownerFrame, boolean dark)
	{
		this.ownerFrame = ownerFrame;
		this.dark = dark;
	}

	/**
	 * Switches the glyph between black ({@code true}) and white ({@code false}) line art, redrawing
	 * the installed icon straight away. Safe to call before {@link #install()} or when the tray is
	 * unavailable.
	 */
	public void setDark(boolean dark)
	{
		this.dark = dark;
		TrayIcon icon = trayIcon;
		if (icon == null)
			return;
		SwingUtilities.invokeLater(() -> icon.setImage(buildIcon(SystemTray.getSystemTray().getTrayIconSize(), dark)));
	}

	/** Installs the tray icon. No-op if the platform tray is unavailable. */
	public void install()
	{
		if (!SystemTray.isSupported())
		{
			LOGGER.info("System tray not supported on this platform - skipping");
			return;
		}

		SystemTray tray = SystemTray.getSystemTray();

		PopupMenu menu = new PopupMenu();

		MenuItem show = new MenuItem(Messages.get("tray.show"));
		show.addActionListener(e -> restoreFrame());
		menu.add(show);

		MenuItem quit = new MenuItem(Messages.get("menu.file.quit"));
		quit.addActionListener(e -> SwingUtilities.invokeLater(
			() -> ownerFrame.dispatchEvent(new java.awt.event.WindowEvent(
				ownerFrame, java.awt.event.WindowEvent.WINDOW_CLOSING))));
		menu.add(quit);

		trayIcon = new TrayIcon(buildIcon(tray.getTrayIconSize(), dark), Messages.get("app.title"), menu);
		trayIcon.setImageAutoSize(true);
		trayIcon.addActionListener(e -> restoreFrame()); // double-click / single click on supported platforms

		try
		{
			tray.add(trayIcon);
			LOGGER.debug("Tray icon installed");
		}
		catch (Exception e)
		{
			LOGGER.warn("Failed to add tray icon", e);
			trayIcon = null;
		}
	}

	/** Whether the tray icon is installed, which is what a system notification needs to be shown from. */
	@Override
	public boolean isAvailable()
	{
		return trayIcon != null;
	}

	/**
	 * Shows a system notification from the tray icon. No-op if the icon is not installed.
	 *
	 * @param tone {@code danger}, {@code warning}, {@code success} or {@code info}
	 */
	@Override
	public void show(String title, String body, String tone)
	{
		TrayIcon icon = trayIcon;
		if (icon == null)
			return;
		TrayIcon.MessageType type = switch (tone)
		{
			case "danger" -> TrayIcon.MessageType.ERROR;
			case "warning" -> TrayIcon.MessageType.WARNING;
			default -> TrayIcon.MessageType.INFO;
		};
		SwingUtilities.invokeLater(() -> icon.displayMessage(title, body, type));
	}

	/** Removes the tray icon. No-op if it was never installed. */
	public void uninstall()
	{
		if (trayIcon == null)
			return;
		SystemTray.getSystemTray().remove(trayIcon);
		trayIcon = null;
		LOGGER.debug("Tray icon removed");
	}

	private void restoreFrame()
	{
		SwingUtilities.invokeLater(() -> {
			ownerFrame.setVisible(true);
			ownerFrame.setExtendedState(ownerFrame.getExtendedState() & ~Frame.ICONIFIED);
			ownerFrame.toFront();
			ownerFrame.requestFocus();
		});
	}

	/**
	 * Draws the rbxslicer glyph - three stacked slabs - as line art on a transparent background,
	 * black if {@code dark} else white, at 2x the tray size for HiDPI. Black-on-clear is the menu bar
	 * convention, and lets macOS treat it as a template image (see
	 * {@code apple.awt.enableTemplateImages} in {@code App}).
	 *
	 * <p>The slabs are the {@code icon-*.svg} brand mark's paths (a 100-unit box, glyph spanning
	 * x 18-86, y 13-85). Drawn bottom to top, each one clears its own interior first so the slab
	 * beneath does not show through.
	 */
	private static Image buildIcon(Dimension size, boolean dark)
	{
		int side = Math.max(Math.max(size.width, size.height), 16) * 2;
		BufferedImage image = new BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB);
		Graphics2D g = image.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
		g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);

		double scale = side * 0.86 / 72;
		AffineTransform toPixels = new AffineTransform();
		toPixels.translate(side / 2.0, side / 2.0);
		toPixels.scale(scale, scale);
		toPixels.translate(-52, -49); // centre of the glyph's bounds

		g.setStroke(new BasicStroke(Math.max(1.5f, side / 22f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
		for (double[] slab : SLABS)
		{
			Path2D outline = new Path2D.Double();
			outline.moveTo(slab[0], slab[1]);
			outline.lineTo(slab[0] + 30, slab[1] - 15);
			outline.lineTo(slab[0] + 60, slab[1]);
			outline.lineTo(slab[0] + 60, slab[1] + 10);
			outline.lineTo(slab[0] + 30, slab[1] + 25);
			outline.lineTo(slab[0], slab[1] + 10);
			outline.closePath();

			Path2D fold = new Path2D.Double();
			fold.moveTo(slab[0], slab[1]);
			fold.lineTo(slab[0] + 30, slab[1] + 15);
			fold.lineTo(slab[0] + 60, slab[1]);

			Shape outlinePx = toPixels.createTransformedShape(outline);
			g.setComposite(AlphaComposite.Clear);
			g.fill(outlinePx);
			g.setComposite(AlphaComposite.SrcOver);
			g.setColor(dark ? Color.BLACK : Color.WHITE);
			g.draw(outlinePx);
			g.draw(toPixels.createTransformedShape(fold));
		}
		g.dispose();
		return image;
	}
}
