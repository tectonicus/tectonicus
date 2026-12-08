/*
 * Copyright (c) 2026 Tectonicus contributors.  All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution.  The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 *
 */

package tectonicus;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import org.slf4j.LoggerFactory;
import picocli.CommandLine;
import tectonicus.util.MapLocalization;
import tectonicus.cache.PlayerSkinCache;
import tectonicus.configuration.Configuration.Mode;
import tectonicus.configuration.Dimension;
import tectonicus.configuration.DimensionInfo;
import tectonicus.configuration.Configuration;
import tectonicus.configuration.LayerConfig;
import tectonicus.configuration.DimensionConfig;
import tectonicus.configuration.WorldConfig;
import tectonicus.configuration.XmlConfigurationParser;
import tectonicus.gui.Gui;
import tectonicus.raw.LevelDat;
import tectonicus.raw.Player;
import tectonicus.texture.ZipStack;
import tectonicus.util.FileUtils;
import tectonicus.util.DirUtils;
import tectonicus.util.OutputResourcesUtil;
import tectonicus.util.Util;
import tectonicus.world.World;

import java.awt.Toolkit;
import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;

public class TectonicusApp
{
	private final Configuration config;
	private static org.slf4j.Logger log;

	private TectonicusApp(Configuration config)
	{
		this.config = config;

		if (config.isVerbose()) {
			config.setLoggingLevel(Level.TRACE);
		}
		
		Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
		root.setLevel(config.getLoggingLevel());
		
		BuildInfo.print();
		
		log.info("Started on {}", new Date());

		log.debug("System:\n\tOS Name: {}\n\tOS Architecture: {}\n\tOS Version: {}",
				getProperty("os.name"),
				getProperty("os.arch"),
				getProperty("os.version"));

		log.debug("\tJava vendor: {}\n\tJava version: {}\n\tJava VM name: {}\n\tJava VM max heap size: {} GB\n\tAwt toolkit: {}",
				getProperty("java.vendor"),
				getProperty("java.version"),
				getProperty("java.vm.name"),
				Runtime.getRuntime().maxMemory() / 1024 / 1024 / 1024,
				getProperty("awt.toolkit"));
	}
	
	/** Inputs that must survive erasing the output dir: worlds, the config, the Minecraft jars, packs, mods and Tectonicus itself. */
	private static List<Path> erasePreservedPaths(Configuration config)
	{
		List<Path> paths = new ArrayList<>();
		if (config.getConfigFile() != null)
			paths.add(config.getConfigFile());
		addPath(paths, config.getWorldDir());
		addPath(paths, config.getMinecraftJar());
		config.getTexturePacks().forEach(pack -> addPath(paths, pack));
		for (WorldConfig world : config.getWorlds()) {
			addPath(paths, world.getWorldDir());
			addPath(paths, world.getMinecraftJar());
			world.getTexturePacks().forEach(pack -> addPath(paths, pack));
			world.getModJars().forEach(mod -> addPath(paths, mod));
		}
		try {
			paths.add(Paths.get(TectonicusApp.class.getProtectionDomain().getCodeSource().getLocation().toURI()));
		} catch (Exception e) {
			log.debug("Could not find the Tectonicus jar location", e);
		}
		return paths;
	}

	private static void addPath(List<Path> paths, File file)
	{
		if (file != null)
			paths.add(file.toPath());
	}

	private static String getProperty(String key)
	{
		String result = "";
		try
		{
			result = System.getProperty(key);
		}
		catch (Exception e) {}
		return result;
	}

