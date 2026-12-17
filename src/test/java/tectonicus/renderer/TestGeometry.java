/*
 * Copyright (c) 2026 Tectonicus contributors.  All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution.  The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 *
 */

package tectonicus.renderer;

import tectonicus.rasteriser.Rasteriser;
import tectonicus.rasteriser.lwjgl.LwjglMesh;

import java.lang.reflect.Proxy;

/** Builds geometry whose meshes collect vertices in memory, with no OpenGL context. */
public final class TestGeometry
{
	private TestGeometry() {}

	public static Geometry create()
	{
		return new Geometry(rasteriser());
	}

	public static Rasteriser rasteriser()
	{
		return (Rasteriser) Proxy.newProxyInstance(Rasteriser.class.getClassLoader(), new Class<?>[] { Rasteriser.class },
				(proxy, method, args) -> {
					if (method.getName().equals("createMesh"))
						return new LwjglMesh(null);
					throw new UnsupportedOperationException(method.getName());
				});
	}
}
