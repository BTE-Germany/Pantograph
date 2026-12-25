package com.alpsbte.pantograph.tiles.vector;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import javax.imageio.ImageIO;

/** A style's icons, cut from its sprite sheets. Thread-safe. */
final class Icons {

	private static final Duration TTL = Duration.ofDays(30);

	/** @param ratio pixels of the image per pixel of the map */
	record Icon(BufferedImage image, double ratio) {}

	private final Map<String, String> sheets;
	private final RemoteFiles files;
	/** By name; null until loaded. */
	private Map<String, Icon> icons;

	Icons(Map<String, String> sheets, RemoteFiles files) {
		this.sheets = sheets;
		this.files = files;
	}

	/** Null if the style has no such icon. */
	synchronized Icon icon(String name) throws IOException, InterruptedException {
		if (this.icons == null) {
			Map<String, Icon> loaded = new HashMap<>();
			for (Map.Entry<String, String> sheet : this.sheets.entrySet()) {
				byte[] index = this.files.get(sheet.getValue() + ".json", TTL);
				byte[] image = this.files.get(sheet.getValue() + ".png", TTL);
				if (index != null && image != null) {
					cut(sheet.getKey(), new String(index, StandardCharsets.UTF_8), ImageIO.read(new ByteArrayInputStream(image)), loaded);
				}
			}
			this.icons = loaded;
		}
		return this.icons.get(name);
	}

	private static void cut(String prefix, String index, BufferedImage sheet, Map<String, Icon> icons) throws IOException {
		if (sheet == null) {
			throw new IOException("The style's icons aren't an image");
		}
		try {
			for (Map.Entry<String, JsonElement> entry : JsonParser.parseString(index).getAsJsonObject().entrySet()) {
				JsonObject place = entry.getValue().getAsJsonObject();
				BufferedImage image = sheet.getSubimage(place.get("x").getAsInt(), place.get("y").getAsInt(), place.get("width").getAsInt(),
						place.get("height").getAsInt());
				icons.put(prefix + entry.getKey(), new Icon(image, MapStyle.number(place, "pixelRatio", 1)));
			}
		} catch (RuntimeException e) {
			throw new IOException("The style's icons can't be read", e);
		}
	}
}
