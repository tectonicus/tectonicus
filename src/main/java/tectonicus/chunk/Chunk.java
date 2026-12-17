/*
 * Copyright (c) 2026 Tectonicus contributors.  All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution.  The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 *
 */

package tectonicus.chunk;

import org.joml.Vector3f;
import tectonicus.BlockMask;
import tectonicus.BlockMaskFactory;
import tectonicus.BlockType;
import tectonicus.BlockTypeRegistry;
import tectonicus.Minecraft;
import tectonicus.WorldStats;
import tectonicus.blockTypes.Air;
import tectonicus.blockTypes.FlameParticles;
import tectonicus.blockTypes.Water;
import tectonicus.blockregistry.BlockRegistry;
import tectonicus.blockregistry.BlockState;
import tectonicus.blockregistry.BlockStateModel;
import tectonicus.blockregistry.BlockStateWrapper;
import tectonicus.cache.BiomeCache;
import tectonicus.cache.BiomeData;
import tectonicus.configuration.LightFace;
import tectonicus.configuration.LightStyle;
import tectonicus.configuration.filter.SignFilterType;
import tectonicus.rasteriser.Rasteriser;
import tectonicus.raw.Biome;
import tectonicus.raw.BlockProperties;
import tectonicus.raw.RawChunk;
import tectonicus.raw.SignEntity;
import tectonicus.renderer.Camera;
import tectonicus.renderer.Geometry;
import tectonicus.renderer.OrthoCamera;
import tectonicus.renderer.SignTextRenderer;
import tectonicus.texture.TexturePack;
import tectonicus.util.BoundingBox;
import tectonicus.util.Util;
import tectonicus.world.World;
import tectonicus.world.WorldInfo;
import tectonicus.world.filter.BlockFilter;

import java.io.IOException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;

public class Chunk
{
	private static final float NETHER_BLOCK_LIGHT_SCALE = 1.4f;
	private final ChunkCoord coord;
	
	private final BiomeCache biomeCache;
	
	private final BoundingBox bounds;
	
	private RawChunk rawChunk;
	private BiomeData biomeData;
	private volatile boolean biomeDataLoaded;
	
	private Geometry geometry;
	
	private byte[] hash;
	
	public Chunk(ChunkCoord coord, BiomeCache biomeCache)
	{
		this.coord = new ChunkCoord(coord);
		this.biomeCache = biomeCache;
		
		Vector3f origin = new Vector3f(coord.x * RawChunk.WIDTH, 0, coord.z * RawChunk.DEPTH);
		this.bounds = new BoundingBox(origin, RawChunk.WIDTH, Minecraft.getChunkHeight(), RawChunk.DEPTH);
	}
	
	public ChunkCoord getCoord() { return coord; }
	
	public void calculateHash(MessageDigest hashAlgorithm, IntFunction<byte[]> mapContentHash)
	{
		if (rawChunk != null && hash == null)
		{
			hash = rawChunk.calculateHash(hashAlgorithm, mapContentHash);
		}
	}
	
	public byte[] getHash() { return hash; }
	
	public RawChunk getRawChunk()
	{
		return rawChunk;
	}
	
	public void loadRaw(ChunkData chunkData, BlockFilter filter, WorldStats worldStats, WorldInfo worldInfo) throws IOException {
		if (rawChunk == null)
		{
			rawChunk = new RawChunk(chunkData, worldStats, worldInfo);
			filter.filter(rawChunk);
		}
	}

	public void loadRaw(ChunkData chunkData, ChunkData entityChunkData, BlockFilter filter, WorldStats worldStats, WorldInfo worldInfo) throws IOException {
		if (rawChunk == null)
		{
			rawChunk = new RawChunk(chunkData, entityChunkData, worldStats, worldInfo);
			filter.filter(rawChunk);
		}
	}

	public boolean isExtractedSwamp(int x, int z) {
		getBiomeColourCoord(x, z);
		return biomeData != null && biomeData.isSwamp(x, z);
	}

	public BiomeData.ColourCoord getBiomeColourCoord(int x, int z) {
		if (rawChunk == null)
			return null;
		if (!biomeDataLoaded)
			loadBiomeData();
		return biomeData != null ? biomeData.getColourCoord(x, z) : null;
	}

