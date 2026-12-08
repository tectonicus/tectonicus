/*
 * Copyright (c) 2026 Tectonicus contributors.  All rights reserved.
 *
 * This file is part of Tectonicus. It is subject to the license terms in the LICENSE file found in
 * the top-level directory of this distribution.  The full list of project contributors is contained
 * in the AUTHORS file found in the same location.
 *
 */

package tectonicus.util;

import tools.jackson.databind.ObjectMapper;
import lombok.Getter;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import tectonicus.TectonicusApp;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.StandardCopyOption;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;

@Slf4j
@UtilityClass
public class FileUtils
{
	@Getter
	private final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

	/**
	 * Deletes a directory and everything in it. Symbolic links (and Windows junctions) inside the directory are
	 * removed as links: their targets are never entered or deleted. If {@code path} itself is a symbolic link, the
	 * contents of the directory it points to are deleted, but that directory and the link are kept, so a cache or
	 * output folder that was deliberately moved elsewhere stays where it is.
	 *
	 * @return whether everything was deleted
	 */
	public boolean deleteDirectory(File path)
	{
		Path root = path.toPath();
		if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS))
			return true;

		final boolean keepRoot = Files.isSymbolicLink(root);
		final Path start;
		try {
			start = keepRoot ? root.toRealPath() : root;
		} catch (IOException e) {
			// A dangling link: nothing behind it to delete.
			log.warn("Could not resolve {}: {}", root, e.toString());
			return false;
		}
		if (!Files.isDirectory(start, LinkOption.NOFOLLOW_LINKS)) {
			log.warn("Not deleting {}: it is not a directory", root);
			return false;
		}

		final boolean[] ok = {true};
		try {
			// walkFileTree does not follow links unless asked to, so links are visited as files and deleted as links.
			Files.walkFileTree(start, new SimpleFileVisitor<>() {
				@Override
				public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
					delete(file);
					return FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult visitFileFailed(Path file, IOException e) {
					log.warn("Could not read {}: {}", file, e.toString());
					ok[0] = false;
					return FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult postVisitDirectory(Path dir, IOException e) {
					if (e != null) {
						log.warn("Could not list {}: {}", dir, e.toString());
						ok[0] = false;
					}
					if (!(keepRoot && dir.equals(start)))
						delete(dir);
					return FileVisitResult.CONTINUE;
				}

				private void delete(Path file) {
					try {
						Files.deleteIfExists(file);
					} catch (IOException e) {
						log.warn("Could not delete {}: {}", file, e.toString());
						ok[0] = false;
					}
				}
			});
		} catch (IOException e) {
			log.warn("Could not delete {}: {}", root, e.toString());
			return false;
		}
		return ok[0];
	}

	/**
	 * Checks whether erasing {@code dir} would delete more than a dedicated output folder: a filesystem root, the
	 * user's home folder, the working directory, or a folder that holds any of {@code protectedPaths} (such as the
	 * world, the config file or the Minecraft jar). Each of these also counts when {@code dir} is one of its
	 * ancestors.
	 *
	 * @return why erasing is unsafe, or empty if it is safe
	 */
	public Optional<String> findEraseHazard(File dir, Path workingDir, Path homeDir, Collection<Path> protectedPaths)
	{
		Path target = canonical(dir.toPath());
		if (!Files.exists(target))
			return Optional.empty();
		if (target.getParent() == null)
			return Optional.of("it is a filesystem root");
		if (homeDir != null && canonical(homeDir).startsWith(target))
			return Optional.of("it is or contains your home folder (" + homeDir + ")");
		if (workingDir != null && canonical(workingDir).startsWith(target))
			return Optional.of("it is or contains the working directory (" + workingDir + ")");
		for (Path path : protectedPaths) {
			if (path != null && canonical(path).startsWith(target))
				return Optional.of("it contains " + path);
		}
		return Optional.empty();
	}

	private Path canonical(Path path)
	{
		Path absolute = path.toAbsolutePath().normalize();
		try {
			return absolute.toRealPath();
		} catch (IOException e) {
			return absolute;
		}
	}
	
	public void ensureExists(File dir)
	{
		if (!dir.exists())
			dir.mkdirs();
	}
	
	/**
	 * This function will copy files or directories from one location to
	 * another. note that the source and the destination must be mutually
	 * exclusive. This function can not be used to copy a directory to a sub
	 * directory of itself. The function will also have problems if the
	 * destination files already exist.
	 * 
	 * @param src
	 *            -- A File object that represents the source for the copy
	 * @param dest
	 *            -- A File object that represnts the destination for the copy.
	 * @throws IOException
	 *             if unable to copy.
	 */
	public void copyFiles(File src, File dest, Set<String> excludeExtensions) throws IOException
	{
		// Check to ensure that the source is valid...
		if (!src.exists())
		{
			throw new IOException("copyFiles: Can not find source: " + src.getAbsolutePath() + ".");
		}
		else if (!src.canRead())
		{
			// check to ensure we have rights to the source...
			throw new IOException("copyFiles: No right to source: " + src.getAbsolutePath() + ".");
		}
		
		// is this a directory copy?
		if (src.isDirectory()) {
			if (!dest.exists())
			{ // does the destination already exist?
				// if not we need to make it exist if possible (note this is
				// mkdirs not mkdir)
				if (!dest.mkdirs())
				{
					throw new IOException("copyFiles: Could not create direcotry: " + dest.getAbsolutePath() + ".");
				}
			}
			// get a listing of files...
			String list[] = src.list();
			// copy all the files in the list.
			for (String s : list) {
				File dest1 = new File(dest, s);
				File src1 = new File(src, s);
				copyFiles(src1, dest1, excludeExtensions);
			}
		} else {
			String extension = getExtension(src.getName());
			if (!excludeExtensions.contains(extension))
			{
				// This was not a directory, so lets just copy the file
				try
				{
					Files.copy(src.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
				}
				catch (IOException e)
				{
					// Error copying file...
					IOException wrapper = new IOException("copyFiles: Unable to copy file: "
															+ src.getAbsolutePath() + "to"
															+ dest.getAbsolutePath() + ".");
					wrapper.initCause(e);
					wrapper.setStackTrace(e.getStackTrace());
					throw wrapper;
				}
			} else {
				log.warn("Skipping {}", src.getAbsolutePath());
			}
		}
	}
	
	public void extractResource(String resource, File outputFile)
	{
		try
		{
			Files.copy(TectonicusApp.class.getClassLoader().getResourceAsStream(resource), outputFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
		}
		catch (Exception e)
		{
			log.error("Exception: ", e);
		}
	}
	
	public boolean isJSONValid(String json)
	{
            // Check if the string starts and ends with curly braces or square brackets
            if ((json.startsWith("{") && json.endsWith("}")) || 
                (json.startsWith("[") && json.endsWith("]"))) {
                    try {
                            OBJECT_MAPPER.readTree(json);
                            return true;
                    } catch (Exception e) {
                            return false;
                    }
            } else {
                    return false; // Not a JSON object or array
            }
	}
	
	public String getExtension(String file)
	{
		final int dotPos = file.lastIndexOf('.');
		return file.substring(dotPos+1, file.length());
	}
}
