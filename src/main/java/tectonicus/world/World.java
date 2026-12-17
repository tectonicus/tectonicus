/*
 * Copyright (c) 2026 Tectonicus contributors.  All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution.  The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 *
 */

package tectonicus.world;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.Getter;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;
import org.joml.Vector3f;
import tectonicus.Block;
import tectonicus.BlockContext;
import tectonicus.BlockIds;
import tectonicus.BlockMaskFactory;
import tectonicus.BlockOcclusion;
import tectonicus.BlockRegistryParser;
import tectonicus.BlockType;
import tectonicus.BlockTypeRegistry;
import tectonicus.Minecraft;
import tectonicus.NullBlockMaskFactory;
import tectonicus.RegionCache;
import tectonicus.RegionCoord;
import tectonicus.Version;
import tectonicus.WorldStats;
import tectonicus.blockTypes.Air;
import tectonicus.blockregistry.BlockRegistry;
import tectonicus.blockregistry.BlockStateWrapper;
import tectonicus.cache.BiomeCache;
import tectonicus.cache.BiomeData;
import tectonicus.cache.CacheUtil;
import tectonicus.cache.PlayerSkinCache;
import tectonicus.cache.PlayerSkinCache.CacheEntry;
import tectonicus.chunk.Chunk;
import tectonicus.chunk.OverworldLightmap;
import tectonicus.chunk.NetherLightmap;
import tectonicus.chunk.ChunkCoord;
import tectonicus.chunk.GeometryFailures;
import tectonicus.chunk.LightSample;
import tectonicus.chunk.ChunkLocator;
import tectonicus.configuration.Configuration;
import tectonicus.configuration.Dimension;
import tectonicus.configuration.DimensionInfo;
import tectonicus.configuration.LightFace;
import tectonicus.configuration.LightStyle;
import tectonicus.configuration.SwampWaterTint;
import tectonicus.configuration.filter.SignFilter;
import tectonicus.exceptions.IncompatibleVersionException;
import tectonicus.paintingregistry.PaintingRegistry;
import tectonicus.rasteriser.AlphaFunc;
import tectonicus.rasteriser.BlendFunc;
import tectonicus.rasteriser.PrimitiveType;
import tectonicus.rasteriser.Rasteriser;
import tectonicus.raw.BeaconEntity;
import tectonicus.raw.BedEntity;
import tectonicus.raw.Biome;
import tectonicus.raw.BiomeIds;
import tectonicus.raw.BiomeUtils;
import tectonicus.raw.Biomes;
import tectonicus.raw.BiomesOld;
import tectonicus.raw.BlockProperties;
import tectonicus.raw.ContainerEntity;
import tectonicus.raw.LevelDat;
import tectonicus.raw.Player;
import tectonicus.raw.RawChunk;
import tectonicus.raw.SignEntity;
import tectonicus.renderer.Camera;
import tectonicus.renderer.Geometry;
import tectonicus.texture.SubTexture;
import tectonicus.texture.TexturePack;
import tectonicus.util.Colour4f;
import tectonicus.util.DirUtils;
import tectonicus.util.MapLocalization;
import tectonicus.util.Util;
import tectonicus.util.Vector3d;
import tectonicus.util.Vector3l;
import tectonicus.world.filter.BlockFilter;
import tectonicus.world.filter.CompositeBlockFilter;
import tectonicus.world.filter.NullBlockFilter;
import tectonicus.world.subset.RegionIterator;
import tectonicus.world.subset.WorldSubset;

import java.awt.Color;
import java.awt.Point;
import java.io.File;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static tectonicus.Version.VERSIONS_6_TO_8;
import static tectonicus.Version.VERSIONS_9_TO_11;
import static tectonicus.Version.VERSION_5;
import static tectonicus.Version.VERSION_12;
import static tectonicus.Version.VERSION_13;
import static tectonicus.Version.VERSION_15;
import static tectonicus.Version.VERSION_UNKNOWN;

@Slf4j
public class World implements BlockContext, AutoCloseable
{
	private static final int BATCH_SIZE = 128;
	private static final int MAX_GEOMETRY_WORKERS = 8;
	/** Evicted chunks left loaded while prefetching keeps the caches busy, before a draw waits to unload them. */
	private static final int MAX_DEFERRED_UNLOADS = 256;
	
	private final Version textureVersion;
	@Getter
	private final boolean usingProgrammerArt;
	
	private final Rasteriser rasteriser;
	private boolean sortTranslucentFaces;
	@Getter
	private boolean legacyWater;
	private boolean minecraft10SwampColors;
	private boolean useBiomeColours;

	public boolean useBiomeColours() { return useBiomeColours; }
	@Getter
	private SwampWaterTint swampWaterTint;
	private boolean proceduralFluidTextures;

	@Override
	public boolean useProceduralFluidTextures() { return proceduralFluidTextures; }

	@Override
	public boolean isMinecraft10SwampColors() { return minecraft10SwampColors; }
	@Getter
	private int biomeBlendRadius;
	private final BiomeSampler biomeSampler;
	private final int defaultBiomeBlendRadius;
	@Getter
	private final File worldDir;
	private final File dimensionDir;
	@Getter
	private final Dimension dimension;
	@Getter
	private final DimensionInfo dimensionInfo;
	@Getter
	private final boolean alphaWorld;
	
	private BlockTypeRegistry registry;
	@Getter
	private BlockRegistry modelRegistry;
	@Getter
	private PaintingRegistry paintingRegistry;
	
	@Getter
	private final LevelDat levelDat;

	@Getter
	private final WorldInfo worldInfo;
	
	private final List<Player> players;
	private final PlayerSkinCache playerSkinCache;
	
	@Getter
	private final ConcurrentLinkedQueue<ContainerEntity> containers;
	@Getter
	private final Queue<BedEntity> beds;
	@Getter
	private final Queue<BeaconEntity> beacons;
	private record BeaconPosition(int x, int y, int z) {}
	private final Map<BeaconPosition, Integer> beaconLevels = new ConcurrentHashMap<>();
	// Render filters and map cropping must not remove blocks from a beacon's pyramid.
	private final Cache<ChunkCoord, RawChunk> unfilteredChunks = Caffeine.newBuilder().maximumSize(32).build();
	
	@Getter
	private final TexturePack texturePack;
	private final SavedMaps savedMaps;
	
	private final RegionCache regionCache;
	private final ChunkLocator chunkLocator;

	private final RawCache rawLoadedChunks;
	private final GeometryCache geometryLoadedChunks;
	// Biome tint samples of the chunk whose geometry is being built.
	private final ThreadLocal<TintSampleCache> tintSamples = ThreadLocal.withInitial(TintSampleCache::new);
	private final GeometryBuilder geometryBuilder;
	
	private LightStyle lightStyle;
	@Getter
	private boolean smoothLit;
	@Getter
	private boolean oldGrayscaleLighting;
	@Getter
	private float lightmapBrightness;
	private OverworldLightmap overworldLightmap = OverworldLightmap.forBrightness(0);
	private NetherLightmap netherLightmap = NetherLightmap.forBrightness(NetherLightmap.DEFAULT_BRIGHTNESS);

	private int defaultBlockId;
	private String defaultBlockName = Block.AIR.getName();
	
	private BlockFilter blockFilter;
	private BlockMaskFactory blockMaskFactory;
	
	private final BiomeCache biomeCache;

	@Getter
	private final WorldSubset worldSubset;
	private boolean useSubsetHeightBounds = true;
	
	private final Geometry daySkybox, nightSkybox;
	
	@Getter
	private final SignFilter signFilter;
	@Getter
	private final float cameraAngleRad;
	@Getter
	private final float cameraElevationRad;

	private final Set<String> unknownBlocks; // Block names already warned about, so each is reported once
	/** Blocks, entities and chunks left out of this dimension's render because drawing them failed. */
	@Getter
	private final GeometryFailures geometryFailures = new GeometryFailures();
	// Set by drawing a chunk with something missing; see takeIncompleteDraw. Drawing is single threaded.
	private boolean drewIncompleteChunk;

	public World(Rasteriser rasteriser, tectonicus.configuration.DimensionConfig map, PlayerSkinCache playerSkinCache, Configuration config) {
		this(rasteriser, map, null, playerSkinCache, config);
	}

