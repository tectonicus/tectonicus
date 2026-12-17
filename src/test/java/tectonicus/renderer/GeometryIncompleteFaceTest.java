/*
 * Copyright (c) 2026 Tectonicus contributors.  All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution.  The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 *
 */

package tectonicus.renderer;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import tectonicus.itemregistry.PosedGeometry;
import tectonicus.rasteriser.Mesh;
import tectonicus.rasteriser.Texture;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GeometryIncompleteFaceTest
{
	@Test
	void dropsOnlyTheVerticesOfAPartFace()
	{
		Geometry geometry = TestGeometry.create();
		Mesh solid = geometry.getMesh(texture(), Geometry.MeshType.Solid);
		Mesh transparent = geometry.getMesh(texture(), Geometry.MeshType.Transparent);
		addVertices(geometry.getBaseMesh(), 4 + 3);
		addVertices(solid, 8);
		addVertices(transparent, 1);

		geometry.discardIncompleteFaces();

		assertEquals(4, geometry.getBaseMesh().getTotalVertices());
		assertEquals(8, solid.getTotalVertices());
		assertEquals(0, transparent.getTotalVertices());
	}

	@Test
	void facesAddedAfterADiscardStayWhole()
	{
		Geometry geometry = TestGeometry.create();
		Mesh mesh = geometry.getBaseMesh();
		addVertices(mesh, 4 + 2);
		geometry.discardIncompleteFaces();
		addVertices(mesh, 4);

		geometry.finalise();

		assertEquals(8, mesh.getTotalVertices());
		assertEquals(2, mesh.getFaceCount());
	}

	@Test
	void posedGeometryForgetsAPartFaceItIsHolding()
	{
		Geometry chunk = TestGeometry.create();
		PosedGeometry posed = new PosedGeometry(chunk, new Matrix4f(), normal -> 1f);
		addVertices(posed.getBaseMesh(), 2);

		posed.discardIncompleteFaces();
		addVertices(posed.getBaseMesh(), 3);

		// Without the discard, the two held vertices and the next two would make a face out of two blocks.
		assertEquals(0, chunk.getBaseMesh().getTotalVertices());
	}

	private static void addVertices(Mesh mesh, int count)
	{
		for (int i = 0; i < count; i++)
			mesh.addVertex(new Vector3f(i, i % 2, 0), 0, 0);
	}

	private static Texture texture()
	{
		return (Texture) Proxy.newProxyInstance(Texture.class.getClassLoader(), new Class<?>[] { Texture.class },
				(proxy, method, args) -> switch (method.getName()) {
					case "hashCode" -> System.identityHashCode(proxy);
					case "equals" -> proxy == args[0];
					case "toString" -> "test texture";
					default -> throw new UnsupportedOperationException(method.getName());
				});
	}
}