	private synchronized void loadBiomeData() {
		if (!biomeDataLoaded) {
			if (!rawChunk.hasBiomeData())
				biomeData = biomeCache.loadBiomeData(coord);
			biomeDataLoaded = true;
		}
	}
	
	public boolean createGeometry(Rasteriser rasteriser, World world, BlockTypeRegistry registry, BlockRegistry modelRegistry, BlockMaskFactory maskFactory, TexturePack texturePack)
	{
		if (rawChunk == null)
			return false;
		if (geometry != null)
			return false;
		if (!rawChunk.isFullChunk())
			return false;
		
		rawChunk.getSkulls().values().forEach(skull -> world.getPlayerSkinCache().prefetchHeadSkin(skull.getSkinURL()));
		BlockMask mask = maskFactory.createMask(coord, rawChunk);
		
		geometry = new Geometry(rasteriser);
		int failures = 0;
		
		for (int y=0; y<Minecraft.getChunkHeight(); y++)
		{
			for (int x=0; x<RawChunk.WIDTH; x++)
			{
				for (int z=0; z<RawChunk.DEPTH; z++)
				{
					if (mask.isVisible(x, y, z))
					{
						try
						{
							addBlockGeometry(x, y, z, world, registry, modelRegistry);
						}
						catch (RuntimeException e)
						{
							// Leave just this block out rather than the whole chunk, or the render.
							world.getGeometryFailures().blockFailed(describeBlock(x, y, z), rawChunk, x, y, z, e);
							failures = afterFailure(geometry, failures, e);
						}
					}
				}
			}
		}

		if (world.getSignFilter().getType() != SignFilterType.OBEY) {
			for (SignEntity sign : rawChunk.getSigns().values()) {
				int x = sign.getLocalX(), y = sign.getLocalY(), z = sign.getLocalZ();
				String block = rawChunk.getBlockName(x, y, z);
				if (block != null && block.equals(sign.getBlockName()) && mask.isVisible(x, y, z)
						&& registry.find(block) instanceof Air && modelRegistry.getBlock(block) != null) {
					try {
						SignTextRenderer.addModelText(sign, rawChunk.getBlockState(x, y, z), world, rawChunk, geometry);
					} catch (RuntimeException e) {
						world.getGeometryFailures().entityFailed("sign text on " + block, rawChunk, x, y, z, e);
						failures = afterFailure(geometry, failures, e);
					}
				}
			}
		}

		// Paintings, item frames, armor stands and cushions. Each type skips its own failed entities; this
		// catches a failure outside any single one, which leaves out only that type's entities in this chunk.
		for (int entityTypeId = -1; entityTypeId >= -4; entityTypeId--)
		{
			BlockType type = registry.find(entityTypeId, 0);
			if (type == null)
				continue;
			try
			{
				type.addEdgeGeometry(0, 0, 0, world, registry, rawChunk, geometry);
			}
			catch (RuntimeException e)
			{
				world.getGeometryFailures().entitiesFailed(type.getName(), coord, e);
				failures = afterFailure(geometry, failures, e);
			}
		}
		
		/*
		for (int y=0; y<RawChunk.HEIGHT; y++)
		{
			for (int x=0; x<RawChunk.WIDTH; x++)
			{
				for (int z=0; z<RawChunk.DEPTH; z++)
				{
					if (x == 0 || y == 0 || z == 0 || x == RawChunk.WIDTH-1 || y == RawChunk.HEIGHT-1 || z == RawChunk.DEPTH-1)
					{
						if (mask.isVisible(x, y, z))
						{
							final int blockId = rawChunk.getBlockId(x, y, z);
							
							BlockType type = registry.find(blockId);
							if (type != null)
							{
								type.addEdgeGeometry(x, y, z, world, registry, rawChunk, geometry);
							}
						}
					}
				}
			}
		}
		*/
		/*
		// North and south edges
		for (int y=0; y<RawChunk.HEIGHT; y++)
		{
			for (int x=0; x<RawChunk.WIDTH; x++)
			{
				addEdgeGeometry(x, y, 0, mask, world, registry);
				addEdgeGeometry(x, y, RawChunk.DEPTH-1, mask, world, registry);
			}
		}
		
		// East and west edges
		for (int y=0; y<RawChunk.HEIGHT; y++)
		{
			for (int z=1; z<RawChunk.DEPTH-1; z++)
			{
				addEdgeGeometry(0, y, z, mask, world, registry);
				addEdgeGeometry(RawChunk.WIDTH-1, y, z, mask, world, registry);
			}
		}
		
		// Top and bottom
		for (int x=1; x<RawChunk.WIDTH-1; x++)
		{
			for (int z=1; z<RawChunk.DEPTH-1; z++)
			{
				addEdgeGeometry(x, 0, z, mask, world, registry);
				addEdgeGeometry(x, RawChunk.HEIGHT-1, z, mask, world, registry);
			}
		}
		*/
		
		geometry.finalise();
		
		return true;
	}
	