	public World(Rasteriser rasteriser, tectonicus.configuration.DimensionConfig map, BiomeCache biomeCache, PlayerSkinCache playerSkinCache, Configuration config)
	{
		this.rasteriser = rasteriser;
		this.sortTranslucentFaces = map.isSortTranslucentFaces();
		this.legacyWater = map.isLegacyWater();
		this.minecraft10SwampColors = map.isMinecraft10SwampColors();
		this.useBiomeColours = map.useBiomeColours();
		this.swampWaterTint = map.getSwampWaterTint();
		this.proceduralFluidTextures = map.isProceduralFluidTextures();
		this.signFilter = map.getSignFilter();
		this.cameraAngleRad = map.getCameraAngleRad();
		this.cameraElevationRad = map.getCameraElevationRad();
		
		this.defaultBlockId = BlockIds.AIR;
		this.blockFilter = new NullBlockFilter();

		this.worldDir = map.getWorldDir();
		this.dimension = map.getDimension();
		this.dimensionInfo = map.getDimensionInfo();

		log.info("Loading world from base dir {} with dimension {}", worldDir.getPath(), dimension);

		this.playerSkinCache = playerSkinCache;
		
		// Check that this looks like a world dir
		if (!Minecraft.isValidWorldDir(worldDir.toPath()))
			throw new RuntimeException("Invalid world dir! No level.dat found at "+Minecraft.findLevelDat(worldDir.toPath()));
		
		// TODO: Better error handling here.
		// World should throw Exception?
		try {
			log.info("Loading level.dat");
			levelDat = new LevelDat(Minecraft.findLevelDat(worldDir.toPath()), config.getSinglePlayerName());
			if (dimension == Dimension.END && levelDat.getSpawnDimension() != Dimension.END) {
				levelDat.setSpawnPosition(100, 49, 0);  // Location of obsidian platform where the player spawns
			}
		} catch (Exception e) {
			throw new RuntimeException(e);
		}

		alphaWorld = levelDat.isAlpha();
		if (alphaWorld && dimension != Dimension.OVERWORLD && dimension != Dimension.NETHER)
			throw new RuntimeException("Alpha world rendering only supports the Overworld and Nether dimensions");
		
		Version version = VERSION_UNKNOWN;
		String worldVersion = levelDat.getVersion(); //Version tag was added in 1.9
		if (worldVersion != null)
			version = Minecraft.getVersion(worldVersion);
		
		// Use the world dir and the dimension to find the dimension dir
		dimensionDir = DirUtils.getDimensionDir(worldDir.toPath(), dimensionInfo).toFile();
		log.debug("Full dimension dir: {}", dimensionDir.getAbsolutePath());
		
		if (alphaWorld && !dimensionDir.exists())
			throw new RuntimeException("Invalid dimension dir! Missing " + dimensionDir.getAbsolutePath());
		if (!alphaWorld && !Minecraft.isValidDimensionDir(dimensionDir))
			throw new RuntimeException("Invalid dimension dir! No /region/*.mcr or /region/*.mca found in "+dimensionDir.getAbsolutePath());

		regionCache = new RegionCache(dimensionDir);
		DimensionHeight dimensionHeight = DimensionHeight.resolve(worldDir.toPath(), levelDat.getDimensionTypes(), levelDat.getDataPacks(),
				dimensionInfo.name(), dimension, version, regionCache.getFormat());
		Minecraft.setDimensionHeight(dimensionHeight);
		boolean sectionArrayOffset = dimensionHeight.minY() != 0;

		tectonicus.configuration.WorldConfig worldConfig = map.getWorld();
		File minecraftJar = worldConfig != null ? worldConfig.getMinecraftJar() : config.getMinecraftJar();
		if (minecraftJar == null) {
			log.info("No Minecraft jar specified.");
			minecraftJar = Minecraft.selectMinecraftJar(null, worldVersion);
		}
		if (worldConfig != null)
			worldConfig.setMinecraftJar(minecraftJar);
		log.info("Using Minecraft jar: {}", minecraftJar.getName());

		worldInfo = new WorldInfo(version, sectionArrayOffset, dimensionHeight.minY());

		this.blockMaskFactory = new NullBlockMaskFactory();

		log.info("Loading textures");
		usingProgrammerArt = worldConfig != null ? worldConfig.isUsingProgrammerArt() : config.isUsingProgrammerArt();
		texturePack = new TexturePack(rasteriser, minecraftJar,
				worldConfig != null ? worldConfig.getTexturePacks() : config.getTexturePacks(),
				usingProgrammerArt,
				map.getModJars(), levelDat.getDataPacks(), MapLocalization.parseLocale(config.getMapLocale()));
		this.textureVersion = texturePack.getVersion();
		// Pre-1.9 saves have no version name in level.dat. Use the configured game's assets.
		boolean legacyMapPalette = version == VERSION_UNKNOWN && (textureVersion.getNumVersion() <= VERSION_5.getNumVersion()
				|| textureVersion == VERSIONS_6_TO_8 && !texturePack.getZipStack().hasFile("assets/minecraft/textures/blocks/ice_packed.png"));
		savedMaps = new SavedMaps(worldDir.toPath(), rasteriser, legacyMapPalette);
		this.defaultBiomeBlendRadius = BiomeColorBlender.resolveRadius(map, version, textureVersion);
		this.biomeBlendRadius = defaultBiomeBlendRadius;
		this.biomeSampler = new BiomeSampler(levelDat.getWorldSeed(), version, dimension);
		if (levelDat.getWorldSeed() == null && version.getNumVersion() >= VERSION_15.getNumVersion())
			log.warn("World seed is missing; falling back to direct biome lookup");
		log.debug("Biome blend radius: {}", biomeBlendRadius);
		
		log.debug("World version: {}", worldVersion);
		// Is this actually helpful?
		if (worldVersion != null && textureVersion.getNumVersion() >= VERSIONS_9_TO_11.getNumVersion()) {
			switch (worldVersion.contains(".") ? worldVersion.split("\\.")[1] : "") {
				case "9", "10", "11":
					if (!textureVersion.equals(VERSIONS_9_TO_11))
						throw new IncompatibleVersionException(textureVersion, worldVersion);
					break;
				case "12":
					if (!textureVersion.equals(VERSION_12))
						throw new IncompatibleVersionException(textureVersion, worldVersion);
					break;
				case "13":
					if (!textureVersion.equals(VERSION_13))
						throw new IncompatibleVersionException(textureVersion, worldVersion);
					break;
				default:
			}
		}

		players = loadPlayers(worldDir, playerSkinCache, levelDat.getSinglePlayer());
		
		containers = new ConcurrentLinkedQueue<>();
		beds = new ConcurrentLinkedQueue<>();
		beacons = new ConcurrentLinkedQueue<>();
		
		this.biomeCache = biomeCache != null ? biomeCache
				: CacheUtil.createBiomeCache(config, map, minecraftJar, regionCache.getFormat(), levelDat.getWorldSeed());
		try {
			chunkLocator = new ChunkLocator(this.biomeCache, regionCache, dimensionDir);

			log.debug("Current world max chunk height: {}", Minecraft.getChunkHeight());
		
			this.worldSubset = map.getWorldSubset();
			resolveSubsetOrigins(worldSubset, levelDat, dimensionInfo, players);
		
			log.debug("worldSubset: {}", this.worldSubset);
                
			rawLoadedChunks = new RawCache(2048, (coord) -> {
                        CompositeBlockFilter composite = new CompositeBlockFilter();
                        composite.add(blockFilter);
                        composite.add(useSubsetHeightBounds ? worldSubset.getRenderBlockFilter(coord) : worldSubset.getBlockFilter(coord));

                        return chunkLocator.loadChunk(coord, composite, null, worldInfo);
                });
			long videoMemory = rasteriser.getVideoMemoryBytes();
			long freeVideoMemory = rasteriser.getAvailableVideoMemoryBytes();
			// Vertex memory reserved for an earlier dimension is reused, so it counts as available.
			long available = freeVideoMemory < 0 ? -1 : freeVideoMemory + Math.max(0, rasteriser.getVertexMemoryReservedBytes());
			long vertexMemory = GeometryCache.chooseVertexMemoryBytes(videoMemory, available,
					System.getProperty(GeometryCache.BUDGET_PROPERTY));
			rasteriser.setVertexMemoryLimit(vertexMemory);
			long geometryBudget = GeometryCache.cacheBudgetBytes(vertexMemory);
			log.debug("Vertex memory: {} MB, geometry cache budget: {} MB (video memory: {}, free: {})",
					vertexMemory / GeometryCache.MB, geometryBudget / GeometryCache.MB,
					videoMemory > 0 ? videoMemory / GeometryCache.MB + " MB" : "not reported",
					freeVideoMemory >= 0 ? freeVideoMemory / GeometryCache.MB + " MB" : "not reported");
			geometryLoadedChunks = new GeometryCache(geometryBudget, (coord) -> {
                        Chunk chunk = rawLoadedChunks.get(coord);
						if (chunk == null) {
							// The region header listed this chunk but it could not be read. Draw nothing for it
							// rather than failing the whole render; the load error has already been logged.
							return new Chunk(coord, this.biomeCache);
						}
						BlockMaskFactory maskFactory = blockMaskFactory;
						if (useSubsetHeightBounds && worldSubset.hasHeightBounds() && !(blockMaskFactory instanceof NullBlockMaskFactory)) {
							// Determine the cave surface from the terrain before the Y cut.
							RawChunk original = loadUnfilteredChunk(coord);
							if (original != null)
								maskFactory = (chunkCoord, raw) -> blockMaskFactory.createMask(chunkCoord, original);
						}
						TintSampleCache samples = tintSamples.get();
						samples.begin(coord);
						try {
							chunk.createGeometry(rasteriser, this, registry, modelRegistry, maskFactory, texturePack);
						} catch (RuntimeException e) {
							// Single blocks and entities are already skipped inside createGeometry. This is a failure
							// outside them, or a chunk where too many of them failed.
							geometryFailures.chunkFailed(coord, e);
							chunk.unloadGeometry();
						} finally {
							samples.end();
						}

                        return chunk;
                });
		
			this.lightStyle = LightStyle.None;
		
			this.daySkybox = SkyboxUtil.generateDaySkybox(rasteriser);
			this.nightSkybox = SkyboxUtil.generateNightSkybox(rasteriser);

			this.unknownBlocks = ConcurrentHashMap.newKeySet();

			this.smoothLit = map.isSmoothLit();
			this.oldGrayscaleLighting = map.useOldGrayscaleLighting();
			applyLightmapBrightness(map);
			int workerCount = Math.min(Runtime.getRuntime().availableProcessors(), MAX_GEOMETRY_WORKERS);
			geometryBuilder = workerCount > 1
					? new GeometryBuilder(workerCount, Thread.ofPlatform().name("geometry-builder-", 1).factory(), geometryLoadedChunks::get)
					: null;
		} catch (RuntimeException | Error e) {
			this.biomeCache.close();
			throw e;
		}
	}