	/** Runs the configured mode and returns the process exit code: 0 on success, 1 if it failed. */
	public Integer run() throws java.io.IOException
	{
		int exitCode = 0;
		var mapLocalization = config.getMode() == Mode.CMD ? MapLocalization.load(config) : null;
		InteractiveRenderer interactiveRenderer = null;
		TileRenderer tileRenderer = null;
		try
		{
			MessageDigest hashAlgorithm = MessageDigest.getInstance("sha1");
			if (config.getMode() == Mode.INTERACTIVE)
			{
				interactiveRenderer = new InteractiveRenderer(config, 1024, 1024);

				tectonicus.configuration.DimensionConfig map = config.getDimensionConfig(0);
				LayerConfig layer = map.getLayer(0);
				
				PlayerSkinCache skinCache = new PlayerSkinCache(config, hashAlgorithm);
				
				try (World world = new World(interactiveRenderer.getRasteriser(), map, skinCache, config)) {
					TileRenderer.setupWorldForLayer(layer, world);

					interactiveRenderer.display(world);
				} finally {
					skinCache.destroy();
				}
				// The finally block below destroys the renderer.
			}
			else if (config.getMode() == Mode.CMD)
			{
				// Do this first before we attempt to load any caches
				if (config.eraseOutputDir())
				{
					File outputDir = config.getOutputDir();
					var hazard = FileUtils.findEraseHazard(outputDir, Paths.get("").toAbsolutePath(),
							Paths.get(System.getProperty("user.home")), erasePreservedPaths(config));
					if (hazard.isPresent())
						throw new IllegalStateException("Refusing to erase output dir " + outputDir.getAbsolutePath() + ": "
								+ hazard.get() + ". Set outputDir to a folder used only for the map, or turn off eraseOutputDir.");

					log.info("Deleting output dir: {}", outputDir.getAbsolutePath());
					
					if (!FileUtils.deleteDirectory(outputDir))
						log.warn("Some files in {} could not be deleted", outputDir.getAbsolutePath());
				}
				
				tileRenderer = new TileRenderer(config, new CommandLineOutput(), hashAlgorithm, mapLocalization);
				
				tileRenderer.output();
			}
			else if (config.getMode() == Mode.VIEWS)
			{
				tileRenderer = new TileRenderer(config, new CommandLineOutput(), hashAlgorithm);
				
				tileRenderer.renderViews();
			}
			else if (config.getMode() == Mode.PLAYERS)
			{
				final Date startTime = new Date();
				
				PlayerSkinCache skinCache = new PlayerSkinCache(config, hashAlgorithm);
				try (PlayerIconAssembler iconAssembler = new PlayerIconAssembler(skinCache)) {
					for (tectonicus.configuration.DimensionConfig map : config.getDimensions()) {
						LevelDat levelDat = new LevelDat(Minecraft.findLevelDat(map.getWorldDir().toPath()), config.getSinglePlayerName());
						List<Player> players = World.loadPlayers(map.getWorldDir(), skinCache, levelDat.getSinglePlayer());
						World.resolveSubsetOrigins(map.getWorldSubset(), levelDat, map.getDimensionInfo(), players);

						File mapDir = new File(config.getOutputDir(), "Scripts/" + map.getId());
						File playerDir = new File(mapDir, "players.js");

						File imagesDir = new File(DirUtils.getWorldImagesDir(config.getOutputDir(), map.getWorld()), "PlayerIcons");
						FileUtils.ensureExists(mapDir);
						OutputResourcesUtil.outputPlayers(playerDir, imagesDir, map, players, iconAssembler);
					}
				} finally {
					skinCache.destroy();
				}
				
				final Date endTime = new Date();
				String time = Util.getElapsedTime(startTime, endTime);
				log.debug("Player export took {}", time);
			}
			else if (config.getMode() == Mode.GUI)
			{
				Gui gui = new Gui(hashAlgorithm);
				gui.display();
			}
			else if (config.getMode() == Mode.PROFILE)
			{
				/*
				BiomeCache biomeCache = new NullBiomeCache();
				BlockFilter blockFilter = new NullBlockFilter();
				
				RegionIterator it = new AllRegionsIterator(args.worldDir());
				File regionFile = it.next();
				Region region = new Region(regionFile);
				ChunkCoord chunkCoord = region.getContainedChunks()[0];
				
				Chunk c = region.loadChunk(chunkCoord, biomeCache, blockFilter);
				
				// createGeometry profiling
				Rasteriser rasteriser = RasteriserFactory.createRasteriser(RasteriserType.LWJGL, DisplayType.Offscreen, 512, 312, 24, 8, 16, 4);
				NullBlockMaskFactory mask = new NullBlockMaskFactory();
				TexturePack texturePack = new TexturePack(rasteriser, args.minecraftJar(), args.texturePack());
				World world = new World(rasteriser, args.worldDir(), args.getDimensionDir(), args.minecraftJar(), args.texturePack(), biomeCache, hashAlgorithm, "Player", new FullWorldSubsetFactory());
				
				// Warm it up
				for (int i=0; i<100000; i++)
				{
					c.createGeometry(rasteriser, world, world.getBlockTypeRegistry(), mask, texturePack);
				}
				
				final long start = System.currentTimeMillis();
				
				for (long i=0; i<10000000000l; i++)
				{
					c.createGeometry(rasteriser, world, world.getBlockTypeRegistry(), mask, texturePack);
				}
				
				final long end = System.currentTimeMillis();
				
				final long time = end - start;
				
				System.out.println("Total time: "+time+"ms");
				
				// Original:			5120ms
				// Two-loop version:	5117ms
				*/
			}
		}
		catch (Exception | OutOfMemoryError e)
		{
			log.error("Exception: ", e);
			exitCode = 1;
		}
		finally
		{
			if (tileRenderer != null)
				tileRenderer.destroy();
			if (interactiveRenderer != null)
				interactiveRenderer.destroy();
		}
		
		if (exitCode == 0)
			log.info("Finished");
		else
			log.error("Finished with errors");

		return exitCode;
	}