	/** Adds the geometry of the visible block at the given position in this chunk. */
	private void addBlockGeometry(int x, int y, int z, World world, BlockTypeRegistry registry, BlockRegistry modelRegistry)
	{
		BlockType type;
		RawChunk.BlockName namedBlock = rawChunk.getNamedBlock(x, y, z);
		if (namedBlock != null)
		{
			if (namedBlock.isAir()) {
				return;
			}

			final String blockName = namedBlock.getName();
			final BlockProperties properties = rawChunk.getBlockState(x, y, z);
			RawChunk.ResolvedModels resolved = namedBlock.resolve(modelRegistry);
			BlockStateWrapper stateWrapper = resolved.wrapper();
			BlockProperties effectiveProperties = stateWrapper != null
					? stateWrapper.getPropertiesWithDefaults(properties)
					: properties;

			// Blocks in the old registry either don't have models or they require special handling
			type = registry.find(blockName);

			if(type instanceof Air) { // If the type is air then no block was found in the old registry
				final int worldX = (int)(coord.x * RawChunk.WIDTH + x);
				final int worldY = rawChunk.getWorldY(y);
				final int worldZ = (int)(coord.z * RawChunk.DEPTH + z);
				if (resolved.singleVariant() != null) {
					BlockState.getRandomWeightedModel(resolved.singleVariant(),
									BlockState.createPositionRandom(blockName, effectiveProperties, worldX, worldY, worldZ))
							.createGeometry(x, y, z, world, rawChunk, geometry);
				} else {
					if (stateWrapper == null)
						return;

					for (BlockStateModel model : stateWrapper.getModels(effectiveProperties, worldX, worldY, worldZ)) {
						model.createGeometry(x, y, z, world, rawChunk, geometry);
					}
				}
			}
			if ((blockName.equals("minecraft:campfire") || blockName.equals("minecraft:soul_campfire"))
					&& effectiveProperties != null && Boolean.parseBoolean(effectiveProperties.get("lit"))) {
				tectonicus.blockTypes.CampfireSmoke.addGeometry(x, y, z, world, rawChunk, geometry);
			}
			if (blockName.equals("minecraft:bubble_column")) {
				tectonicus.blockTypes.BubbleColumnParticles.addGeometry(x, y, z, effectiveProperties, world, rawChunk, geometry);
			}
			if (blockName.equals("minecraft:potent_sulfur")) {
				tectonicus.blockTypes.SulfurSpringParticles.addGeometry(x, y, z, effectiveProperties, world, rawChunk, geometry);
			}

			FlameParticles.addGeometry(x, y, z, blockName, effectiveProperties, world, rawChunk, geometry);

			//Render a water block at this same location if waterlogged
			if (Water.containsWater(blockName, effectiveProperties, stateWrapper)) {
				registry.find("minecraft:water").addEdgeGeometry(x, y, z, world, registry, rawChunk, geometry);
			}
		}
		else
		{
			final int blockId = rawChunk.getBlockId(x, y, z);
			if (blockId == 0)
				return;
			final int data = rawChunk.getBlockData(x, y, z);

			type = registry.find(blockId, data);
			if (blockId == 50 || blockId == 76)
				FlameParticles.addLegacyTorchGeometry(x, y, z, blockId, data, world, rawChunk, geometry);
			if (blockId == 94)
				FlameParticles.addLegacyCircuitGeometry(x, y, z, blockId, data, world, rawChunk, geometry);
		}

		if (type != null && !(type instanceof Air))
		{
			if (x == 0 || y == 0 || z == 0 || x == RawChunk.WIDTH-1 || y == Minecraft.getChunkHeight()-1 || z == RawChunk.DEPTH-1)
			{
				type.addEdgeGeometry(x, y, z, world, registry, rawChunk, geometry);
			}
			else
			{
				type.addInteriorGeometry(x, y, z, world, registry, rawChunk, geometry);
			}
		}
	}

