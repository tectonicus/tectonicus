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
import org.junit.jupiter.api.Test;
import tectonicus.renderer.Geometry;
import tectonicus.renderer.TestGeometry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChunkFailureLimitTest
{
	@Test
	void dropsWhatAFailedBlockHalfDrew()
	{
		Geometry geometry = TestGeometry.create();
		for (int i = 0; i < 6; i++)
			geometry.getBaseMesh().addVertex(new Vector3f(i, 0, 0), 0, 0);

		assertEquals(1, Chunk.afterFailure(geometry, 0, new IllegalStateException("bad block")));
		assertEquals(4, geometry.getBaseMesh().getTotalVertices());
	}

	@Test
	void givesUpOnTheChunkAtTheLimit()
	{
		Geometry geometry = TestGeometry.create();
		int failures = 0;
		for (int i = 1; i < GeometryFailures.MAX_FAILURES_PER_CHUNK; i++)
			failures = Chunk.afterFailure(geometry, failures, new IllegalStateException("bad block " + i));
		assertEquals(GeometryFailures.MAX_FAILURES_PER_CHUNK - 1, failures);

		IllegalStateException last = new IllegalStateException("last bad block");
		int before = failures;
		GeometryFailures.TooManyFailuresException e = assertThrows(GeometryFailures.TooManyFailuresException.class,
				() -> Chunk.afterFailure(geometry, before, last));
		assertSame(last, e.getCause());
		assertTrue(e.getMessage().contains(String.valueOf(GeometryFailures.MAX_FAILURES_PER_CHUNK)), e.getMessage());
	}
}
