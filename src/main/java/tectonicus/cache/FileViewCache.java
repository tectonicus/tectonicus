/*
 * Copyright (c) 2026 Tectonicus contributors.  All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution.  The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 *
 */

package tectonicus.cache;

import lombok.extern.slf4j.Slf4j;
import tectonicus.cache.swap.HddObjectListReader;
import tectonicus.cache.swap.HddObjectListWriter;
import tectonicus.chunk.ChunkCoord;
import tectonicus.configuration.Dimension;
import tectonicus.configuration.ViewConfig;
import tectonicus.rasteriser.Rasteriser;
import tectonicus.renderer.PerspectiveCamera;
import tectonicus.util.TempArea;
import tectonicus.view.ChangedViews;
import tectonicus.view.ViewUtil;
import tectonicus.view.ViewUtil.Viewpoint;
import tectonicus.world.Sign;
import tectonicus.world.World;
import tectonicus.world.subset.PolygonalWorldSubset;
import tectonicus.world.subset.UnionWorldSubset;
import tectonicus.world.subset.WorldSubset;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.List;

@Slf4j
public class FileViewCache
{
	// Change this every time we have a major renderer change and need to invalidate the cache
	private static final int VIEW_RENDERER_VERSION = 9;
	
	private final File cacheDir;
	private final TempArea tempArea;
	private final MessageDigest hashAlgorithm;
	private final RegionHashStore regionHashStore;
	
	public FileViewCache(File cacheDir, TempArea tempArea, MessageDigest hashAlgorithm, RegionHashStore regionHashStore)
	{
		this.cacheDir = cacheDir;
		this.tempArea = tempArea;
		this.hashAlgorithm = hashAlgorithm;
		this.regionHashStore = regionHashStore;
		
		// TODO: Verify cache? Should take into account config / layer
		// ..
		
		cacheDir.mkdirs();
	}

	static String subsetCacheKey(WorldSubset subset) {
		if (subset instanceof PolygonalWorldSubset polygon) {
			return polygon.horizontalCacheKey();
		}
		if (subset instanceof UnionWorldSubset union && (union.getMembers().size() != 1 || union.hasExclusions()
				|| union.getMembers().getFirst().shape() instanceof PolygonalWorldSubset)) {
			return union.horizontalCacheKey();
		}
		return null;
	}
	
	public ChangedViews findChangedViews(Rasteriser rasteriser, World world, File viewsFile, File viewsDir, ViewConfig viewConfig)
	{
		log.info("Finding changed views...");

		File changedViewsFile = tempArea.generateTempFile("views", ".list");
		
		HddObjectListReader<Sign> viewsIn = null;
		HddObjectListWriter<Sign> viewsOut = null;
		
		int totalViews = 0;
		int changedViewsCount = 0;
		try
		{
			viewsIn = new HddObjectListReader<>(viewsFile);
			viewsOut = new HddObjectListWriter<>(changedViewsFile, true);
			
			while (viewsIn.hasNext())
			{
                                Sign sign = new Sign();
				viewsIn.read(sign);

				if (world.getWorldSubset().containsBlock(sign.getX(), sign.getZ())) {
					boolean cacheOk = false;

					final File imgFile = ViewUtil.createViewFile(viewsDir, sign, viewConfig.getImageFormat());
					if (imgFile.exists()) {
						final byte[] visibleHash = calculateHash(rasteriser, world, sign, viewConfig);

						final File viewHashFile = findViewHashFile(cacheDir, sign);
						final byte[] existingHash = CacheUtil.readHash(viewHashFile);

						cacheOk = CacheUtil.equal(visibleHash, existingHash);
					}

					if (!cacheOk) {
						viewsOut.add(sign);
						changedViewsCount++;
					}

					totalViews++;
				}
			}
			
			log.debug("Found {} changed views (out of {} total views)", viewsOut.size(), totalViews);
		}
		catch (Exception e)
		{
			log.error("Exception: ", e);
		}
		finally
		{
			if (viewsIn != null)
				viewsIn.close();
			if (viewsOut != null)
				viewsOut.close();
		}
		
		return new ChangedViews(changedViewsFile, changedViewsCount);
	}
	
