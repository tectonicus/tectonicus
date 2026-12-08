/*
 * Copyright (c) 2026 Tectonicus contributors.  All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution.  The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 *
 */

package tectonicus.cache;

import com.sun.net.httpserver.HttpServer;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Serves skins over HTTP on the loopback address, which PlayerSkinCache allows through {@link #HOSTS}. */
public class SkinServer implements AutoCloseable {
	public static final Set<String> HOSTS = Set.of("127.0.0.1");

	private final HttpServer server;
	private final Map<String, byte[]> bodies = new ConcurrentHashMap<>();
	private final Map<String, String> redirects = new ConcurrentHashMap<>();
	private final AtomicInteger requests = new AtomicInteger();

	public SkinServer() throws IOException {
		server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/", exchange -> {
			requests.incrementAndGet();
			String path = exchange.getRequestURI().getPath();
			String location = redirects.get(path);
			byte[] body = bodies.get(path);
			if (location != null) {
				exchange.getResponseHeaders().add("Location", location);
				exchange.sendResponseHeaders(302, -1);
			} else if (body != null) {
				exchange.sendResponseHeaders(200, body.length);
				try (OutputStream out = exchange.getResponseBody()) {
					out.write(body);
				}
			} else {
				exchange.sendResponseHeaders(404, -1);
			}
			exchange.close();
		});
		server.start();
	}

	public String url(String path) {
		return "http://127.0.0.1:" + server.getAddress().getPort() + path;
	}

	public String serve(String path, byte[] body) {
		bodies.put(path, body);
		return url(path);
	}

	public String serve(String path, BufferedImage image) {
		return serve(path, png(image));
	}

	public String redirect(String path, String location) {
		redirects.put(path, location);
		return url(path);
	}

	public void remove(String path) {
		bodies.remove(path);
	}

	public int requests() {
		return requests.get();
	}

	public static byte[] png(BufferedImage image) {
		try {
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			ImageIO.write(image, "png", out);
			return out.toByteArray();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	@Override
	public void close() {
		server.stop(0);
	}
}
