/*
 * Copyright (c) 2026 Tectonicus contributors. All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution. The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 */

package tectonicus.configuration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import picocli.CommandLine;
import tectonicus.util.OutputResourcesUtil;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ViewerAppearanceConfigurationTest {
	@TempDir Path directory;

	@Test
	void defaultsToTheLeafletThemeAndMinecraftGlyphs() throws Exception {
		for (Configuration config : new Configuration[] {new Configuration(), parse("<config/><map worldDir='.'/>")}) {
			assertEquals(ViewerTheme.LEAFLET, config.getTheme());
			assertEquals(ViewerFont.GLYPHS, config.getFont());
		}
	}

	@ParameterizedTest
	@CsvSource({"minecraft, macsMinecraft, MINECRAFT, MACSMINECRAFT", " Leaflet , GLYPHS, LEAFLET, GLYPHS"})
	void parsesThemeAndFontFromTheConfigNode(String theme, String font, ViewerTheme expectedTheme, ViewerFont expectedFont) throws Exception {
		Configuration config = parse("<config theme='" + theme + "' font='" + font + "'/><map worldDir='.'/>");
		assertEquals(expectedTheme, config.getTheme());
		assertEquals(expectedFont, config.getFont());
	}

	@Test
	void rejectsUnknownValuesWithTheSupportedOnes() {
		var theme = assertThrows(IllegalArgumentException.class, () -> parse("<config theme='dark'/><map worldDir='.'/>"));
		assertTrue(theme.getMessage().contains("leaflet, minecraft"), theme.getMessage());
		var font = assertThrows(IllegalArgumentException.class, () -> parse("<config font='unifont'/><map worldDir='.'/>"));
		assertTrue(font.getMessage().contains("glyphs, macsMinecraft"), font.getMessage());
	}

	@Test
	void commandLineOverridesTheConfigFile() throws Exception {
		Configuration config = parse("<config theme='minecraft' font='macsMinecraft'/><map worldDir='.'/>");
		var commandLine = new CommandLine(config);
		commandLine.setCaseInsensitiveEnumValuesAllowed(true);
		commandLine.parseArgs("--theme", "leaflet", "--font", "glyphs");
		assertEquals(ViewerTheme.LEAFLET, config.getTheme());
		assertEquals(ViewerFont.GLYPHS, config.getFont());
		commandLine.parseArgs("--theme", "minecraft", "--font", "macsMinecraft");
		assertEquals(ViewerTheme.MINECRAFT, config.getTheme());
		assertEquals(ViewerFont.MACSMINECRAFT, config.getFont());
	}

	@ParameterizedTest
	@CsvSource({"LEAFLET, GLYPHS", "LEAFLET, MACSMINECRAFT", "MINECRAFT, GLYPHS", "MINECRAFT, MACSMINECRAFT"})
	void exportsOnlyTheStylesAndFontsTheViewerUses(ViewerTheme theme, ViewerFont font) throws Exception {
		Configuration config = parse("<map worldDir='.'/>");
		config.setTheme(theme);
		config.setFont(font);
		boolean minecraftTheme = theme == ViewerTheme.MINECRAFT;
		boolean webFont = minecraftTheme || font == ViewerFont.MACSMINECRAFT;

		String html = Files.readString(OutputResourcesUtil.outputHtml(directory.toFile(), config).toPath());
		assertEquals(minecraftTheme, html.contains("href=\"Scripts/minecraftTheme.css\""));
		assertEquals(!minecraftTheme, html.contains("href=\"Scripts/tippy-light-theme.css\""));
		assertTrue(html.indexOf("Scripts/tectonicusStyles.css") < html.indexOf("Scripts/minecraftTheme.css") || !minecraftTheme);
		assertFalse(html.contains("{{"));

		OutputResourcesUtil.outputHtmlResources(config, directory.toFile(), 4, 512, 512);
		Path scripts = directory.resolve("Scripts");
		assertTrue(Files.isRegularFile(scripts.resolve("tectonicusStyles.css")));
		assertEquals(minecraftTheme, Files.isRegularFile(scripts.resolve("minecraftTheme.css")));
		assertEquals(!minecraftTheme, Files.isRegularFile(scripts.resolve("tippy-light-theme.css")));
		assertEquals(webFont, Files.isRegularFile(scripts.resolve("fonts/macsMinecraft-Regular.woff2")));
		assertEquals(webFont, Files.isRegularFile(scripts.resolve("fonts/macsMinecraft-OFL.txt")));
		String viewer = Files.readString(scripts.resolve("tectonicus.js"));
		assertTrue(viewer.contains("var viewerTheme = \"" + theme.getId() + "\";"), viewer.lines().filter(l -> l.contains("viewerTheme =")).toList().toString());
		assertTrue(viewer.contains("var viewerFont = \"" + font.getId() + "\";"));
	}

	@Test
	void cdnExportsKeepTippyLightThemeOnlyForTheLeafletTheme() throws Exception {
		Configuration config = parse("<config useCdn='cdnjs'/><map worldDir='.'/>");
		String html = Files.readString(OutputResourcesUtil.outputHtml(directory.toFile(), config).toPath());
		assertTrue(html.contains("tippy.js/6.3.7/themes/light.min.css"));
		config.setTheme(ViewerTheme.MINECRAFT);
		html = Files.readString(OutputResourcesUtil.outputHtml(directory.toFile(), config).toPath());
		assertFalse(html.contains("themes/light"));
		assertTrue(html.contains("Scripts/minecraftTheme.css"));
	}

	private Configuration parse(String body) throws Exception {
		Path file = directory.resolve("appearance.xml");
		Files.writeString(file, "<tectonicus version='2'>" + body + "</tectonicus>");
		return XmlConfigurationParser.parseConfiguration(file.toFile());
	}
}
