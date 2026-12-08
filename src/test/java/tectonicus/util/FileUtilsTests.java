/*
 * Copyright (c) 2020 Tectonicus contributors.  All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution.  The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 *
 */

package tectonicus.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.core.Is.is;
import static org.hamcrest.core.IsEqual.equalTo;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class FileUtilsTests {

	@Test
	void testValidJsonReturnsTrue() {
		boolean isValid = FileUtils.isJSONValid("{\"foo\":\"bar\"}");

		assertThat(isValid, is(equalTo(true)));
	}

	@Test
	void testInvalidJsonReturnsFalse() {
		boolean isValid = FileUtils.isJSONValid("This is not valid json");

		assertThat(isValid, is(equalTo(false)));
	}

	@Test
	void deleteDirectoryRemovesNestedContents(@TempDir Path temp) throws IOException {
		Path dir = Files.createDirectories(temp.resolve("out/a/b"));
		Files.writeString(dir.resolve("tile.png"), "x");
		Files.writeString(temp.resolve("out/index.html"), "x");

		assertTrue(FileUtils.deleteDirectory(temp.resolve("out").toFile()));
		assertFalse(Files.exists(temp.resolve("out")));
	}

	@Test
	void deleteDirectoryRemovesLinksWithoutTouchingTheirTargets(@TempDir Path temp) throws IOException {
		Path outside = Files.createDirectories(temp.resolve("outside"));
		Path keep = Files.writeString(outside.resolve("keep.txt"), "keep");
		Path out = Files.createDirectories(temp.resolve("out"));
		assumeTrue(tryLink(out.resolve("linked"), outside));

		assertTrue(FileUtils.deleteDirectory(out.toFile()));
		assertFalse(Files.exists(out));
		assertTrue(Files.exists(keep));
	}

	@Test
	void deleteDirectoryEmptiesLinkedRootButKeepsTheLink(@TempDir Path temp) throws IOException {
		Path real = Files.createDirectories(temp.resolve("real"));
		Files.writeString(real.resolve("tile.png"), "x");
		Path link = temp.resolve("out");
		assumeTrue(tryLink(link, real));

		assertTrue(FileUtils.deleteDirectory(link.toFile()));
		assertTrue(Files.isSymbolicLink(link));
		assertTrue(Files.isDirectory(real));
		try (var files = Files.list(real)) {
			assertThat(files.count(), is(0L));
		}
	}

	@Test
	void eraseIsSafeForDedicatedOutputDir(@TempDir Path temp) throws IOException {
		Path out = Files.createDirectories(temp.resolve("map"));
		Path world = Files.createDirectories(temp.resolve("world"));

		assertTrue(FileUtils.findEraseHazard(out.toFile(), temp.resolve("work"), temp.resolve("home"), List.of(world)).isEmpty());
	}

	@Test
	void eraseRefusesWorkingDirectory(@TempDir Path temp) throws IOException {
		Path work = Files.createDirectories(temp.resolve("work"));

		assertTrue(FileUtils.findEraseHazard(work.toFile(), work, temp.resolve("home"), List.of()).isPresent());
		assertTrue(FileUtils.findEraseHazard(temp.toFile(), work, temp.resolve("home"), List.of()).isPresent());
	}

	@Test
	void eraseRefusesHomeAndFilesystemRoot(@TempDir Path temp) {
		assertTrue(FileUtils.findEraseHazard(temp.toFile(), temp.resolve("work"), temp, List.of()).isPresent());
		Path root = temp.toAbsolutePath().getRoot();
		assertTrue(FileUtils.findEraseHazard(root.toFile(), temp.resolve("work"), temp.resolve("home"), List.of()).isPresent());
	}

	@Test
	void eraseRefusesFolderHoldingProtectedInputs(@TempDir Path temp) throws IOException {
		Path out = Files.createDirectories(temp.resolve("out"));
		Path config = Files.writeString(out.resolve("tectonicus.xml"), "<tectonicus/>");

		assertTrue(FileUtils.findEraseHazard(out.toFile(), temp.resolve("work"), temp.resolve("home"), List.of(config)).isPresent());
	}

	@Test
	void eraseIgnoresMissingOutputDir(@TempDir Path temp) {
		assertTrue(FileUtils.findEraseHazard(temp.resolve("missing").toFile(), temp, temp, List.of()).isEmpty());
	}

	private static boolean tryLink(Path link, Path target) {
		try {
			Files.createSymbolicLink(link, target);
			return true;
		} catch (IOException | UnsupportedOperationException e) {
			// Windows without Developer Mode cannot create symbolic links.
			return false;
		}
	}
}