	/**
	 * Drops whatever the failed block or entity half drew, and counts the failure. Once too many have failed,
	 * gives up on the chunk: the exception leaves it out whole, as before blocks were skipped one at a time.
	 */
	static int afterFailure(Geometry geometry, int failuresSoFar, RuntimeException e)
	{
		geometry.discardIncompleteFaces();
		int failures = failuresSoFar + 1;
		if (failures >= GeometryFailures.MAX_FAILURES_PER_CHUNK)
			throw new GeometryFailures.TooManyFailuresException(failures, e);
		return failures;
	}

	/** Names the block at the given position for a failure report, without risking another exception. */
	private String describeBlock(int x, int y, int z)
	{
		try
		{
			RawChunk.BlockName namedBlock = rawChunk.getNamedBlock(x, y, z);
			if (namedBlock != null)
				return namedBlock.getName();
			return "block id " + rawChunk.getBlockId(x, y, z) + ":" + rawChunk.getBlockData(x, y, z);
		}
		catch (RuntimeException e)
		{
			return "unknown block";
		}
	}
	
	public void unloadRaw()
	{
		rawChunk = null;
		biomeData = null;
		biomeDataLoaded = false;
	}
	
	public void unloadGeometry()
	{
		if (geometry != null)
			geometry.destroy();
		
		geometry = null;
	}
	
	public boolean isVisible(OrthoCamera camera)
	{
		return bounds.isVisible(camera);
	}
	
	public float getDistance(OrthoCamera camera)
	{
		final float centerDist = getDistance(camera, bounds.getCenterX(), bounds.getCenterY(), bounds.getCenterZ());
		return centerDist;
	}
	
	public static float getDistance(Camera camera, final float pointX, final float pointY, final float pointZ)
	{
		Vector3f eye = camera.getRenderEyePosition();
		Vector3f point = camera.toRenderPosition(pointX, pointY, pointZ);
		final float deltaX = eye.x - point.x;
		final float deltaY = eye.y - point.y;
		final float deltaZ = eye.z - point.z;
		
		return tectonicus.util.Vector3f.length(deltaX, deltaY, deltaZ);
	}
	
	public void drawSolid(Camera camera)
	{
		if (geometry == null)
			return;

		Vector3f offset = camera.toRenderPosition((double)coord.x * RawChunk.WIDTH, 0, (double)coord.z * RawChunk.DEPTH);
		geometry.drawSolidSurfaces(offset.x, offset.y, offset.z);
	}
	
	public void drawAlphaTestedSurfaces(Camera camera)
	{
		if (geometry == null)
			return;

		Vector3f offset = camera.toRenderPosition((double)coord.x * RawChunk.WIDTH, 0, (double)coord.z * RawChunk.DEPTH);
		geometry.drawAlphaTestedSurfaces(offset.x, offset.y, offset.z);
	}
	
	public void drawTransparentSurfaces(Camera camera)
	{
		drawTransparentSurfaces(camera, true);
	}

	public void drawTransparentSurfaces(Camera camera, boolean sortFaces)
	{
		if (geometry == null)
			return;

		Vector3f offset = camera.toRenderPosition((double)coord.x * RawChunk.WIDTH, 0, (double)coord.z * RawChunk.DEPTH);
		geometry.drawTransparentSurfaces(camera, sortFaces, offset.x, offset.y, offset.z);
	}
	
	public ArrayList<Vector3f> getCornerPoints()
	{
		return bounds.getCornerPoints();
	}
	
	public int getBlockId(final int x, final int y, final int z, final int defaultId)
	{
		if (rawChunk == null)
			return defaultId;
		else
			return rawChunk.getBlockId(x, y, z);
	}
	
	public Biome getBiome(final int x, final int y, final int z)
	{
		return rawChunk.getBiome(x, y, z);
	}

