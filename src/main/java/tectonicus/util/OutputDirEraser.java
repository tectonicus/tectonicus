/*
 * Copyright (c) 2026 Tectonicus contributors.  All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution.  The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 *
 */

package tectonicus.util;

import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import tectonicus.TectonicusApp;
import tectonicus.configuration.Configuration;
import tectonicus.configuration.WorldConfig;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Erases the output directory for {@code eraseOutputDir}, but only when it is a dedicated export folder: one that was
 * set explicitly and does not overlap the render's inputs, the working directory, the home folder or a filesystem
 * root. Paths are compared after resolving links, so a link cannot hide an overlap.
 */
@Slf4j
@UtilityClass
public class OutputDirEraser
{
	/**
	 * Erases the configured output directory.
	 *
	 * @throws IllegalStateException if the directory is not safe to erase; nothing is deleted then
	 * @throws IOException if anything in it could not be deleted
	 */
	public void erase(Configuration config, Path workingDir, Path homeDir) throws IOException
	{
		File outputDir = config.getOutputDir();
		Optional<String> hazard = findHazard(outputDir, config.isOutputDirConfigured(), workingDir, homeDir, renderInputs(config));
		if (hazard.isPresent())
			throw new IllegalStateException("Refusing to erase output dir " + outputDir.getAbsolutePath() + ": "
					+ hazard.get() + ". Set outputDir to a folder used only for the map, or turn off eraseOutputDir.");

		log.info("Deleting output dir: {}", outputDir.getAbsolutePath());
		FileUtils.eraseDirectory(outputDir.toPath());
	}

	/**
	 * Checks whether erasing {@code dir} could delete anything besides a dedicated export folder.
	 *
	 * @param explicitlySet whether the output dir was configured, rather than left at its default
	 * @param inputs files and folders the render reads; erasing must neither contain nor sit inside any of them
	 * @return why erasing is unsafe, or empty if it is safe
	 */
	public Optional<String> findHazard(File dir, boolean explicitlySet, Path workingDir, Path homeDir, Collection<Path> inputs)
	{
		if (!explicitlySet)
			return Optional.of("outputDir is not set, so it defaults to the working directory");
		if (!Files.exists(dir.toPath()))
			return Optional.empty();

		Path target = canonical(dir.toPath());
		if (target.getParent() == null)
			return Optional.of("it is a filesystem root");
		if (homeDir != null && canonical(homeDir).startsWith(target))
			return Optional.of("it is or contains your home folder (" + homeDir + ")");
		if (workingDir != null && canonical(workingDir).startsWith(target))
			return Optional.of("it is or contains the working directory (" + workingDir + ")");
		for (Path input : inputs) {
			Path path = canonical(input);
			if (path.startsWith(target))
				return Optional.of("it contains " + input);
			if (target.startsWith(path))
				return Optional.of("it is inside " + input);
		}
		return Optional.empty();
	}

	/** Files and folders the render reads: worlds, the config, the Minecraft jars, packs, mods and Tectonicus itself. */
	public List<Path> renderInputs(Configuration config)
	{
		List<Path> paths = new ArrayList<>();
		if (config.getConfigFile() != null)
			paths.add(config.getConfigFile());
		add(paths, config.getWorldDir());
		add(paths, config.getMinecraftJar());
		config.getTexturePacks().forEach(pack -> add(paths, pack));
		for (WorldConfig world : config.getWorlds()) {
			add(paths, world.getWorldDir());
			add(paths, world.getMinecraftJar());
			world.getTexturePacks().forEach(pack -> add(paths, pack));
			world.getModJars().forEach(mod -> add(paths, mod));
		}
		try {
			Path code = Paths.get(TectonicusApp.class.getProtectionDomain().getCodeSource().getLocation().toURI());
			// Only the jar itself: run from a build, the classes folder sits inside the project, not beside the map.
			if (Files.isRegularFile(code))
				paths.add(code);
		} catch (Exception e) {
			log.debug("Could not find the Tectonicus jar location", e);
		}
		return paths;
	}

	private void add(List<Path> paths, File file)
	{
		if (file != null)
			paths.add(file.toPath());
	}

	/** The real path, or for a path that does not exist yet, the real path of its nearest existing ancestor plus the rest. */
	private Path canonical(Path path)
	{
		Path absolute = path.toAbsolutePath().normalize();
		Path existing = absolute;
		while (existing != null && !Files.exists(existing))
			existing = existing.getParent();
		if (existing == null)
			return absolute;
		try {
			return existing.toRealPath().resolve(existing.relativize(absolute));
		} catch (IOException e) {
			return absolute;
		}
	}
}
