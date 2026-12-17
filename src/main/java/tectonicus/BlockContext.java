/*
 * Copyright (c) 2026 Tectonicus contributors.  All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution.  The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 *
 */

package tectonicus;

import tectonicus.blockregistry.BlockRegistry;
import tectonicus.blockregistry.BlockStateWrapper;
import tectonicus.cache.PlayerSkinCache;
import tectonicus.chunk.ChunkCoord;
import tectonicus.chunk.LightSample;
import tectonicus.configuration.LightFace;
import tectonicus.configuration.LightStyle;
import tectonicus.paintingregistry.PaintingRegistry;
import tectonicus.raw.Biome;
import tectonicus.raw.BeaconEntity;
import tectonicus.raw.BlockProperties;
import tectonicus.raw.RawChunk;
import tectonicus.texture.SubTexture;
import tectonicus.texture.TexturePack;
import tectonicus.util.Colour4f;

public interface BlockContext {
	default int getBeaconLevels(RawChunk chunk, BeaconEntity beacon) { return beacon.getLevels(); }
	default boolean shouldCullSameBlockFaces() { return true; }
	default boolean useProceduralFluidTextures() { return false; }
	default boolean isMinecraft10SwampColors() { return false; }
	default boolean isLegacyWater() { return true; }

	/**
	 * Called when drawing one entity, such as a painting or item frame, fails. A world being rendered records the
	 * failure and leaves the entity out, so the render goes on; by default the exception is rethrown.
	 *
	 * @param x the entity's block x within the chunk
	 * @param y the entity's block index in the chunk's height
	 * @param z the entity's block z within the chunk
	 */
	default void entityGeometryFailed(String entityName, RawChunk rawChunk, int x, int y, int z, RuntimeException e) { throw e; }

	/**
	 * Whether this context counts blocks that fail to draw, so that a block's own code should let the exception
	 * through instead of logging it and carrying on.
	 */
	default boolean recordsGeometryFailures() { return false; }

	int getBlockId(ChunkCoord chunkCoord, int x, int y, int z);
	default int getBlockData(ChunkCoord chunkCoord, int x, int y, int z) { return 0; }

	BlockType getBlockType(ChunkCoord chunkCoord, int x, int y, int z);
	BlockType getBlockType(RawChunk rawChunk, int x, int y, int z);
	BlockStateWrapper getBlock(ChunkCoord chunkCoord, int x, int y, int z);
	BlockStateWrapper getBlock(RawChunk rawChunk, int x, int y, int z);
	BlockProperties getBlockState(ChunkCoord chunkCoord, int x, int y, int z);

	/** Looks up a neighbor relative to the given chunk, including its raw palette entry when available. */
	default BlockWithProperties getBlockWithProperties(ChunkCoord chunkCoord, int x, int y, int z) {
		return new BlockWithProperties(null, getBlock(chunkCoord, x, y, z), getBlockState(chunkCoord, x, y, z));
	}

	record BlockWithProperties(RawChunk.BlockName paletteEntry, BlockStateWrapper block, BlockProperties properties) {}

	default BlockOcclusion getBlockOcclusion(RawChunk rawChunk, int x, int y, int z) {
		return getBlockType(rawChunk, x, y, z).getOcclusion();
	}

	float getLight(ChunkCoord chunkCoord, final int x, final int y, final int z, LightFace face);
	float getLight(RawChunk rawChunk, final int x, final int y, final int z, LightFace face);
	float getLight(RawChunk rawChunk, final int x, final int y, final int z, LightFace face, float nightLightAdjustment);
	default LightSample getLightSample(RawChunk rawChunk, int x, int y, int z, LightFace face, float nightLightAdjustment) {
		return LightSample.ambient(getLight(rawChunk, x, y, z, face, nightLightAdjustment));
	}

	LightStyle getLightStyle();
	default float getNightLightAdjustment() { return 0; }
	default boolean isNetherNightLighting() { return false; }
	boolean isSmoothLit();
	default boolean isLegacySmoothLit() { return isSmoothLit(); }
	boolean useOldGrayscaleLighting();

	TexturePack getTexturePack();
	default SubTexture getMapTexture(int mapId) { return null; }
	default float getCameraAngleRad() { return (float)Math.PI / 4.0f; }
	default float getCameraElevationRad() { return (float)Math.PI / 4.0f; }

	Biome getBiome(ChunkCoord chunkCoord, int x, int y, int z);

	Colour4f getGrassColor(ChunkCoord chunkCoord, final int x, final int y, final int z);
	Colour4f getFoliageColor(ChunkCoord chunkCoord, final int x, final int y, final int z);
	Colour4f getDryFoliageColor(ChunkCoord chunkCoord, final int x, final int y, final int z);
	Colour4f getWaterColor(RawChunk rawChunk, final int x, final int y, final int z);

	PlayerSkinCache getPlayerSkinCache();

	BlockRegistry getModelRegistry();
	PaintingRegistry getPaintingRegistry();
}