	public int getSkyLight(final int x, final int y, final int z)
	{
		return getSkyLight(rawChunk, x, y, z);
	}
	
	public static int getSkyLight(RawChunk rawChunk, final int x, final int y, final int z)
	{
		return rawChunk.getSkyLight(x, y, z);
	}
	
	public int getBlockLight(final int x, final int y, final int z)
	{
		return getBlockLight(rawChunk, x, y, z);
	}
	public static int getBlockLight(RawChunk rawChunk, final int x, final int y, final int z)
	{
		return rawChunk.getBlockLight(x, y, z);
	}
	
	public long getRawMemorySize()
	{
		return rawChunk.getMemorySize();
	}

	public long getGeometryMemorySize()
	{
		return geometry == null ? 0 : geometry.getMemorySize();
	}

	/** Estimated GPU memory of this chunk's geometry; see {@link Geometry#getGpuMemoryEstimate(long)}. */
	public long getGeometryGpuMemoryEstimate(long perBufferOverhead)
	{
		return geometry == null ? 0 : geometry.getGpuMemoryEstimate(perBufferOverhead);
	}

	public void printGeometryStats()
	{
		if (geometry != null)
			geometry.printGeometryStats();
	}

	public Map<String, SignEntity> getSigns()
	{
		if (rawChunk == null)
		{
			return new HashMap<>();
		}
		else
		{
			return rawChunk.getSigns();
		}
	}

	public Vector3f calcWorldPos(final float xOffset, final float yOffset, final float zOffset)
	{
		final float worldX = coord.x * RawChunk.WIDTH + xOffset;
		final float worldY = yOffset;
		final float worldZ = coord.z * RawChunk.DEPTH + zOffset;
		
		return new Vector3f(worldX, worldY, worldZ);
	}

	public BoundingBox getBounds()
	{
		return bounds;
	}
	
	public void collectStats(WorldStats worldStats)
	{
		assert (rawChunk != null);
		
		if (rawChunk != null)
		{
			for (int y=0; y<Minecraft.getChunkHeight(); y++)
			{
				for (int x=0; x<RawChunk.WIDTH; x++)
				{
					for (int z=0; z<RawChunk.DEPTH; z++)
					{
						final int blockId = rawChunk.getBlockId(x, y, z);
						final int blockData = rawChunk.getBlockData(x, y, z);
						
						worldStats.incBlockId(blockId, blockData);
					}
				}
			}
		}
	}

	//TODO: is there any way to make this method faster?
	public static float getLight(LightStyle lightStyle, LightFace face, RawChunk c, final int x, final int y, final int z, float nightLightAdjustment)
	{
		return getLight(lightStyle, face, c, x, y, z, nightLightAdjustment, false);
	}

	public static float getLight(LightStyle lightStyle, LightFace face, RawChunk c, final int x, final int y, final int z, float nightLightAdjustment, boolean netherNight)
	{
		return getLight(lightStyle, face, c, x, y, z, nightLightAdjustment, netherNight, OverworldLightmap.forBrightness(0));
	}

	public static float getLight(LightStyle lightStyle, LightFace face, RawChunk c, final int x, final int y, final int z, float nightLightAdjustment, boolean netherNight, OverworldLightmap overworldLightmap) {
		return getLight(lightStyle, face, c, x, y, z, overworldLightmap, netherNight ? NetherLightmap.DEFAULT : null);
	}

	public static float getLight(LightStyle lightStyle, LightFace face, RawChunk c, final int x, final int y, final int z,
			OverworldLightmap overworldLightmap, NetherLightmap netherLightmap) {
		if (lightStyle.usesOverworldLightmap(netherLightmap != null))
			return NetherLightmap.grayscale(getLightSample(lightStyle, face, c, x, y, z, overworldLightmap, netherLightmap).toColour(lightStyle));
		if (netherLightmap != null && lightStyle == LightStyle.Night) {
			int level = c == null || y < 0 || y >= Minecraft.getChunkHeight() ? 0 : c.getBlockLight(x, y, z);
			return NetherLightmap.grayscale(netherLightmap.sample(level)) * getFaceFactor(lightStyle, face);
		}
		float result = 0;

		switch (lightStyle)
		{
			case Cave:
			{
				if (c == null || y >= Minecraft.getChunkHeight() || y < 0)
				{
					result = 0.1f;
				}
				else
				{
					final float blockLight = getBlockLight(c, x, y, z) / (float)RawChunk.MAX_LIGHT;
					final float heightScale = (y / (float)Minecraft.getChunkHeight()) * 0.6f + 0.1f;
					
					result = Util.clamp(heightScale + blockLight * 0.5f, 0f, 1f);
				}

				break;
			}
			case None:
			{
				result = 1.0f;
				break;
			}
			default:
				assert false;
		}

		result *= getFaceFactor(lightStyle, face);
		if(result < 0)
			result = 0;
		
		return result;
	}

