/*
 * Copyright (c) 2026 Tectonicus contributors. All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution. The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 */

package tectonicus.configuration;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.Arrays;
import java.util.stream.Collectors;

/** Font used for Minecraft text (item names, tooltips, container names and sign text) in the web map viewer. */
@Getter
@RequiredArgsConstructor
public enum ViewerFont {
	/** Glyphs exported from the Minecraft JAR and resource pack fonts. */
	GLYPHS("glyphs"),
	/** The bundled Mac's Minecraft web font, with system font fallback for characters it lacks. */
	MACSMINECRAFT("macsMinecraft");

	private final String id;

	public static ViewerFont fromId(String value) {
		for (ViewerFont option : values()) {
			if (option.id.equalsIgnoreCase(value.trim())) return option;
		}
		throw new IllegalArgumentException("Unknown font \"" + value + "\", expected one of: "
				+ Arrays.stream(values()).map(ViewerFont::getId).collect(Collectors.joining(", ")));
	}

	@Override
	public String toString() {
		return id;
	}
}
