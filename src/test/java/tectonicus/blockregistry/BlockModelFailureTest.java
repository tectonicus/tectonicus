/*
 * Copyright (c) 2026 Tectonicus contributors.  All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution.  The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 *
 */

package tectonicus.blockregistry;

import org.junit.jupiter.api.Test;
import tectonicus.BlockContext;
import tectonicus.chunk.ChunkCoord;
import tectonicus.blockregistry.BlockModel.BlockElement;
import tectonicus.blockregistry.BlockModel.BlockElement.ElementFace;
import tectonicus.chunk.TestChunks;
import tectonicus.rasteriser.Mesh;
import tectonicus.rasteriser.Texture;
import tectonicus.raw.RawChunk;
import tectonicus.renderer.Geometry;
import tectonicus.renderer.TestGeometry;
import tectonicus.texture.SubTexture;
import tectonicus.util.Vector3f;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BlockModelFailureTest
{
	private static final IllegalStateException FAILURE = new IllegalStateException("cannot draw");

	@Test
	void letsTheFailureThroughToAWorldThatCountsIt()
	{
		// Drawing this block fails; which of its lookups fails first doesn't matter here.
		assertThrows(RuntimeException.class,
				() -> model().createGeometry(0, 0, 0, context(true), chunk(), failingGeometry(), 0, 0));
	}

	@Test
	void stillLogsAndCarriesOnElsewhere()
	{
		assertDoesNotThrow(() -> model().createGeometry(0, 0, 0, context(false), chunk(), failingGeometry(), 0, 0));
	}

	private static BlockModel model()
	{
		ElementFace up = new ElementFace(new SubTexture(null, 0, 0, 1, 1), "up", 0, false, false, false);
		BlockElement element = new BlockElement(new Vector3f(0, 0, 0), new Vector3f(16, 16, 16),
				new org.joml.Vector3f(8, 8, 8), 0, 0, 0, false, true, Map.of("up", up));
		return new BlockModel("minecraft:block/test", false, List.of(element));
	}

	private static RawChunk chunk()
	{
		return TestChunks.load(new ChunkCoord(0, 0));
	}

	/** Geometry that fails as soon as a block asks for a mesh to draw into. */
	private static Geometry failingGeometry()
	{
		return new Geometry(TestGeometry.rasteriser())
		{
			@Override public Mesh getBaseMesh() { throw FAILURE; }
			@Override public Mesh getMesh(Texture texture, MeshType type) { throw FAILURE; }
		};
	}

	private static BlockContext context(boolean recordsFailures)
	{
		InvocationHandler handler = (proxy, method, args) -> switch (method.getName()) {
			case "recordsGeometryFailures" -> recordsFailures;
			default -> {
				if (method.isDefault())
					yield InvocationHandler.invokeDefault(proxy, method, args);
				throw FAILURE;
			}
		};
		return (BlockContext) Proxy.newProxyInstance(BlockContext.class.getClassLoader(), new Class<?>[] { BlockContext.class }, handler);
	}
}