	@Override
	public void close() {
		try {
			if (geometryBuilder != null)
				geometryBuilder.close();
			geometryFailures.logSummary("Dimension " + dimension);
			tintSamples.remove();
			flushGeometryCache();
			daySkybox.destroy();
			nightSkybox.destroy();
			savedMaps.close();
			// Without this each dimension leaves its block, font and sign textures in GPU memory.
			texturePack.close();
		} finally {
			biomeCache.close();
		}
	}

	@Override
	public SubTexture getMapTexture(int mapId) {
		return savedMaps.getTexture(mapId);
	}

	public byte[] getMapContentHash(int mapId) {
		return savedMaps.getContentHash(mapId);
	}
	
	public static void resolveSubsetOrigins(WorldSubset subset, LevelDat levelDat, DimensionInfo dimensionInfo, List<Player> players) {
		if (!subset.needsOrigin()) {
			return;
		}

		Vector3l origin = levelDat.getSpawnPosition();
		Dimension spawnDimension = levelDat.getSpawnDimension();
		Dimension dimension = dimensionInfo.dimension();

		if (dimension == Dimension.OVERWORLD && spawnDimension != Dimension.OVERWORLD) {
			origin = getOriginFromPlayers(new Vector3l(0, 64, 0), dimensionInfo, players);
		} else if (dimension == Dimension.NETHER && spawnDimension != Dimension.NETHER) {
			if (spawnDimension == Dimension.OVERWORLD) {
				origin.x = Math.floorDiv(origin.x, 8);
				origin.z = Math.floorDiv(origin.z, 8);
			}
			origin = getOriginFromPlayers(origin, dimensionInfo, players);
		} else if (dimension == Dimension.END && spawnDimension != Dimension.END) {
			origin = new Vector3l(100, 49, 0); // The End's obsidian arrival platform.
		}
		subset.setOrigin(origin);
	}
	
	public Vector3l getOriginFromPlayers(Vector3l startPoint, DimensionInfo dimension) {
		return getOriginFromPlayers(startPoint, dimension, players);
	}

	private static Vector3l getOriginFromPlayers(Vector3l startPoint, DimensionInfo dimension, List<Player> players) {
		Vector3l origin = startPoint;
		double prevDistance = 99999999999d;
		
		//TODO: need to use player filter here
		for (Player player : players) {
			if (player.isInDimension(dimension)) {
				Vector3d position = player.getPosition();
				double distance = Math.hypot(position.x - startPoint.x, position.z - startPoint.z);
				if (distance < prevDistance) {
					origin = new Vector3l((long) position.x, (long) position.y, (long) position.z);
					prevDistance = distance;
				}				
			}
			
			Vector3l position = player.getSpawnPosition();
			if (position != null && player.getSpawnDimensionId().equals(dimension.name())) { //Players may not have a spawn position set
				double distance = Math.hypot(position.x - (double) startPoint.x, position.z - (double) startPoint.z);
				if (distance < prevDistance) {
					origin = new Vector3l(position.x, position.y, position.z);
					prevDistance = distance;
				}
			}
		}
		
		return origin;
	}
	
	public void loadBlockRegistry(String customConfigPath, final boolean useDefaultBlocks) {
		registry = new BlockTypeRegistry();
		registry.setDefaultBlock(new Air());
		
		if (modelRegistry == null)
			modelRegistry = new BlockRegistry(texturePack);  // Shared across layers and beacon discovery
		paintingRegistry = new PaintingRegistry(texturePack);
		
		BlockRegistryParser parser = new BlockRegistryParser(texturePack, biomeCache, signFilter);
		
		if (useDefaultBlocks) {
			switch (this.textureVersion) {
				case VERSION_ALPHA_BETA:
					parser.parse("defaultBlockConfigMCAlphaBeta.xml", registry);
					break;
				case VERSION_4:
					parser.parse("defaultBlockConfigMC1.4.xml", registry);
					break;
				case VERSION_5:
					parser.parse("defaultBlockConfigMC1.5.xml", registry);
					break;
				case VERSIONS_6_TO_8:
					parser.parse("defaultBlockConfigMC1.8.xml", registry);
					break;
				case VERSIONS_9_TO_11:
					parser.parse("defaultBlockConfigMC1.9.xml", registry);
					break;
				case VERSION_12:
					parser.parse("defaultBlockConfigMC1.12.xml", registry);
					break;
				case VERSION_13:
					parser.parse("defaultBlockConfigMC1.13.xml", registry);
					break;
				case VERSION_14:
					parser.parse("defaultBlockConfigMC1.14.xml", registry);
					break;
				case VERSION_15, VERSION_16, VERSION_17, VERSION_18, VERSION_19:
					parser.parse("defaultBlockConfigMC1.15-1.19.xml", registry);
					break;
				case VERSION_20, VERSION_21:
					parser.parse("defaultBlockConfigMC1.20-1.21.8.xml", registry);
					break;
				case VERSION_21_9_PLUS, VERSION_26_1:
					parser.parse("defaultBlockConfigMC1.21.9-26.1.xml", registry);
					break;
				default:
					parser.parse("defaultBlockConfig.xml", registry);
					break;
			}
		} else {
			parser.parse("defaultBlockConfig.xml", registry);
		}
		
		if (customConfigPath != null && !customConfigPath.isEmpty())
			parser.parse(customConfigPath, registry);
		
		flushChunkCache();
		flushGeometryCache();
	}
	
	public BiomeCache getBiomeCache()
	{
		return biomeCache;
	}

	public void applyRenderOptions(tectonicus.configuration.RenderOptions options) {
		flushGeometryCache();
		smoothLit = options.isSmoothLit();
		oldGrayscaleLighting = options.useOldGrayscaleLighting();
		applyLightmapBrightness(options);
		sortTranslucentFaces = options.isSortTranslucentFaces();
		legacyWater = options.isLegacyWater();
		minecraft10SwampColors = options.isMinecraft10SwampColors();
		useBiomeColours = options.useBiomeColours();
		swampWaterTint = options.getSwampWaterTint();
		proceduralFluidTextures = options.isProceduralFluidTextures();
		biomeBlendRadius = options.isBiomeBlendRadiusConfigured() ? options.getBiomeBlendRadius() : defaultBiomeBlendRadius;
	}

	private void applyLightmapBrightness(tectonicus.configuration.RenderOptions options) {
		float brightness = options.getLightmapBrightness();
		if (lightmapBrightness != brightness) {
			overworldLightmap = OverworldLightmap.forBrightness(brightness);
			lightmapBrightness = brightness;
		}
		if (dimension == Dimension.NETHER) {
			float netherBrightness = options.getLightmapBrightness(NetherLightmap.DEFAULT_BRIGHTNESS);
			if (netherLightmap.brightness() != netherBrightness)
				netherLightmap = NetherLightmap.forBrightness(netherBrightness);
		}
	}

