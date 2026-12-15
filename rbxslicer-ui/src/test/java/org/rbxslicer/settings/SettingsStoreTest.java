package org.rbxslicer.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SettingsStoreTest
{
	private Preferences node;

	@BeforeEach
	void setUp()
	{
		node = Preferences.userRoot().node("/org/rbxslicer/settings-test-" + System.nanoTime());
	}

	@AfterEach
	void tearDown() throws BackingStoreException
	{
		node.removeNode();
	}

	@Test
	void theme_followsTheSystemUntilChosen()
	{
		assertThat(new SettingsStore(node).getTheme()).isEqualTo(SettingsStore.THEME_SYSTEM);
	}

	@Test
	void theme_survivesARestart()
	{
		new SettingsStore(node).setTheme(SettingsStore.THEME_DARK);

		assertThat(new SettingsStore(node).getTheme()).isEqualTo(SettingsStore.THEME_DARK);
	}

	@Test
	void theme_refusesAValueTheUiCannotRender()
	{
		SettingsStore store = new SettingsStore(node);
		store.setTheme(SettingsStore.THEME_LIGHT);

		assertThatThrownBy(() -> store.setTheme("sepia")).isInstanceOf(IllegalArgumentException.class);
		assertThat(store.getTheme()).isEqualTo(SettingsStore.THEME_LIGHT);
	}

	@Test
	void darkTrayIcon_isOffUntilChosen_andSurvivesARestart()
	{
		assertThat(new SettingsStore(node).isDarkTrayIcon()).isFalse();

		new SettingsStore(node).setDarkTrayIcon(true);

		assertThat(new SettingsStore(node).isDarkTrayIcon()).isTrue();
	}

	@Test
	void darkTrayIcon_tellsListenersOnlyWhenItChanges()
	{
		SettingsStore store = new SettingsStore(node);
		java.util.List<Boolean> seen = new java.util.ArrayList<>();
		store.addDarkTrayIconListener(seen::add);

		store.setDarkTrayIcon(false); // already false
		store.setDarkTrayIcon(true);
		store.setDarkTrayIcon(true); // already true
		store.setDarkTrayIcon(false);

		assertThat(seen).containsExactly(true, false);
	}

	@Test
	void theme_ignoresAStoredValueItDoesNotRecognise()
	{
		node.put("theme", "sepia");

		assertThat(new SettingsStore(node).getTheme()).isEqualTo(SettingsStore.THEME_SYSTEM);
	}
}
