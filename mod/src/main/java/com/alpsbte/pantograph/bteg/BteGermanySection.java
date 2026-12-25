package com.alpsbte.pantograph.bteg;

import com.alpsbte.pantograph.Pantograph;
import com.alpsbte.pantograph.config.PantographConfig;
import com.alpsbte.pantograph.map.sidebar.SettingRow;
import com.alpsbte.pantograph.map.sidebar.SettingsSection;
import java.util.List;
import net.minecraft.network.chat.Component;

/** The sidebar's "BTE Germany" section. Every change is saved right away. */
public final class BteGermanySection {

	private BteGermanySection() {}

	public static SettingsSection create() {
		return new SettingsSection("bteg", Component.translatable("pantograph.sidebar.bteg"), List.of(
				new SettingRow.Toggle(Component.translatable("pantograph.bteg.show"),
						() -> settings().show, value -> change(() -> settings().show = value)),
				new SettingRow.Toggle(Component.translatable("pantograph.bteg.world"),
						() -> settings().world, value -> change(() -> settings().world = value)),
				new SettingRow.Toggle(Component.translatable("pantograph.bteg.fill"),
						() -> settings().fill, value -> change(() -> settings().fill = value)),
				new SettingRow.Toggle(Component.translatable("pantograph.bteg.minimap"),
						() -> settings().onMinimap, value -> change(() -> settings().onMinimap = value)),
				new SettingRow.Info(Regions::status), new SettingRow.Info(Regions::worldStatus)));
	}

	private static PantographConfig.BteGermany settings() {
		return Pantograph.config().bteGermany;
	}

	private static void change(Runnable change) {
		change.run();
		Pantograph.saveConfig();
		Regions.redraw();
	}
}