	public float getNetherLightmapBrightness() {
		return netherLightmap.brightness();
	}

	private NetherLightmap getNetherNightLightmap() {
		return isNetherNightLighting() ? netherLightmap : null;
	}

	public void setLightStyle(LightStyle style)
	{
		// Clear the geometry cache if style has changed
		if (this.lightStyle != style)
		{
			flushChunkCache();
		}
		
		this.lightStyle = style;
	}
	
	@Override
	public boolean isNetherNightLighting() {
		return dimension == Dimension.NETHER && lightStyle == LightStyle.Night;
	}

	@Override
	public LightStyle getLightStyle()
	{
		return lightStyle;
	}

	@Override
	public boolean useOldGrayscaleLighting()
	{
		return oldGrayscaleLighting;
	}
	
	public void setDefaultBlockId(final int blockId)
	{
		// Clear the geometry cache if id has changed
		if (this.defaultBlockId != blockId)
		{
			flushChunkCache();
		}
		
		this.defaultBlockId = blockId;
	}

	public void setDefaultBlockName(final String blockName)
	{
		// Clear the geometry cache if block has changed
		if (!this.defaultBlockName.equals(blockName))
		{
			flushChunkCache();
		}

		this.defaultBlockName = blockName;
	}
	
	public void setBlockFilter(BlockFilter filter)
	{
		if (filter == null)
			throw new NullPointerException();
		
		flushChunkCache();
		
		this.blockFilter = filter;
	}
	
	public BlockFilter getBlockFilter()
	{
		return blockFilter;
	}

	public PortalSearch getPortalSearch() {
		return PortalSearch.forSave(levelDat.getDataVersion(), levelDat.getVersion(), regionCache.getFormat(), dimension);
	}
	
	public PlayerSkinCache getPlayerSkinCache()
	{
		return playerSkinCache;
	}
	
	public void setBlockMaskFactory(BlockMaskFactory factory)
	{
		if (factory == null)
			throw new NullPointerException();
		
		flushChunkCache();
		
		this.blockMaskFactory = factory;
	}
	
	public RegionIterator createRegionIterator()
	{
		return worldSubset.createRegionIterator(regionCache.getFormat(), dimensionDir);
	}
	
	public ChunkCoord[] getAlphaChunkCoords() {
		return chunkLocator.getAlphaChunkCoords();
	}
	
	public Chunk loadChunk(ChunkCoord coord, WorldStats worldStats) {
		CompositeBlockFilter composite = new CompositeBlockFilter();
		composite.add(blockFilter);
		// Discovery evaluates the 3D subset against the original terrain and entities.
		if (!worldSubset.hasHeightBounds())
			composite.add(worldSubset.getBlockFilter(coord));
		
		return chunkLocator.loadChunk(coord, composite, worldStats, worldInfo);
	}

	public void setUseSubsetHeightBounds(boolean useSubsetHeightBounds) {
		if (this.useSubsetHeightBounds != useSubsetHeightBounds && worldSubset.hasHeightBounds())
			flushChunkCache();
		this.useSubsetHeightBounds = useSubsetHeightBounds;
	}

	@Override
	public int getBeaconLevels(RawChunk chunk, BeaconEntity beacon) {
		BeaconPosition key = new BeaconPosition(beacon.getX(), beacon.getY(), beacon.getZ());
		Integer cached = beaconLevels.get(key);
		if (cached != null)
			return cached;
		// Computed outside computeIfAbsent: it loads chunks and may build the block registry, which must not
		// run while the map holds a bin lock. Two threads may compute the same beacon; both get the same answer.
		int levels = computeBeaconLevels(chunk, beacon);
		Integer previous = beaconLevels.putIfAbsent(key, levels);
		return previous != null ? previous : levels;
	}

	private int computeBeaconLevels(RawChunk chunk, BeaconEntity beacon) {
		RawChunk original = worldSubset.hasHeightBounds() ? loadUnfilteredChunk(chunk.getChunkCoord()) : chunk;
		if (original == null)
			return 0;
		return BeaconActivation.resolve(original, beacon, this::loadUnfilteredChunk, (raw, x, y, z) -> {
			String name = raw.getBlockName(x, y, z);
			if ("minecraft:air".equals(name) || "minecraft:cave_air".equals(name) || "minecraft:void_air".equals(name)
					|| name == null && raw.getBlockId(x, y, z) == 0)
				return false;
			// Discovery precedes layer setup. Empty columns and inactive pyramids
			// need no registry; initialize it only for a potential obstruction.
			ensureBlockRegistry();
			if (name == null)
				return registry.find(raw.getBlockId(x, y, z), raw.getBlockData(x, y, z)).isSolid();
			BlockStateWrapper block = modelRegistry.getBlock(name);
			if (block == null)
				return false;
			if (block.isFullOpaqueBlock())
				return true;
			// Slabs and other blocks can have both partial and full-cube states.
			return block.getModels(block.getPropertiesWithDefaults(raw.getBlockState(x, y, z)),
					x, raw.getWorldY(y), z).stream().anyMatch(model -> model.getBlockModel() != null
					&& model.getBlockModel().isFullBlock() && model.getBlockModel().isSolid());
		});
	}

	private synchronized void ensureBlockRegistry() {
		if (registry == null)
			loadBlockRegistry(null, true);
	}

	private RawChunk loadUnfilteredChunk(ChunkCoord coord) {
		return unfilteredChunks.get(coord, key -> {
			Chunk chunk = chunkLocator.loadChunk(key, new NullBlockFilter(), null, worldInfo);
			return chunk != null ? chunk.getRawChunk() : null;
		});
	}
	
	public boolean contains(ChunkCoord coord)
	{
		return worldSubset.contains(coord);
	}

	public List<Player> getAllPlayers()
	{
		return Collections.unmodifiableList(players);
	}

	/** Gets the players for a particular dimension */
	public List<Player> getPlayers(DimensionInfo dimension)
	{
		List<Player> result = new ArrayList<>();
		for (Player p : players) {
			if (p.isInDimension(dimension))
				result.add(p);
		}
		return result;
	}
	
	/**
	 * Find the chunks a camera can see. Only the part of the frustum between the bottom and top of the world
	 * is searched, and regions with no region file are skipped without testing their chunks.
	 */
	public List<ChunkCoord> findVisible(Camera camera)
	{
		return VisibleChunkFinder.find(camera, Minecraft.getChunkHeight(), worldSubset::contains,
				chunkLocator::hasRegion, chunkLocator::exists);
	}
	
	public void draw(Camera camera, final boolean showSky, final boolean genAlphaMask)
	{
		draw(camera, findVisible(camera), showSky, genAlphaMask);
	}

	/**
	 * Draws the given chunks, which must be what {@link #findVisible} returns for this camera. Lets a caller that
	 * already found them, such as to prefetch their geometry, skip searching again.
	 */
	public void draw(Camera camera, List<ChunkCoord> visibleChunks, final boolean showSky, final boolean genAlphaMask)
	{
		// Sort back to front
		List<ChunkCoord> visible = BackToFrontSorter.sort(camera, visibleChunks);
		
		// Clear the alpha buffer
		if (genAlphaMask)
		{
			rasteriser.enableColourWriting(false, true);
			rasteriser.enableDepthTest(false);
			rasteriser.enableBlending(false);
			
			rasteriser.beginShape(PrimitiveType.QUADS);
			{
				if (genAlphaMask)
					rasteriser.colour(0, 0, 0, 0);
				else
					rasteriser.colour(0, 0, 0, 1);
				
				Vector3f[] quad = camera.getClearQuad();
				
				Vector3f offset = new Vector3f(camera.getForward());
				offset.mul(+0.20f); // Ugh. Arbitrary fudge factor because camera.getClearQuad doesn't seem to quite work for perspective camera
				for (Vector3f v : quad)
				{
					v.x += offset.x;
					v.y += offset.y;
					v.z += offset.z;
				}
				
				rasteriser.vertex(quad[0].x, quad[0].y, quad[0].z);
				rasteriser.vertex(quad[1].x, quad[1].y, quad[1].z);
				rasteriser.vertex(quad[2].x, quad[2].y, quad[2].z);
				rasteriser.vertex(quad[3].x, quad[3].y, quad[3].z);			
			}
			rasteriser.endShape();
			
			rasteriser.enableDepthTest(true);
			rasteriser.enableColourWriting(true, false);
		}
		
		// Skybox first
		if (showSky)
		{
			Geometry skybox = lightStyle == LightStyle.Night ? nightSkybox : daySkybox;
			
			Vector3f eye = camera.getRenderEyePosition();
			skybox.drawSolidSurfaces(eye.x, eye.y, eye.z);
			rasteriser.clearDepthBuffer();
		}
		
		// Now the chunks in batches
		for (int start = 0; start < visible.size(); start += BATCH_SIZE)
		{
			draw(camera, visible.subList(start, Math.min(start + BATCH_SIZE, visible.size())), genAlphaMask);
		}
	}
	