	public static void main(String[] argArray) throws Exception {
		// Init the logging framework
		String logDirProperty = "tectonicus.logDir";
		String logAppendProperty = "tectonicus.logAppend";
		System.setProperty(logDirProperty, System.getProperty(logDirProperty, "log"));
		//If logAppend is false we have to delete the old log file manually because the logback RollingFileAppender append option cannot be set to false
		if (System.getProperty(logAppendProperty, "false").equals("false")) {
			Files.deleteIfExists(Paths.get(System.getProperty(logDirProperty) + "/tectonicus.log"));
		}
		log = org.slf4j.LoggerFactory.getLogger(TectonicusApp.class);
		
		//Parse command line to get config file
		Configuration m = new Configuration();
		CommandLine cmd = new CommandLine(m);
		cmd.registerConverter(Level.class, Level::toLevel);
		cmd.setCaseInsensitiveEnumValuesAllowed(true);
		CommandLine.ParseResult parseResult = cmd.parseArgs(argArray);
		
		Path configFile = m.getConfigFile();
		//If no arguments are specified search for default config filenames
		if (parseResult.originalArgs().isEmpty()) {
			boolean defaultConfigFound = false;
			List<String> configNames = Arrays.asList("tectonicus.xml", "tectonicusConfig.xml");
			for (String name : configNames) {
				Path defaultConfigPath = Paths.get(name);
				if (Files.exists(defaultConfigPath)) {
					configFile = defaultConfigPath;
					defaultConfigFound = true;
					break;
				}
			}
			
			//If no arguments and no default config file found print usage help
			if (!defaultConfigFound) {
				cmd.usage(cmd.getOut());
				System.exit(cmd.getCommandSpec().exitCodeOnUsageHelp());
			}
		}
		
		Configuration config = new Configuration();
		if (configFile != null) {
			// Load config from xml first
			config = XmlConfigurationParser.parseConfiguration(configFile.toFile());
		}

		// Load config from command line second.  Command line options will override config file options
		CommandLine commandLine = new CommandLine(config);
		commandLine.registerConverter(Level.class, Level::toLevel);
		commandLine.setCaseInsensitiveEnumValuesAllowed(true);
		commandLine.setExecutionStrategy(new CommandLine.RunFirst());
		int exitCode = commandLine.execute(argArray);
		if (exitCode != 0) System.exit(exitCode);

		if (commandLine.isUsageHelpRequested() || commandLine.isVersionHelpRequested()) {
			System.exit(commandLine.getCommandSpec().exitCodeOnUsageHelp());
		}

		if (config.isListLanguages()) {
			config.applyCommandLineOverrides(commandLine.getParseResult());
			if (!listLanguages(config, commandLine.getOut(), commandLine.getErr())) System.exit(1);
			return;
		}

		if (config.numDimensions() == 0) { //If no maps were specified in xml config add a single map and layer
			DimensionConfig map = new DimensionConfig("Map0");
			map.setNumZoomLevels(config.getNumZoomLevels());
			LayerConfig layer = new LayerConfig("LayerA", map.getId());
			map.addLayer(layer);
			map.setWorldDir(config.getWorldDir());
			//TODO: add additional map config options from command line
			config.addDimension(map);
		}

		// Command-line values explicitly override XML defaults for every rendered dimension.
		config.applyCommandLineOverrides(commandLine.getParseResult());

		if (config.getDimension() != null) {
			Dimension dimension = config.getDimension();
			config.getDimensionConfig(0).setDimension(dimension);
			config.getDimensionConfig(0).setDimensionInfo(new DimensionInfo(dimension, dimension.getId()));
		}

		TectonicusApp app = new TectonicusApp(config);

		config.printActive();

		// Workaround for sun bug 6539705 ( http://bugs.sun.com/view_bug.do?bug_id=6539705 )
		// Trigger the load of the awt libraries before we load lwjgl
		Toolkit.getDefaultToolkit();

		if (config.forceLoadAwt()) {
			System.loadLibrary("awt");
		}

		int runExitCode = app.run();
		if (runExitCode != 0)
			System.exit(runExitCode);
	}

	private static boolean listLanguages(Configuration config, PrintWriter out, PrintWriter err) throws IOException {
		var jars = new LinkedHashSet<File>();
		for (var world : config.getWorlds()) {
			String version = world.getMinecraftJar() == null ? worldVersion(world.getWorldDir()) : null;
			jars.add(Minecraft.selectMinecraftJar(world.getMinecraftJar(), version));
		}
		if (jars.isEmpty()) {
			String version = config.getMinecraftJar() == null ? worldVersion(config.getWorldDir()) : null;
			jars.add(Minecraft.selectMinecraftJar(config.getMinecraftJar(), version));
		}
		var localization = MapLocalization.load(new Configuration());
		boolean success = true;
		for (File jar : jars) {
			try (var assets = new ZipStack(jar, null, List.of())) {
				var names = localization.languageNames(assets);
				if (names.isEmpty()) {
					err.println("No Minecraft language catalog available for " + jar);
					success = false;
					continue;
				}
				if (jars.size() > 1) out.println(jar.getName());
				names.forEach((code, name) -> out.printf("%-10s %s%n", code, name));
			} catch (IOException e) {
				err.println("Unable to read Minecraft client " + jar + ": " + e.getMessage());
				success = false;
			}
		}
		out.flush();
		err.flush();
		return success;
	}

	private static String worldVersion(File worldDir) {
		if (worldDir == null || !Minecraft.isValidWorldDir(worldDir.toPath())) return null;
		return new LevelDat(Minecraft.findLevelDat(worldDir.toPath()), "").getVersion();
	}
}