	public byte[] calculateHash(Rasteriser rasteriser, World world, Sign sign, ViewConfig viewConfig)
	{
		hashAlgorithm.reset();
		
		hashAlgorithm.update(Integer.toString(VIEW_RENDERER_VERSION).getBytes());
		hashAlgorithm.update(("useProgrammerArt=" + world.isUsingProgrammerArt() + "\n").getBytes(StandardCharsets.UTF_8));
		if (rasteriser.getSamples() > 0)
			hashAlgorithm.update(("samples=" + rasteriser.getSamples() + "\n").getBytes(StandardCharsets.UTF_8));
		hashAlgorithm.update(("signFontLocale=" + world.getTexturePack().getSignFont().getLocale().toLanguageTag() + "\n")
				.getBytes(StandardCharsets.UTF_8));
		hashAlgorithm.update(("useBiomeColours=" + world.useBiomeColours() + "\n").getBytes());
		if (tectonicus.Minecraft.useOldColorPalette())
			hashAlgorithm.update("useOldColorPalette=true\n".getBytes(StandardCharsets.UTF_8));
		hashAlgorithm.update(("smoothLit=" + world.isSmoothLit() + "\n").getBytes());
		if (world.isSmoothLit())
			hashAlgorithm.update(CacheUtil.SMOOTH_LIGHTING_REVISION.getBytes(StandardCharsets.UTF_8));
		hashAlgorithm.update(("oldGrayscaleLighting=" + world.useOldGrayscaleLighting() + "\n").getBytes());
		hashAlgorithm.update(("overworldLightmap=" + tectonicus.chunk.OverworldLightmap.REVISION + "\n").getBytes());
		hashAlgorithm.update(("lightmapBrightness=" + world.getLightmapBrightness() + "\n").getBytes());
		if (world.getDimension() == Dimension.NETHER)
			hashAlgorithm.update(("netherLightmapBrightness=" + world.getNetherLightmapBrightness() + "\n").getBytes());
		hashAlgorithm.update(("useProceduralFluidTextures=" + world.useProceduralFluidTextures() + "\n").getBytes());
		hashAlgorithm.update(("swampWaterTint=" + world.getSwampWaterTint() + "\n").getBytes());
		hashAlgorithm.update(("minecraft10SwampColors=" + world.isMinecraft10SwampColors() + "\n").getBytes());
		hashAlgorithm.update(("biomeBlendRadius=" + world.getBiomeBlendRadius() + "\n").getBytes());
		hashAlgorithm.update(("biomeSeed=" + world.getLevelDat().getWorldSeed() + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
		hashAlgorithm.update(("biomeExtraction=" + world.getBiomeCache().getCacheKey() + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
		String subsetKey = subsetCacheKey(world.getWorldSubset());
		if (subsetKey != null) {
			// A changed mask can change the image while the same chunks remain visible.
			hashAlgorithm.update(("worldSubset=" + subsetKey + "\n").getBytes(StandardCharsets.UTF_8));
		}
		
		hashAlgorithm.update(sign.getText(0).getBytes());
		hashAlgorithm.update(sign.getText(1).getBytes());
		hashAlgorithm.update(sign.getText(2).getBytes());
		hashAlgorithm.update(sign.getText(3).getBytes());
                
                hashAlgorithm.update(Integer.toString(viewConfig.getWidth()).getBytes());
                hashAlgorithm.update(Integer.toString(viewConfig.getHeight()).getBytes());
		hashAlgorithm.update(("fov=" + viewConfig.getFOV() + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
		hashAlgorithm.update(("viewDistance=" + viewConfig.getViewDistance() + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
		hashAlgorithm.update(("compression=" + viewConfig.getImageCompressionLevel() + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
		hashAlgorithm.update(("rotation=" + sign.getData() + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
	
		Viewpoint view = ViewUtil.findView(sign);
		PerspectiveCamera camera = ViewUtil.createCamera(rasteriser, view, viewConfig);
		camera.apply();
                
		List<ChunkCoord> visibleCoords = world.findVisible(camera);
		for (ChunkCoord chunkCoord : visibleCoords)
		{
			byte[] chunkHash = regionHashStore.getChunkHash(chunkCoord);
			if (chunkHash != null)
				hashAlgorithm.update(chunkHash);
		}
		if (world.isSmoothLit())
			CacheUtil.updateNeighborChunkHashes(hashAlgorithm, visibleCoords, regionHashStore::getChunkHash);
		
		return hashAlgorithm.digest();
	}
	
	/**
	 * Calculates the view's hash now, while the world and sign are current, and returns a task that
	 * records it later. Run the task only after the view image has been written successfully.
	 */
	public Runnable prepareHashWrite(Sign sign, Rasteriser rasteriser, World world, ViewConfig viewConfig)
	{
		final byte[] hash = calculateHash(rasteriser, world, sign, viewConfig);
		final File file = findViewHashFile(cacheDir, sign);
		
		return () -> CacheUtil.writeCacheFile(file, hash);
	}
	
	/** Drops any recorded hash for this view, so that the next run draws it again. */
	public void forgetHash(Sign sign)
	{
		File file = findViewHashFile(cacheDir, sign);
		try {
			Files.deleteIfExists(file.toPath());
		} catch (IOException e) {
			log.warn("Could not remove view cache file {}; the view may not be redrawn next run", file, e);
		}
	}

	private static File findViewHashFile(File baseDir, Sign sign)
	{
		String name = "view_"+sign.getX()+"_"+sign.getY()+"_"+sign.getZ()+".cache";
		return new File(baseDir, name);
	}
}