	/**
	 * Whether anything drawn since the last call included a chunk with blocks or entities missing, and starts
	 * over. An image drawn with one should be written but not cached, so that the next run draws it again.
	 */
	public boolean takeIncompleteDraw()
	{
		boolean incomplete = drewIncompleteChunk;
		drewIncompleteChunk = false;
		return incomplete;
	}

	private void draw(Camera camera, List<ChunkCoord> visible, final boolean genAlphaMask)
	{
		List<Chunk> visibleChunks = buildVisibleGeometry(visible);
		// Geometry is built by now, so any failure in these chunks has been recorded.
		if (!drewIncompleteChunk && geometryFailures.anyIncomplete(visible))
			drewIncompleteChunk = true;
		//System.out.println("Num visible chunks: " + visibleChunks.size());
		rasteriser.enableDepthTest(true);
		rasteriser.setBlendFunc(BlendFunc.REGULAR);
		
		
		drawGeometry(camera, visibleChunks);
		
		// Render the alpha mask
		if (genAlphaMask)
		{	
			rasteriser.enableBlending(true);
			rasteriser.enableDepthTest(true);
			
			rasteriser.enableColourWriting(false, true);
			
			// Write the new alpha values
			{
				rasteriser.setBlendFunc(BlendFunc.ADDITIVE);
				
				drawGeometry(camera, visibleChunks);
				
				rasteriser.setBlendFunc(BlendFunc.REGULAR);
			}
			
			rasteriser.enableColourWriting(true, false);
		}
                
		unloadEvictedChunks();
	}

	/**
	 * Unloads raw data and geometry from chunks that were evicted from the caches. Prefetched geometry may still
	 * be building and reading those chunks, so unloading waits for a moment when no build is running, unless
	 * too many evicted chunks have piled up.
	 */
	private void unloadEvictedChunks()
	{
		Runnable unload = () -> {
			rawLoadedChunks.unloadInvalidatedChunks();
			geometryLoadedChunks.unloadInvalidatedChunks();
		};
		if (geometryBuilder == null)
			unload.run();
		else if (!geometryBuilder.tryRunExclusive(unload)
				&& rawLoadedChunks.pendingUnloadCount() + geometryLoadedChunks.pendingUnloadCount() >= MAX_DEFERRED_UNLOADS)
			geometryBuilder.runExclusive(unload);
	}

	/** Runs the action once no geometry is building, dropping prefetches that have not started. */
	private void whileGeometryIdle(Runnable action)
	{
		if (geometryBuilder == null) {
			action.run();
		} else {
			geometryBuilder.cancelPrefetches();
			geometryBuilder.runExclusive(action);
		}
	}

	/**
	 * Starts building the geometry of chunks a later draw will need, as found by {@link #findVisible}. It is
	 * built only while no worker has geometry to build for a draw. Call it after the current draw: workers that
	 * have started a prefetch finish it before turning to geometry a draw is waiting for.
	 */
	public void prefetchGeometry(List<ChunkCoord> visible)
	{
		if (geometryBuilder == null)
			return;
		for (ChunkCoord coord : visible) {
			if (worldSubset.contains(coord) && geometryLoadedChunks.getIfPresent(coord) == null)
				geometryBuilder.prefetch(coord);
		}
	}

	/** Drops prefetched geometry that has not started building, such as after the last tile. */
	public void cancelGeometryPrefetch()
	{
		if (geometryBuilder != null)
			geometryBuilder.cancelPrefetches();
	}
	
