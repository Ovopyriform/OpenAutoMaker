package org.rbxslicer.shell;

import java.awt.Component;
import java.util.ArrayList;
import java.util.List;

import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;

import org.junit.jupiter.api.Test;
import org.rbxslicer.browser.BrowserPanel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/** Off macOS the Java bar is the only menu, so it must carry what the screen menu bar splits off. */
class MenuBarFactoryTest
{
	private final BrowserPanel panel = mock(BrowserPanel.class);
	private final MainWindow window = mock(MainWindow.class);

	private static List<String> menus(JMenuBar bar)
	{
		List<String> names = new ArrayList<>();
		for (int i = 0; i < bar.getMenuCount(); i++)
			names.add(bar.getMenu(i).getText());
		return names;
	}

	private static List<String> items(JMenu menu)
	{
		List<String> names = new ArrayList<>();
		for (Component c : menu.getMenuComponents())
			if (c instanceof JMenuItem item)
				names.add(item.getText());
		return names;
	}

	@Test
	void windowsAndLinux_haveSettingsQuitAndAboutInTheBar()
	{
		JMenuBar bar = MenuBarFactory.build(window, panel, false).bar();

		assertThat(menus(bar)).containsExactly("File", "Edit", "View", "Project", "Printer", "Help");
		assertThat(items(bar.getMenu(0))).endsWith("Settings…", "Quit");
		assertThat(items(bar.getMenu(5))).containsExactly("About rbxslicer");

		bar.getMenu(0).getItem(bar.getMenu(0).getItemCount() - 1).doClick(0);
		verify(window).requestClose();
		bar.getMenu(5).getItem(0).doClick(0);
		verify(window).showAbout();
	}

	@Test
	void macLeavesSettingsQuitAndAboutToTheApplicationMenu()
	{
		JMenuBar bar = MenuBarFactory.build(window, panel, true).bar();

		assertThat(menus(bar)).containsExactly("File", "Edit", "View", "Project", "Printer", "Window");
		assertThat(items(bar.getMenu(0))).doesNotContain("Settings…", "Quit");
	}

	@Test
	void anItemThatNeedsPageContext_followsItsActionsEnabledState()
	{
		AppMenus menus = MenuBarFactory.build(window, panel, false);
		JMenuItem slice = projectItem(menus, "Slice");

		assertThat(slice.isEnabled()).isFalse();
		menus.items().get("project.slice").setEnabled(true);
		assertThat(slice.isEnabled()).isTrue();
	}

	@Test
	void projectMenuOffersExportGcode_disabledUntilThePageSaysASliceIsReady()
	{
		AppMenus menus = MenuBarFactory.build(window, panel, false);
		JMenuItem export = projectItem(menus, "Export G-code…");

		assertThat(export.isEnabled()).isFalse();
		menus.items().get("project.exportGcode").setEnabled(true);
		assertThat(export.isEnabled()).isTrue();
	}

	private static JMenuItem projectItem(AppMenus menus, String label)
	{
		JMenu project = menus.bar().getMenu(3);
		for (int i = 0; i < project.getItemCount(); i++)
		{
			JMenuItem item = project.getItem(i);
			if (item != null && label.equals(item.getText()))
				return item;
		}
		throw new AssertionError("No Project menu item " + label);
	}
}
