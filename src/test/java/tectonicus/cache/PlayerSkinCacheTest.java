/*
 * Copyright (c) 2026 Tectonicus contributors.  All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution.  The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 *
 */

package tectonicus.cache;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tectonicus.PlayerIconAssembler;
import tectonicus.configuration.Configuration;
import tectonicus.raw.Player;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerSkinCacheTest {
	@Test
	void indexRoundTripsValuesThatNeedEscaping(@TempDir Path dir) throws Exception {
		Configuration config = new Configuration();
		config.setCacheDir(dir.toFile());
		Path skinDir = Files.createDirectories(dir.resolve("skinCache"));
		String url = "https://textures.example/skin?a=1&b=\"2\"<3>";
		Files.writeString(skinDir.resolve("skins.cache"), """
				<skinCache version="1">
					<entries>
						<entry playerName="Name&amp;&quot;" playerUUID="uuid-1" skinURL="%s" skinFile="uuid-1.png" fetchedTime="42" />
					</entries>
				</skinCache>
				""".formatted(url.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")));

		new PlayerSkinCache(config, null).destroy();
		PlayerSkinCache.CacheEntry entry = new PlayerSkinCache(config, null).getCacheEntry("uuid-1");

		assertNotNull(entry);
		assertEquals("Name&\"", entry.playerName);
		assertEquals(url, entry.skinURL);
		assertEquals("uuid-1.png", entry.skinFile);
		assertEquals(42, entry.fetchedTime);
		assertFalse(Files.exists(skinDir.resolve("skins.cache.tmp")));
	}

	@Test
	void skinFilesAreNamedByUuid() {
		assertEquals("0f3c-a1_b.png", PlayerSkinCache.skinFileName("0f3c-a1/b"));
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void reusesHeadSkinAcrossRendersWithMissingOrUnreadablePlayerIndex(boolean unreadableIndex, @TempDir Path dir) throws Exception {
		Configuration config = new Configuration();
		config.setCacheDir(dir.toFile());
		BufferedImage original = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
		original.setRGB(0, 0, 0xff124578);
		SkinServer server = new SkinServer();
		String url = server.serve("/source.png", original);

		PlayerSkinCache first = new PlayerSkinCache(config, null, SkinServer.HOSTS);
		try (server) {
			first.prefetchHeadSkin(url);
			BufferedImage loaded = first.fetchHeadSkin(url);
			assertNotNull(loaded);
			loaded.setRGB(0, 0, 0);
			assertEquals(original.getRGB(0, 0), first.fetchHeadSkin(url).getRGB(0, 0));
		} finally {
			first.destroy();
		}

		Path index = dir.resolve("skinCache/skins.cache");
		if (unreadableIndex)
			Files.writeString(index, "<unexpected/>");
		else
			Files.delete(index);
		PlayerSkinCache second = new PlayerSkinCache(config, null, SkinServer.HOSTS);
		try {
			BufferedImage cached = second.fetchHeadSkin(url);
			assertNotNull(cached);
			assertEquals(original.getRGB(0, 0), cached.getRGB(0, 0));
		} finally {
			second.destroy();
		}
	}

	@Test
	void drainsPlayerIconsBeforePersistingTheirSkins(@TempDir Path dir) throws Exception {
		Configuration config = new Configuration();
		config.setCacheDir(dir.toFile());
		BufferedImage original = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
		original.setRGB(0, 0, 0xff124578);
		Player player;
		Path icon = dir.resolve("Alex.png");
		PlayerSkinCache first = new PlayerSkinCache(config, null, SkinServer.HOSTS);
		try (SkinServer server = new SkinServer(); PlayerIconAssembler icons = new PlayerIconAssembler(first)) {
			player = new Player("Alex", "uuid-1", server.serve("/source.png", original));
			icons.writeIconAsync(player, icon.toFile());
		} finally {
			first.destroy();
		}
		assertNotNull(ImageIO.read(icon.toFile()));

		PlayerSkinCache second = new PlayerSkinCache(config, null, SkinServer.HOSTS);
		try {
			assertEquals(original.getRGB(0, 0), second.fetchSkin(player).getRGB(0, 0));
		} finally {
			second.destroy();
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"http://textures.minecraft.net/texture/abc",
			"https://textures.minecraft.net/texture/abc",
			"HTTPS://Textures.Minecraft.Net/texture/abc",
	})
	void allowsSkinsFromTheMojangTextureHost(String url, @TempDir Path dir) {
		assertTrue(newCache(dir, PlayerSkinCache.SKIN_HOSTS).isAllowedSkinUrl(url));
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"file:///etc/passwd",
			"jar:file:///tmp/a.jar!/skin.png",
			"ftp://textures.minecraft.net/texture/abc",
			"http://127.0.0.1/texture/abc",
			"http://169.254.169.254/latest/meta-data/",
			"https://textures.minecraft.net.example.com/texture/abc",
			"https://example.com/textures.minecraft.net/abc",
			"https://user@textures.minecraft.net/texture/abc",
			"textures.minecraft.net/texture/abc",
			"https://textures.minecraft.net/texture/a b",
			"null",
			"",
	})
	void rejectsSkinUrlsOffTheMojangTextureHost(String url, @TempDir Path dir) {
		PlayerSkinCache cache = newCache(dir, PlayerSkinCache.SKIN_HOSTS);
		assertFalse(cache.isAllowedSkinUrl(url));
		assertNull(cache.fetchHeadSkin(url));
	}

	@Test
	void doesNotReadLocalFilesNamedByAHead(@TempDir Path dir) throws Exception {
		Path source = dir.resolve("source.png");
		ImageIO.write(new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB), "png", source.toFile());
		PlayerSkinCache cache = newCache(dir, SkinServer.HOSTS);
		try {
			assertNull(cache.fetchHeadSkin(source.toUri().toString()));
			assertNull(cache.fetchSkin(new Player("Alex", "uuid-1", source.toUri().toString())));
		} finally {
			cache.destroy();
		}
	}

	@Test
	void followsRedirectsOnlyWithinTheSkinHost(@TempDir Path dir) throws Exception {
		BufferedImage skin = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
		skin.setRGB(0, 0, 0xff124578);
		Path local = dir.resolve("local.png");
		ImageIO.write(skin, "png", local.toFile());
		PlayerSkinCache cache = newCache(dir, SkinServer.HOSTS);
		try (SkinServer server = new SkinServer()) {
			String target = server.serve("/skin.png", skin);
			String allowed = server.redirect("/moved", target);
			String toFile = server.redirect("/to-file", local.toUri().toString());
			String offHost = server.redirect("/off-host", "http://localhost:" + URI.create(target).getPort() + "/skin.png");

			assertEquals(0xff124578, cache.fetchHeadSkin(allowed).getRGB(0, 0));
			assertNull(cache.fetchHeadSkin(toFile));
			int before = server.requests();
			assertNull(cache.fetchHeadSkin(offHost));
			assertEquals(before + 1, server.requests());
		} finally {
			cache.destroy();
		}
	}

	@Test
	void rejectsOversizedSkinResponses(@TempDir Path dir) throws Exception {
		PlayerSkinCache cache = newCache(dir, SkinServer.HOSTS);
		try (SkinServer server = new SkinServer()) {
			byte[] padded = new byte[PlayerSkinCache.MAX_SKIN_BYTES + 1];
			byte[] png = SkinServer.png(new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB));
			System.arraycopy(png, 0, padded, 0, png.length);
			assertNull(cache.fetchHeadSkin(server.serve("/big.png", padded)));
		} finally {
			cache.destroy();
		}
	}

	@ParameterizedTest
	@ValueSource(ints = {32, 64})
	void decodesClassicAndModernSkinSizes(int height) throws Exception {
		byte[] png = SkinServer.png(new BufferedImage(64, height, BufferedImage.TYPE_INT_ARGB));
		BufferedImage skin = PlayerSkinCache.decodeSkin(png);
		assertEquals(64, skin.getWidth());
		assertEquals(height, skin.getHeight());
	}

	@Test
	void rejectsImagesThatAreNotSkinSizedBeforeDecodingThem() throws Exception {
		// A tiny PNG header can declare an enormous image; only the declared size should be read.
		byte[] huge = SkinServer.png(new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB));
		ByteBuffer.wrap(huge, 16, 8).putInt(40_000).putInt(40_000);
		assertThrows(IOException.class, () -> PlayerSkinCache.decodeSkin(huge));
		assertThrows(IOException.class, () -> PlayerSkinCache.decodeSkin(
				SkinServer.png(new BufferedImage(128, 128, BufferedImage.TYPE_INT_ARGB))));
		assertThrows(IOException.class, () -> PlayerSkinCache.decodeSkin("not an image".getBytes()));
	}

	private static PlayerSkinCache newCache(Path dir, Set<String> hosts) {
		Configuration config = new Configuration();
		config.setCacheDir(dir.toFile());
		return new PlayerSkinCache(config, null, hosts);
	}
}