	private List<Chunk> buildVisibleGeometry(List<ChunkCoord> visible) {
		List<ChunkCoord> coords = visible.stream().filter(worldSubset::contains).toList();
		Chunk[] chunks = new Chunk[coords.size()];
		List<CompletableFuture<Chunk>> pending = new ArrayList<>();
		int[] pendingIndex = new int[coords.size()];

		for (int i = 0; i < coords.size(); i++) {
			ChunkCoord coord = coords.get(i);
			chunks[i] = geometryLoadedChunks.getIfPresent(coord);
			if (chunks[i] == null) {
				if (geometryBuilder == null) {
					chunks[i] = geometryLoadedChunks.get(coord);
				} else {
					pendingIndex[pending.size()] = i;
					pending.add(geometryBuilder.build(coord));
				}
			}
		}

		// Keep the established draw order.
		if (!pending.isEmpty()) {
			CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new)).join();
			for (int p = 0; p < pending.size(); p++)
				chunks[pendingIndex[p]] = pending.get(p).join();
		}
		return Arrays.asList(chunks);
	}

	private void drawGeometry(Camera camera, List<Chunk> visible)
	{
		rasteriser.enableDepthWriting(true);
		
		// Solid pass
		
		rasteriser.enableBlending(false);
		rasteriser.enableAlphaTest(false);
		
		for (Chunk chunk : visible)
		{
			chunk.drawSolid(camera);
		}
		
		// Alpha test pass
		
		rasteriser.enableAlphaTest(true);
		rasteriser.setAlphaFunc(AlphaFunc.GREATER, 0.4f);
		rasteriser.enableBlending(false);
		
		for (Chunk chunk : visible)
		{	
			chunk.drawAlphaTestedSurfaces(camera);
		}
		
		// Transparency pass
		
		rasteriser.enableDepthWriting(false);
		rasteriser.enableBlending(true);
		rasteriser.enableAlphaTest(false);
		
		for (Chunk chunk : visible)
		{	
			chunk.drawTransparentSurfaces(camera, sortTranslucentFaces);
		}
		
		rasteriser.enableDepthWriting(true);
	}
	
	public static ChunkCoord getTileCoord(File datFile)
	{
		try {
			// "c.0.0.dat"
			String name = datFile.getName();
			
			final int datPos = name.indexOf(".dat");
			if (datPos != -1)
			{
				name = name.substring(0, datPos);
				final int dotPos = name.indexOf('.');
				if (dotPos != -1 && dotPos < name.length()-1)
				{
					name = name.substring(dotPos+1);
					
					long first = Util.fromBase36( name.substring(0, name.indexOf('.')));
					long second = Util.fromBase36( name.substring(name.indexOf('.')+1));
					
					return new ChunkCoord(first, second);
				}
			}
		} catch (Exception e) {
			log.warn("Couldn't get tile coord from {}. File will be ignored", datFile.getAbsolutePath(), e);
		}
		
		return null;
	}
	
	
	private Location resolve(ChunkCoord chunkCoord, int x, int y, int z)
	{
		long chunkX = chunkCoord.x;
		long chunkZ = chunkCoord.z;
		
		while (x < 0)
		{
			x += RawChunk.WIDTH;
			chunkX--;
		}
		while (x >= RawChunk.WIDTH)
		{
			x -= RawChunk.WIDTH;
			chunkX++;
		}
		
		while (z < 0)
		{
			z += RawChunk.DEPTH;
			chunkZ--;
		}
		while (z >= RawChunk.DEPTH)
		{
			z -= RawChunk.DEPTH;
			chunkZ++;
		}
		
		return new Location(new ChunkCoord(chunkX, chunkZ), x, y, z);
	}
	
	public Vector3l getSpawnPosition()
	{
		return levelDat.getSpawnPosition();
	}
	
	public Dimension getSpawnDimension()
	{
		return levelDat.getSpawnDimension();
	}

	@Override
	public int getBlockId(ChunkCoord chunkCoord, int x, int y, int z)
	{
		if (y < 0 || y >= Minecraft.getChunkHeight())
			return defaultBlockId;
		
		Location loc = resolve(chunkCoord, x, y, z);
		Chunk c = rawLoadedChunks.get(loc.coord);
		if (c == null)
		{
			return defaultBlockId;
		}
		else
			return c.getBlockId(loc.x, loc.y, loc.z, defaultBlockId);
	}

	@Override
	public int getBlockData(ChunkCoord chunkCoord, int x, int y, int z) {
		if (y < 0 || y >= Minecraft.getChunkHeight())
			return 0;
		Location loc = resolve(chunkCoord, x, y, z);
		Chunk chunk = rawLoadedChunks.get(loc.coord);
		return chunk == null ? 0 : chunk.getRawChunk().getBlockData(loc.x, loc.y, loc.z);
	}

	@Override
	public BlockType getBlockType(ChunkCoord chunkCoord, int x, int y, int z)
	{
		if (y < 0 || y >= Minecraft.getChunkHeight())
			return registry.find(defaultBlockId, 0);
		
		Location loc = resolve(chunkCoord, x, y, z);
		Chunk c = rawLoadedChunks.get(loc.coord);
		if (c == null)
		{
			return registry.find(defaultBlockId, 0);
		}
		else
		{
			final String name = c.getRawChunk().getBlockName(loc.x, loc.y, loc.z);

			if (name != null)
				return registry.find(name);

			final int id = c.getBlockId(loc.x, loc.y, loc.z, defaultBlockId);
			final int data = c.getRawChunk().getBlockData(loc.x, loc.y, loc.z);
			return registry.find(id, data);
		}
	}

	@Override
	public BlockType getBlockType(RawChunk rawChunk, int x, int y, int z)
	{
		if (x < 0 || x >= RawChunk.WIDTH || z < 0 || z >= RawChunk.DEPTH)
			return getBlockType(rawChunk.getChunkCoord(), x, y, z);

		if (y < 0 || y >= Minecraft.getChunkHeight())
			return registry.find(defaultBlockId, 0);

		final String name = rawChunk.getBlockName(x, y, z);
		if (name != null)
			return registry.find(name);

		final int id = rawChunk.getBlockId(x, y, z);
		final int data = rawChunk.getBlockData(x, y, z);
		return registry.find(id, data);
	}

	@Override
	public BlockOcclusion getBlockOcclusion(RawChunk rawChunk, int x, int y, int z) {
		if (y < 0 || y >= Minecraft.getChunkHeight())
			return defaultBlockOcclusion();

		if (x < 0 || x >= RawChunk.WIDTH || z < 0 || z >= RawChunk.DEPTH) {
			Location location = resolve(rawChunk.getChunkCoord(), x, y, z);
			Chunk neighbor = rawLoadedChunks.get(location.coord);
			if (neighbor == null)
				return defaultBlockOcclusion();
			rawChunk = neighbor.getRawChunk();
			x = location.x;
			z = location.z;
		}

		return resolveBlockOcclusion(rawChunk, x, y, z, registry, modelRegistry);
	}

	static BlockOcclusion resolveBlockOcclusion(RawChunk rawChunk, int x, int y, int z,
			BlockTypeRegistry registry, BlockRegistry modelRegistry) {
		RawChunk.BlockName block = rawChunk.getNamedBlock(x, y, z);
		if (block == null)
			return registry.find(rawChunk.getBlockId(x, y, z), rawChunk.getBlockData(x, y, z)).getOcclusion();

		BlockType type = registry.find(block.getName());
		if (!(type instanceof Air))
			return type.getOcclusion();

		BlockStateWrapper model = block.resolve(modelRegistry).wrapper();
		return model == null ? type.getOcclusion() : model.getOcclusion();
	}

	private BlockOcclusion defaultBlockOcclusion() {
		BlockStateWrapper model = modelRegistry.getBlock(defaultBlockName);
		return model != null && model.isFullOpaqueBlock() ? model.getOcclusion() : registry.find(defaultBlockId, 0).getOcclusion();
	}

	@Override
	public BlockStateWrapper getBlock(ChunkCoord chunkCoord, int x, int y, int z)
	{
		if (y < 0 || y >= Minecraft.getChunkHeight())
			return modelRegistry.getBlock(defaultBlockName);

		Location location = resolve(chunkCoord, x, y, z);
		Chunk c = rawLoadedChunks.get(location.coord);
		if (c == null)
			return modelRegistry.getBlock(defaultBlockName);
		return resolveBlockModel(c.getRawChunk().getNamedBlock(location.x, location.y, location.z), location);
	}

	@Override
	public BlockWithProperties getBlockWithProperties(ChunkCoord chunkCoord, int x, int y, int z) {
		if (y < 0 || y >= Minecraft.getChunkHeight())
			return new BlockWithProperties(null, modelRegistry.getBlock(defaultBlockName), null);

		Location location = resolve(chunkCoord, x, y, z);
		Chunk chunk = rawLoadedChunks.get(location.coord);
		if (chunk == null)
			return new BlockWithProperties(null, modelRegistry.getBlock(defaultBlockName), null);

		RawChunk raw = chunk.getRawChunk();
		RawChunk.BlockName namedBlock = raw.getNamedBlock(location.x, location.y, location.z);
		return new BlockWithProperties(namedBlock, resolveBlockModel(namedBlock, location),
				raw.getBlockState(location.x, location.y, location.z));
	}

	private BlockStateWrapper resolveBlockModel(RawChunk.BlockName namedBlock, Location location) {
		if (namedBlock != null) {
			BlockStateWrapper block = namedBlock.resolve(modelRegistry).wrapper();
			if (block != null)
				return block;
			warnUnknownBlock(namedBlock.getName(), location);
		}
		return modelRegistry.getBlock(defaultBlockName);
	}

	@Override
	public BlockStateWrapper getBlock(RawChunk rawChunk, int x, int y, int z)
	{
		if (x < 0 || x >= RawChunk.WIDTH || z < 0 || z >= RawChunk.DEPTH
				|| y < 0 || y >= Minecraft.getChunkHeight())
			return getBlock(rawChunk.getChunkCoord(), x, y, z);

		RawChunk.BlockName namedBlock = rawChunk.getNamedBlock(x, y, z);
		if (namedBlock == null)
			return modelRegistry.getBlock(defaultBlockName);

		BlockStateWrapper block = namedBlock.resolve(modelRegistry).wrapper();
		if (block != null)
			return block;

		warnUnknownBlock(namedBlock.getName(), new Location(rawChunk.getChunkCoord(), x, y, z));
		return modelRegistry.getBlock(defaultBlockName);
	}

	@Override
	public boolean recordsGeometryFailures() {
		return true;
	}

	@Override
	public void entityGeometryFailed(String entityName, RawChunk rawChunk, int x, int y, int z, RuntimeException e) {
		geometryFailures.entityFailed(entityName, rawChunk, x, y, z, e);
	}

	private void warnUnknownBlock(String name, Location location) {
		if (unknownBlocks.add(name))
			log.warn("Unable to find {} block in registry. First seen at {}, Region file: {}", name, location,
					RegionCoord.getFilenameFromChunkCoord(location.getCoord()));
	}

	@Override
	public BlockProperties getBlockState(ChunkCoord chunkCoord, int x, int y, int z)
	{
		if (y < 0 || y >= Minecraft.getChunkHeight())
			return null;

		Location loc = resolve(chunkCoord, x, y, z);
		Chunk c = rawLoadedChunks.get(loc.coord);
		if (c == null)
		{
			return null;
		}
		else
		{
			return c.getRawChunk().getBlockState(loc.x, loc.y, loc.z);
		}
	}

	@Override
	public Biome getBiome(ChunkCoord chunkCoord, int x, int y, int z)
	{
		if (y < 0 || y >= Minecraft.getChunkHeight())
			return Biomes.THE_VOID;

		Location loc = resolve(chunkCoord, x, y, z);
		Chunk c = rawLoadedChunks.get(loc.coord);
		if (c == null)
		{
			return Biomes.THE_VOID;
		}
		else
			return getBiome(c.getRawChunk(), loc.x, loc.y, loc.z);
	}

	private Biome getBiome(RawChunk rawChunk, int x, int y, int z) {
		return biomeSampler.getBiome(rawChunk, x, y, z, coord -> {
			Chunk neighbor = rawLoadedChunks.get(coord);
			return neighbor != null ? neighbor.getRawChunk() : null;
		});
	}

	@Override
	public float getLight(ChunkCoord chunkCoord, final int x, final int y, final int z, LightFace face)
	{
		// Most callers sample the current block or a nearby block in the same chunk.
		// Avoid allocating/resolving a Location in that common case; only resolve
		// coordinates that actually cross a chunk boundary.
		if (x >= 0 && x < RawChunk.WIDTH && z >= 0 && z < RawChunk.DEPTH)
		{
			Chunk c = rawLoadedChunks.get(chunkCoord);
			RawChunk raw = c != null ? c.getRawChunk() : null;
			return Chunk.getLight(lightStyle, face, raw, x, y, z, overworldLightmap, getNetherNightLightmap());
		}

		Location loc = resolve(chunkCoord, x, y, z);
		Chunk c = rawLoadedChunks.get(loc.coord);
		RawChunk raw = c != null ? c.getRawChunk() : null;
		
		return Chunk.getLight(lightStyle, face, raw, loc.x, loc.y, loc.z, overworldLightmap, getNetherNightLightmap());
	}

	@Override
	public LightSample getLightSample(RawChunk rawChunk, int x, int y, int z, LightFace face, float nightLightAdjustment)
	{
		if (x >= 0 && x < RawChunk.WIDTH && z >= 0 && z < RawChunk.DEPTH)
			return Chunk.getLightSample(lightStyle, face, rawChunk, x, y, z, overworldLightmap, getNetherNightLightmap());

		Location loc = resolve(rawChunk.getChunkCoord(), x, y, z);
		Chunk c = rawLoadedChunks.get(loc.coord);
		RawChunk raw = c != null ? c.getRawChunk() : null;
		return Chunk.getLightSample(lightStyle, face, raw, loc.x, loc.y, loc.z, overworldLightmap, getNetherNightLightmap());
	}

	@Override
	public float getLight(RawChunk rawChunk, final int x, final int y, final int z, LightFace face)
	{
		return getLight(rawChunk, x, y, z, face, getNightLightAdjustment());
	}

	@Override
	public float getLight(RawChunk rawChunk, final int x, final int y, final int z, LightFace face, float nightLightAdjustment)
	{
		if (x >= 0 && x < RawChunk.WIDTH && z >= 0 && z < RawChunk.DEPTH)
			return Chunk.getLight(lightStyle, face, rawChunk, x, y, z, overworldLightmap, getNetherNightLightmap());

		Location loc = resolve(rawChunk.getChunkCoord(), x, y, z);
		Chunk c = rawLoadedChunks.get(loc.coord);
		RawChunk raw = c != null ? c.getRawChunk() : null;
		return Chunk.getLight(lightStyle, face, raw, loc.x, loc.y, loc.z, overworldLightmap, getNetherNightLightmap());
	}

	/*
	private float getSkyLight(ChunkCoord chunkCoord, final int x, final int y, final int z)
	{
		if (y < 0)
			return 0;
		if (y >= RawChunk.HEIGHT)
			return 1.0f;

		Location loc = resolve(chunkCoord, x, y, z);
		Chunk c = chunks.get(loc.coord);
		if (c == null)
			return 1.0f;
		else
			return c.getSkyLight(loc.x, loc.y, loc.z) / (float)RawChunk.MAX_LIGHT;
	}
	
	private float getBlockLight(ChunkCoord chunkCoord, final int x, final int y, final int z)
	{
		if (y < 0)
			return 0;
		if (y >= RawChunk.HEIGHT)
			return 1.0f;

		Location loc = resolve(chunkCoord, x, y, z);
		Chunk c = chunks.get(loc.coord);
		if (c == null)
			return 1.0f;
		else
			return c.getBlockLight(loc.x, loc.y, loc.z) / (float)RawChunk.MAX_LIGHT;
	}
	*/
	
	public void flushChunkCache()
	{
		if (rawLoadedChunks != null)
		{
			whileGeometryIdle(() -> {
				// Flush geometry
				geometryLoadedChunks.unloadAll();

				// Flush raw loaded chunks
				rawLoadedChunks.unloadAll();
			});
		}
	}
	
	public void flushGeometryCache()
	{
		if (geometryLoadedChunks != null)
		{
			whileGeometryIdle(geometryLoadedChunks::unloadAll);
		}
	}
	
	/** Logs how much of the geometry cache budget and of the vertex memory on the GPU is in use. */
	public void logGeometryCacheUsage()
	{
		if (geometryLoadedChunks == null || !log.isDebugEnabled())
			return;
		final long mb = GeometryCache.MB;
		long meshes = rasteriser.getLiveVertexBufferCount();
		long used = rasteriser.getVertexMemoryUsedBytes();
		long reserved = rasteriser.getVertexMemoryReservedBytes();
		long failed = rasteriser.getVertexMemoryFailedAllocations();
		long available = rasteriser.getAvailableVideoMemoryBytes();
		long evictions = rasteriser.getVideoMemoryEvictionCount();
		log.debug("Geometry cache: {} chunks, ~{} MB of {} MB budget; vertex memory: {} meshes using {} of {} MB reserved, {} drawn from system memory; video memory free: {}, driver evictions: {}",
				geometryLoadedChunks.size(),
				geometryLoadedChunks.getEstimatedGpuBytes() / mb,
				geometryLoadedChunks.getBudgetBytes() / mb,
				meshes < 0 ? "unknown" : meshes,
				used < 0 ? "unknown" : used / mb,
				reserved < 0 ? "unknown" : reserved / mb,
				failed < 0 ? "unknown" : failed,
				available < 0 ? "unknown" : available / mb + " MB",
				evictions < 0 ? "unknown" : evictions);
	}

	public void dumpMemStats()
	{
		System.out.println("---------------");
		System.out.println("World Mem Stats");
		System.out.println("---------------");
		
	//	System.out.println("Total chunks: "+chunks.size());
		System.out.println("Loaded raw chunks: "+rawLoadedChunks.size());
		System.out.println("Loaded geometry chunks: "+geometryLoadedChunks.size());
		
		long rawMemTotal = rawLoadedChunks.getRawMemorySize();
		rawMemTotal = rawMemTotal / 1024 / 1024; // bytes to megabytes
		System.out.println("Estimated raw memory: "+rawMemTotal+" Mb");
		
		long geometryMemTotal = geometryLoadedChunks.getGeometryMemorySize();
		geometryMemTotal = geometryMemTotal / 1024 /  1024; // bytes to megabytes
		System.out.println("Estimated geometry memory: "+geometryMemTotal+" Mb");
		
		System.out.println();
		
		Runtime runtime = Runtime.getRuntime();

		
		final long maxMemory = runtime.maxMemory();
		final long allocatedMemory = runtime.totalMemory();
		final long freeMemory = runtime.freeMemory();
    
		NumberFormat format = NumberFormat.getInstance();
		System.out.println("Max memory: "+format.format(maxMemory/1024.0f)+"Mb");
		System.out.println("Allocated memory: "+format.format(allocatedMemory/1024.0f)+"Mb");
		System.out.println("Free memory: "+format.format(freeMemory/1024.0f)+"Mb");
		
		/*
		System.out.println("Geometry stats:");
		for (Chunk c : geometryLoadedChunks.values())
		{
			c.printGeometryStats();
		}
		*/
	}
	
	static final class BackToFrontSorter
	{
		private static final float SCALE = 1000000000;

		private record Entry(ChunkCoord coord, float distance) {}

		private BackToFrontSorter() {}

		/**
		 * Sorts farthest first. Each distance is computed once rather than in every comparison.
		 */
		static List<ChunkCoord> sort(Camera camera, List<ChunkCoord> chunks)
		{
			List<Entry> entries = new ArrayList<>(chunks.size());
			for (ChunkCoord coord : chunks)
				entries.add(new Entry(coord, Math.abs(getDistance(camera, coord))));
			entries.sort((lhs, rhs) -> Math.round(rhs.distance * SCALE - lhs.distance * SCALE));
			
			List<ChunkCoord> result = new ArrayList<>(entries.size());
			for (Entry entry : entries)
				result.add(entry.coord);
			return result;
		}

		private static float getDistance(Camera camera, ChunkCoord coord)
		{
			final float worldX = coord.x * RawChunk.WIDTH + (RawChunk.WIDTH / 2.0f);
			final float worldY = Minecraft.getChunkHeight() / 2.0f;
			final float worldZ = coord.z * RawChunk.DEPTH + (RawChunk.DEPTH / 2.0f);
			return Chunk.getDistance(camera, worldX, worldY, worldZ);
		}
	}

	@Value
	private static class Location
	{
		public ChunkCoord coord;
		public int x, y, z;
		
		public Location(ChunkCoord coord, final int x, final int y, final int z)
		{
			this.coord = coord;
			
			this.x = x;
			this.y = y;
			this.z =z;
		}
	}
	
	
	public static List<Player> loadPlayers(File worldDir, PlayerSkinCache playerSkinCache, Player singlePlayer) {
		File playersDir = Minecraft.findPlayersDir(worldDir.toPath());
		
		log.info("Loading players from {}", playersDir.getAbsolutePath());
		
		List<Player> players = new ArrayList<>();
		File[] playerFiles = playersDir.listFiles();
		ExecutorService executor = Executors.newCachedThreadPool();
		if (playerFiles != null) {
			for (File playerFile : playerFiles) {
				if (playerFile.getName().endsWith(".dat")) {
					try {
						Player player = new Player(playerFile.toPath());
						submitPlayerTask(player, playerSkinCache, executor);
						players.add(player);
					} catch (Exception e) {
						log.warn("Couldn't load player info from {}", playerFile.getName());
					}
				}
			}
		}
		if (players.isEmpty() && singlePlayer != null) {
			submitPlayerTask(singlePlayer, playerSkinCache, executor);
			players.add(singlePlayer);
		}
		
		try {
			executor.shutdown();
			executor.awaitTermination(1, TimeUnit.HOURS);
		} catch (InterruptedException e) {
			log.error("Exception: ", e);
		}
		
		log.debug("\tloaded {} players", players.size());
		
		return players;
	}
	
	private static void submitPlayerTask(Player player, PlayerSkinCache playerSkinCache, ExecutorService executor) {
		if (player.getUuid() == null || player.getUuid().isBlank()) {
			log.warn("Player identity is missing from the save. Set singlePlayerName in <config> to use your Minecraft username and skin. Using the label 'Player'.");
			return;
		}
		CacheEntry ce = playerSkinCache.getCacheEntry(player.getUuid());
		if (ce != null) {
			player.setName(ce.playerName);
			player.setSkinURL(ce.skinURL);
			player.setProfileResolved(true);
			final long age = System.currentTimeMillis() - ce.fetchedTime;
			if (age < PlayerSkinCache.MAX_AGE_BEFORE_REFRESH) return;
		}
		executor.submit(() -> playerSkinCache.refreshProfile(player));
	}
	
	public BlockTypeRegistry getBlockTypeRegistry()
	{
		return registry;
	}
	
	public SignEntity[] getLoadedSigns()
	{
		Map<String, SignEntity> result = new HashMap<>();
		
		for (Chunk c : rawLoadedChunks.values())
		{
			result.putAll( c.getSigns() );
		}
		
		return result.values().toArray(new SignEntity[0]);
	}

	@Override
	public Colour4f getGrassColor(ChunkCoord chunkCoord, int x, int y, int z) {
		return getPlantTintColor(chunkCoord, x, y, z, false, false);
	}

	@Override
	public Colour4f getFoliageColor(ChunkCoord chunkCoord, int x, int y, int z) {
		return getPlantTintColor(chunkCoord, x, y, z, true, false);
	}

	@Override
	public Colour4f getDryFoliageColor(ChunkCoord chunkCoord, int x, int y, int z) {
		return getPlantTintColor(chunkCoord, x, y, z, false, true);
	}

	public Colour4f getPlantTintColor(ChunkCoord chunkCoord, int x, int y, int z, boolean isFoliage, boolean isDryFoliage) {
		final int version = textureVersion.getNumVersion();
		final int elevation = Math.max(y - 64, 0);
		if (!useBiomeColours)
			return version >= VERSION_15.getNumVersion()
					? getTintColor(Biomes.PLAINS, isFoliage, isDryFoliage) : getTintColorOld(1, isFoliage);
		BiomeColorBlender.ColorResolver resolver = (sampleX, sampleZ) -> {
			Location location = resolve(chunkCoord, sampleX, y, sampleZ);
			Chunk chunk = rawLoadedChunks.get(location.coord);
			BiomeData.ColourCoord extracted = chunk != null ? chunk.getBiomeColourCoord(location.x, location.z) : null;
			if (extracted != null) {
				Colour4f color = getTintColorFromBiomeTextures(extracted.getX(), extracted.getY(), isFoliage);
				return minecraft10SwampColors && chunk.isExtractedSwamp(location.x, location.z)
						? Minecraft10SwampColors.plant(color) : color;
			}
			Biome biome = getBiome(chunkCoord, sampleX, y, sampleZ);
			if (minecraft10SwampColors && Minecraft10SwampColors.applies(biome))
				return Minecraft10SwampColors.plant(getTintColorOld(biome.getNumericId(), isFoliage));
			// Preserve the tint calculation appropriate to the selected texture version.
			if (version < VERSIONS_6_TO_8.getNumVersion())
				return getTintColorOld(biome.getNumericId(), isFoliage);
			if (!isFoliage && !isDryFoliage && SwampGrassColor.applies(biome))
				return SwampGrassColor.getColor(chunkCoord, sampleX, sampleZ);
			if (version < VERSION_15.getNumVersion())
				return getTintColor(biome, elevation, isFoliage);
			return getTintColor(biome, isFoliage, isDryFoliage);
		};
		// Neighbouring blocks and faces share most samples; compute each one once per chunk.
		return BiomeColorBlender.blend(x, z, biomeBlendRadius,
				tintSamples.get().wrap(chunkCoord, y, TintSampleCache.plantKind(isFoliage, isDryFoliage), resolver));
	}

	/** Get tint color for Minecraft 1.6 and earlier */
	private Colour4f getTintColorOld(final int id, boolean isFoliage) {
		Point colorCoords = BiomeIds.getColourCoord(id);
		return getTintColorFromBiomeTextures(colorCoords.x, colorCoords.y, isFoliage);
	}

	/** Get tint color for Minecraft 1.7.2 - 1.14.4 */
	private Colour4f getTintColor(Biome biome, int elevation, boolean isFoliage)
	{
		if (biome == BiomesOld.SWAMP || biome == BiomesOld.SWAMP_HILLS) {
			return new Colour4f(106, 112, 57);
		} else if (biome == BiomesOld.BADLANDS || biome == BiomesOld.ERODED_BADLANDS || biome == BiomesOld.BADLANDS_PLATEAU
				|| biome == BiomesOld.WOODED_BADLANDS_PLATEAU || biome == BiomesOld.MODIFIED_BADLANDS_PLATEAU
				|| biome == BiomesOld.MODIFIED_WOODED_BADLANDS_PLATEAU) {
			if (isFoliage) {
				return new Colour4f(158, 129, 77);
			} else {
				return new Colour4f(144, 129, 77);
			}
		}

		float adjTemp = BiomeUtils.clamp(biome.getTemperature() - elevation * 0.00166667f);
		float adjRainfall = BiomeUtils.clamp(biome.getRainfall()) * adjTemp;

		if(!isFoliage && (biome == BiomesOld.DARK_FOREST || biome == BiomesOld.DARK_FOREST_HILLS)) {
			Colour4f origColor = getTintColorFromBiomeTextures(BiomeUtils.normalize(adjTemp), BiomeUtils.normalize(adjRainfall), false);
			return new Colour4f((255 << 24) | ((origColor.toRgb() & 16711422) + 2634762 >> 1) & 0x00ffffff);
		} else {
			return getTintColorFromBiomeTextures(BiomeUtils.normalize(adjTemp), BiomeUtils.normalize(adjRainfall), isFoliage);
		}
	}

	/** Get tint color for Minecraft 1.15 and later */
	private Colour4f getTintColor(Biome biome, boolean isFoliage, boolean isDryFoliage) {
		if (isFoliage) {
			return texturePack.getFoliageColor(biome);
		} else if (isDryFoliage) {
			return texturePack.getDryFoliageColor(biome);
		} else {
			return texturePack.getGrassColor(biome);
		}
	}

	private Colour4f getTintColorFromBiomeTextures(int x, int y, boolean isFoliage) {
		Color awtColour;
		if (isFoliage) {
			awtColour = texturePack.getFoliageColour(x, y);
		} else {
			awtColour = texturePack.getGrassColour(x, y);
		}
		return new Colour4f(awtColour);
	}

	@Override
	public Colour4f getWaterColor(RawChunk rawChunk, int x, int y, int z) {
		if (!useBiomeColours)
			return textureVersion.getNumVersion() < VERSION_13.getNumVersion() ? new Colour4f() : new Colour4f(ColorsWater.DEFAULT.getWaterColor());
		ChunkCoord chunkCoord = rawChunk.getChunkCoord();
		BiomeColorBlender.ColorResolver resolver = (sampleX, sampleZ) -> {
			Biome biome = sampleX >= 0 && sampleX < RawChunk.WIDTH && sampleZ >= 0 && sampleZ < RawChunk.DEPTH
					? getBiome(rawChunk, sampleX, y, sampleZ)
					: getBiome(chunkCoord, sampleX, y, sampleZ);
			if (textureVersion.getNumVersion() < VERSION_13.getNumVersion()) {
				Location loc = resolve(chunkCoord, sampleX, y, sampleZ);
				Chunk chunk = rawLoadedChunks.get(loc.coord);
				boolean swamp = chunk != null && chunk.getBiomeColourCoord(loc.x, loc.z) != null
						? chunk.isExtractedSwamp(loc.x, loc.z) : Minecraft10SwampColors.applies(biome);
				return swamp ? new Colour4f(new Color(swampWaterTint.getRgb())) : new Colour4f();
			}
			return biome.getWaterColor();
		};
		return BiomeColorBlender.blend(x, z, biomeBlendRadius, tintSamples.get().wrap(chunkCoord, y, TintSampleCache.WATER, resolver));
	}
}
