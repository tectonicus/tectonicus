/*
 * Copyright (c) 2026 Tectonicus contributors. All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution. The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 */

package tectonicus.cache;

import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tectonicus.TileCoord;
import tectonicus.TileRenderer;
import tectonicus.cache.swap.HddTileList;
import tectonicus.cache.swap.HddTileListFactory;
import tectonicus.configuration.DimensionConfig;
import tectonicus.configuration.ImageFormat;
import tectonicus.configuration.LayerConfig;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A tile drawn with blocks missing must be drawn again on the next run even though the world, and so the
 * tile's hash, hasn't changed. Only that tile and its parents should be redone.
 */
class IncompleteTileCacheTest {
	@AutoClose
	private HddTileListFactory factory;

	@TempDir Path directory;
	private final TileCoord incomplete = new TileCoord(2, 2);
	private final TileCoord complete = new TileCoord(4, 4);

	@BeforeEach
	void setUpTileLists() {
		factory = new HddTileListFactory(directory.resolve("lists").toFile());
	}

	@Test
	void aTileDrawnWithBlocksMissingIsDrawnAgainOnTheNextRun() throws Exception {
		HddTileList visible = visible();

		// First run: both tiles are new. One is drawn with a block missing.
		FileTileCache cache = open();
		try (TileHashCache hashes = sameHashes()) {
			assertEquals(Set.of(incomplete, complete), cache.findChangedTiles(factory, visible, hashes, baseDir()).toSet());
			writeImage(incomplete);
			writeImage(complete);
			cache.forgetImageCache(incomplete);
			cache.writeImageCache(complete, false);
			downsampleEverything(cache, visible);
		} finally { cache.closeTileCache(); }

		// Second run, with the failure fixed and the world unchanged.
		cache = open();
		try (TileHashCache hashes = sameHashes()) {
			HddTileList changed = cache.findChangedTiles(factory, visible, hashes, baseDir());
			assertEquals(Set.of(incomplete), changed.toSet());

			cache.calculateDownsampledTileCoordinates(factory, changed, 1);
			assertEquals(Set.of(parent(incomplete)), cache.findTilesForDownsampling(factory, 1, baseDir(), ImageFormat.PNG).toSet());
		} finally { cache.closeTileCache(); }
	}

	@Test
	void forgettingATileAlsoForgetsThatItWasEmpty() throws Exception {
		HddTileList visible = visible();
		FileTileCache cache = open();
		try (TileHashCache hashes = sameHashes()) {
			cache.findChangedTiles(factory, visible, hashes, baseDir());
			// Cached as empty by an earlier, complete run.
			cache.writeImageCache(incomplete, true);
			// Then drawn again, with its only chunk left out, so it is empty for the wrong reason.
			cache.forgetImageCache(incomplete);
		} finally { cache.closeTileCache(); }

		cache = open();
		try (TileHashCache hashes = sameHashes()) {
			assertEquals(Set.of(incomplete, complete), cache.findChangedTiles(factory, visible, hashes, baseDir()).toSet());
		} finally { cache.closeTileCache(); }
	}

	private HddTileList visible() {
		HddTileList visible = factory.createList();
		visible.add(incomplete);
		visible.add(complete);
		return visible;
	}

	private void downsampleEverything(FileTileCache cache, HddTileList baseTiles) throws Exception {
		cache.calculateDownsampledTileCoordinates(factory, baseTiles, 1);
		for (TileCoord parent : cache.findTilesForDownsampling(factory, 1, baseDir(), ImageFormat.PNG)) {
			writeImage(parent);
			cache.updateTileDownsampleStatus(parent, 1, false);
		}
		cache.updateTileDownsampleStatus(new TileCoord(0, 0), 0, false);
	}

	private static TileCoord parent(TileCoord tile) {
		return new TileCoord(Math.floorDiv(tile.x, 2), Math.floorDiv(tile.y, 2));
	}

	private void writeImage(TileCoord tile) throws Exception {
		Path image = TileRenderer.getImageFile(baseDir(), tile.x, tile.y, ImageFormat.PNG).toPath();
		Files.createDirectories(image.getParent());
		Files.write(image, new byte[] {1});
	}

	private java.io.File baseDir() {
		return directory.resolve("tiles").toFile();
	}

	private static TileHashCache sameHashes() {
		return new TileHashCache(null, coord -> new byte[] {(byte) coord.x, (byte) coord.y});
	}

	private FileTileCache open() throws Exception {
		DimensionConfig map = new DimensionConfig("map");
		return new FileTileCache(directory.resolve("cache").toFile(), ImageFormat.PNG, map,
				new LayerConfig("day", map.getId()), "incomplete-test", MessageDigest.getInstance("SHA-1"));
	}
}
