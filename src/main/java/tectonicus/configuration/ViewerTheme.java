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

/** Visual theme of the exported web map viewer. */
@Getter
@RequiredArgsConstructor
public enum ViewerTheme {
	LEAFLET("leaflet"),
	MINECRAFT("minecraft");

	private final String id;

	public static ViewerTheme fromId(String value) {
		for (ViewerTheme option : values()) {
			if (option.id.equalsIgnoreCase(value.trim())) return option;
		}
		throw new IllegalArgumentException("Unknown theme \"" + value + "\", expected one of: "
				+ Arrays.stream(values()).map(ViewerTheme::getId).collect(Collectors.joining(", ")));
	}

	@Override
	public String toString() {
		return id;
	}
}
