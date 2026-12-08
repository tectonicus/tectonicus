/*
 * Copyright (c) 2026 Tectonicus contributors.  All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution.  The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 *
 */

package tectonicus.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tectonicus.configuration.Configuration;
import tectonicus.configuration.WorldConfig;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class OutputDirEraserTest {

	@TempDir
	Path temp;

	private Path work;
	private Path home;
	private Path world;
	private Path pack;

	private Configuration config(Path outputDir, boolean explicit) throws IOException {
		work = Files.createDirectories(temp.resolve("work"));
		home = Files.createDirectories(temp.resolve("home"));
		world = Files.createDirectories(temp.resolve("saves/world"));
		Files.writeString(world.resolve("level.dat"), "x");
		pack = Files.writeString(temp.resolve("pack.zip"), "x");
		Configuration config = new Configuration();
		config.setOutputDir(outputDir.toFile());
		config.setOutputDirConfigured(explicit);
		WorldConfig worldConfig = new WorldConfig("World0", world.toFile());
		worldConfig.setTexturePacks(List.of(pack.toFile()));
		config.addWorld(worldConfig);
		return config;
	}

	private void erase(Configuration config) throws IOException {
		OutputDirEraser.erase(config, work, home);
	}

	@Test
	void erasesDedicatedOutputDir() throws IOException {
		Path out = temp.resolve("map");
		Configuration config = config(out, true);
		Files.createDirectories(out.resolve("Images"));
		Files.writeString(out.resolve("map.html"), "x");

		erase(config);

		assertFalse(Files.exists(out));
		assertTrue(Files.exists(world.resolve("level.dat")));
	}

	@Test
	void refusesDefaultOutputDir() throws IOException {
		Configuration config = config(temp.resolve("map"), false);
		Files.createDirectories(temp.resolve("map"));

		assertThrows(IllegalStateException.class, () -> erase(config));
		assertTrue(Files.exists(temp.resolve("map")));
	}

	@Test
	void defaultConfigurationIsNotExplicit() {
		Configuration config = new Configuration();

		assertFalse(config.isOutputDirConfigured());
		assertTrue(OutputDirEraser.findHazard(config.getOutputDir(), config.isOutputDirConfigured(), temp, temp, List.of()).isPresent());
	}

	@Test
	void refusesWorkingDirectoryHomeAndRoot() throws IOException {
		config(temp.resolve("map"), true);

		assertTrue(OutputDirEraser.findHazard(work.toFile(), true, work, home, List.of()).isPresent());
		assertTrue(OutputDirEraser.findHazard(temp.toFile(), true, work, home, List.of()).isPresent());
		assertTrue(OutputDirEraser.findHazard(home.toFile(), true, work, home, List.of()).isPresent());
		File root = temp.toAbsolutePath().getRoot().toFile();
		assertTrue(OutputDirEraser.findHazard(root, true, work, home, List.of()).isPresent());
	}

	@Test
	void refusesOutputDirContainingTheWorld() throws IOException {
		Configuration config = config(temp.resolve("saves"), true);

		assertThrows(IllegalStateException.class, () -> erase(config));
		assertTrue(Files.exists(world.resolve("level.dat")));
	}

	@Test
	void refusesOutputDirInsideTheWorld() throws IOException {
		Path out = temp.resolve("saves/world/region");
		Configuration config = config(out, true);
		Files.createDirectories(out);
		Files.writeString(out.resolve("r.0.0.mca"), "x");

		assertThrows(IllegalStateException.class, () -> erase(config));
		assertTrue(Files.exists(out.resolve("r.0.0.mca")));
	}

	@Test
	void refusesOutputDirHoldingAResourcePack() throws IOException {
		Path out = temp.resolve("map");
		Configuration config = config(out, true);
		Path mapPack = Files.writeString(Files.createDirectories(out).resolve("faithful.zip"), "x");
		config.getWorlds().getFirst().setTexturePacks(List.of(mapPack.toFile()));

		assertThrows(IllegalStateException.class, () -> erase(config));
		assertTrue(Files.exists(mapPack));
	}

	@Test
	void refusesLinkedOutputDirPointingAtTheWorld() throws IOException {
		Path link = temp.resolve("map");
		Configuration config = config(link, true);
		assumeTrue(FileUtilsTests.tryLink(link, world));

		assertThrows(IllegalStateException.class, () -> erase(config));
		assertTrue(Files.exists(world.resolve("level.dat")));
	}

	@Test
	void erasesThroughLinksWithoutFollowingThem() throws IOException {
		Path out = temp.resolve("map");
		Configuration config = config(out, true);
		Files.createDirectories(out);
		assumeTrue(FileUtilsTests.tryLink(out.resolve("worldLink"), world));

		erase(config);

		assertFalse(Files.exists(out));
		assertTrue(Files.exists(world.resolve("level.dat")));
	}

	@Test
	void missingOutputDirIsNotAnError() throws IOException {
		Configuration config = config(temp.resolve("map"), true);

		erase(config);

		assertFalse(Files.exists(temp.resolve("map")));
	}
}