	public static LightSample getLightSample(LightStyle lightStyle, LightFace face, RawChunk c,
			final int x, final int y, final int z, float nightLightAdjustment) {
		return getLightSample(lightStyle, face, c, x, y, z, nightLightAdjustment, false);
	}

	public static LightSample getLightSample(LightStyle lightStyle, LightFace face, RawChunk c,
			final int x, final int y, final int z, float nightLightAdjustment, boolean netherNight) {
		return getLightSample(lightStyle, face, c, x, y, z, nightLightAdjustment, netherNight, OverworldLightmap.forBrightness(0));
	}

	public static LightSample getLightSample(LightStyle lightStyle, LightFace face, RawChunk c,
			final int x, final int y, final int z, float nightLightAdjustment, boolean netherNight, OverworldLightmap overworldLightmap) {
		return getLightSample(lightStyle, face, c, x, y, z, overworldLightmap, netherNight ? NetherLightmap.DEFAULT : null);
	}

	public static LightSample getLightSample(LightStyle lightStyle, LightFace face, RawChunk c,
			final int x, final int y, final int z, OverworldLightmap overworldLightmap, NetherLightmap netherLightmap) {
		if (lightStyle.usesOverworldLightmap(netherLightmap != null)) {
			boolean outside = c == null || y < 0 || y >= Minecraft.getChunkHeight();
			return LightSample.overworld(outside ? 15 : c.getSkyLight(x, y, z),
					outside ? 0 : c.getBlockLight(x, y, z), getFaceFactor(lightStyle, face), overworldLightmap);
		}
		if (netherLightmap != null && lightStyle == LightStyle.Night) {
			int level = c == null || y < 0 || y >= Minecraft.getChunkHeight() ? 0 : c.getBlockLight(x, y, z);
			return new LightSample(0, level * NETHER_BLOCK_LIGHT_SCALE / RawChunk.MAX_LIGHT, 0,
					netherLightmap.sample(level)).scale(getFaceFactor(lightStyle, face));
		}
		return LightSample.ambient(getLight(lightStyle, face, c, x, y, z, overworldLightmap, netherLightmap));
	}

	public static LightSample applySmoothLightFallback(LightSample sample, LightSample center, LightFace face, LightStyle lightStyle) {
		if (sample.overworldLightmap() != null) {
			if ((center.sky() <= 2 && center.block() <= 2) || sample.sky() != 0)
				return sample;
			return LightSample.overworld(center.sky(), sample.block() == 0 ? center.block() : sample.block(),
					sample.ambient(), sample.overworldLightmap());
		}
		if (sample.netherColour() != null && sample.block() == 0) {
			float threshold = 2 * NETHER_BLOCK_LIGHT_SCALE / RawChunk.MAX_LIGHT * getFaceFactor(lightStyle, face);
			if (center.block() > threshold)
				return new LightSample(0, center.block(), sample.ambient(), center.netherColour());
		}
		return sample;
	}

	public static float getFaceFactor(LightStyle lightStyle, LightFace face) {
		if (lightStyle == LightStyle.Day || lightStyle == LightStyle.None)
			return face == LightFace.Bottom ? 0.5f
					: face == LightFace.NorthSouth ? 0.85f
					: face == LightFace.EastWest ? 0.7f : 1.0f;
		return face == LightFace.Bottom ? 0.5f
				: face == LightFace.NorthSouth ? 0.95f
				: face == LightFace.EastWest ? 0.9f : 1.0f;
	}
}
