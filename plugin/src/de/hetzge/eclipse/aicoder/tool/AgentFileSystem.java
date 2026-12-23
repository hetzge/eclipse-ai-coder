package de.hetzge.eclipse.aicoder.tool;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.runtime.IPath;

import de.hetzge.eclipse.aicoder.AiCoderActivator;
import de.hetzge.eclipse.aicoder.agent.AgentChange;
import de.hetzge.eclipse.aicoder.agent.AgentChangeType;
import de.hetzge.eclipse.aicoder.inline.Suggestion;
import de.hetzge.eclipse.aicoder.quicksearch.FilePatternUtils;
import de.hetzge.eclipse.aicoder.quicksearch.SearchResult;
import de.hetzge.eclipse.aicoder.util.DiffUtils;
import de.hetzge.eclipse.aicoder.util.EclipseUtils;
import de.hetzge.eclipse.aicoder.util.PatchUtils;

public final class AgentFileSystem {

	private final List<IProject> projects;
	private final IWorkspaceRoot workspaceRoot;
	private final Map<IPath, String> referenceContentByPath;
	private final Map<IPath, String> contentByPath;
	private final Set<IPath> deletedPaths;

	public AgentFileSystem(List<IProject> projects, IWorkspaceRoot workspaceRoot) {
		this.projects = projects;
		this.workspaceRoot = workspaceRoot;
		this.referenceContentByPath = new HashMap<>();
		this.contentByPath = new HashMap<>();
		this.deletedPaths = new HashSet<>();
	}

	public Optional<List<Suggestion>> toSuggestions(IPath path) throws IOException {
		final IPath normalizedPath = normalizePath(path);
		final String oldContent = EclipseUtils.readContentFromBufferOrFile(this.workspaceRoot, normalizedPath);
		final String referenceContent = getReferenceContent(normalizedPath);
		final String newContent = this.contentByPath.getOrDefault(normalizedPath, oldContent);
		final String targetContent = PatchUtils.applyPatch(oldContent, PatchUtils.createPatch(referenceContent, newContent), true);
		if (targetContent == null) {
			return Optional.empty();
		}
		if (oldContent.equals(newContent)) {
			return Optional.of(List.of());
		}
		return Optional.of(DiffUtils.diff(oldContent, targetContent).changes().stream()
				.map(it -> it.toSuggestion(oldContent))
				.toList());
	}

	public List<AgentChange> toAgentChanges() {
		final List<AgentChange> changes = new ArrayList<>();
		for (final Map.Entry<IPath, String> entry : this.contentByPath.entrySet()) {
			final String oldContent = this.referenceContentByPath.getOrDefault(entry.getKey(), "");
			final String newContent = entry.getValue();
			final DiffUtils.Diff diff = DiffUtils.diff(oldContent, newContent);
			if (isDeleted(entry.getKey())) {
				changes.add(new AgentChange(entry.getKey(), AgentChangeType.DELETED, 0, diff.removed()));
			} else if (this.referenceContentByPath.containsKey(entry.getKey())) {
				changes.add(new AgentChange(entry.getKey(), AgentChangeType.MODIFIED, diff.added(), diff.removed()));
			} else {
				changes.add(new AgentChange(entry.getKey(), AgentChangeType.CREATED, diff.added(), 0));
			}
		}
		return changes;
	}

	// only files are moveable
	public void moveFile(IPath source, IPath destination) throws IOException {
		final String content = readFile(source);
		deleteFile(source);
		putFile(destination, content);
	}

	public void deleteFile(IPath path) throws IOException {
		final IPath normalizedPath = normalizePath(path);
		if (!this.referenceContentByPath.containsKey(normalizedPath) && !this.workspaceRoot.exists(normalizedPath)) {
			this.contentByPath.remove(normalizedPath);
			this.deletedPaths.remove(normalizedPath);
			return;
		}
		putFile(normalizedPath, "");
		this.deletedPaths.add(normalizedPath);
	}

	public void putFile(IPath path, String content) throws IOException {
		final IPath normalizedPath = normalizePath(path);
		if (!this.referenceContentByPath.containsKey(normalizedPath)) {
			if (this.workspaceRoot.exists(path)) {
				this.referenceContentByPath.put(normalizedPath, EclipseUtils.readContentFromBufferOrFile(this.workspaceRoot, path));
			}
			// else: the file does not exist yet, keep the reference absent so it is tracked as created.
		}
		this.contentByPath.put(normalizedPath, content);
		this.deletedPaths.remove(normalizedPath);
	}

	public boolean isDeleted(IPath path) {
		return this.deletedPaths.contains(normalizePath(path));
	}

	public void markDeleted(IPath path) {
		this.deletedPaths.add(normalizePath(path));
	}

	public String readFile(IPath path) throws IOException {
		path = normalizePath(path);
		if (this.contentByPath.containsKey(path)) {
			return this.contentByPath.getOrDefault(path, "");
		} else {
			return EclipseUtils.readContentFromBufferOrFile(this.workspaceRoot, path);
		}
	}

	public boolean contains(IPath path) {
		return this.contentByPath.containsKey(normalizePath(path));
	}

	public List<IPath> getPathsWithContent() {
		return this.contentByPath.keySet().stream()
				.filter(it -> !this.contentByPath.get(it).isBlank())
				.toList();
	}

	public Set<IPath> getChangedPaths() {
		return this.contentByPath.keySet();
	}

	public String getChangedContent(IPath path) {
		return this.contentByPath.getOrDefault(normalizePath(path), "");
	}

	public String getReferenceContent(IPath path) {
		return this.referenceContentByPath.getOrDefault(normalizePath(path), "");
	}

	public String readWorktreeFile(IPath path) throws IOException {
		return EclipseUtils.readContentFromBufferOrFile(this.workspaceRoot, path);
	}

	public List<SearchResult> search(String pattern, String filePattern) {
		final List<SearchResult> results = new ArrayList<>();
		final Pattern regexPattern = Pattern.compile(pattern);
		final Pattern regexFilePattern = FilePatternUtils.compile(filePattern);
		for (final Map.Entry<IPath, String> entry : this.contentByPath.entrySet()) {
			if (entry.getValue().isBlank()) {
				continue;
			}
			if (!regexFilePattern.matcher(entry.getKey().toString()).matches()) {
				continue;
			}
			final String content = entry.getValue();
			try (BufferedReader reader = new BufferedReader(new StringReader(content))) {
				String line;
				int lineNumber = 0;
				while ((line = reader.readLine()) != null) {
					lineNumber++;
					final Matcher matcher = regexPattern.matcher(line);
					while (matcher.find()) {
						results.add(new SearchResult(
								entry.getKey(),
								lineNumber,
								matcher.start(),
								matcher.end(),
								line,
								matcher.group()));
					}
				}
			} catch (final IOException exception) {
				throw new IllegalStateException("Failed to read file: " + entry.getKey(), exception);
			}
		}
		return results;
	}

	public void persist(Path folder) throws IOException {
		AiCoderActivator.log().info("Persisting file system to " + folder);
		Files.createDirectories(folder);
		final Path normalizedFolder = folder.toAbsolutePath().normalize();
		for (final Path path : Files.walk(folder).filter(Files::isRegularFile).toList()) {
			Files.delete(path);
		}
		for (final Map.Entry<IPath, String> entry : this.contentByPath.entrySet()) {
			final Path changedFilePath = resolveStoragePath(normalizedFolder, entry.getKey());
			final Path originalFilePath = changedFilePath.resolveSibling(changedFilePath.getFileName() + ".original");
			Files.createDirectories(originalFilePath.getParent());
			Files.writeString(originalFilePath, this.referenceContentByPath.getOrDefault(entry.getKey(), ""));
			Files.createDirectories(changedFilePath.getParent());
			Files.writeString(changedFilePath, entry.getValue());
		}
	}

	private static Path resolveStoragePath(Path folder, IPath path) throws IOException {
		final Path resolvedPath = folder.resolve(path.toPath()).normalize();
		if (resolvedPath.equals(folder) || !resolvedPath.startsWith(folder)) {
			throw new IOException("File path escapes storage folder: " + path);
		}
		return resolvedPath;
	}

	public void load(Path folder) throws IOException {
		AiCoderActivator.log().info("Loading file system from " + folder);
		this.contentByPath.clear();
		this.referenceContentByPath.clear();
		this.deletedPaths.clear();
		for (final Path path : Files.walk(folder).filter(Files::isRegularFile).toList()) {
			if (path.getFileName().toString().endsWith(".original")) {
				final IPath relativePath = IPath.fromPath(folder.relativize(path)).removeFileExtension();
				// Normalize the path to ensure consistent key representation across persist/load cycles
				final String normalizedSegmentString = relativePath.toPortableString();
				final IPath normalizedPath = IPath.fromPortableString(normalizedSegmentString);
				this.referenceContentByPath.put(normalizedPath, Files.readString(path));
			} else {
				final IPath relativePath = IPath.fromPath(folder.relativize(path));
				// Normalize the path to ensure consistent key representation across persist/load cycles
				final String normalizedSegmentString = relativePath.toPortableString();
				final IPath normalizedPath = IPath.fromPortableString(normalizedSegmentString);
				this.contentByPath.put(normalizedPath, Files.readString(path));
			}
		}
	}

	private IPath normalizePath(IPath path) {
		if (path == null || path.isEmpty()) {
			throw new IllegalArgumentException("Path must include project and resource name: " + path);
		}
		IPath normalizedPath = path.makeRelative();
		if (!isAvailableProjectPath(normalizedPath) && this.projects.size() == 1) {
			// Be tolerant: ignore the missing project prefix because only one project is configured
			normalizedPath = IPath.fromPortableString(this.projects.get(0).getName()).append(normalizedPath);
		}
		if (normalizedPath.segmentCount() < 2) {
			throw new IllegalArgumentException("Path must include project and resource name: " + path);
		}
		if (isAvailableProjectPath(normalizedPath)) {
			return normalizedPath;
		}
		final IFile file = this.workspaceRoot.getFile(normalizedPath);
		if (!file.exists()) {
			throw new IllegalArgumentException("File does not exist: " + path);
		}
		return file.getFullPath().makeRelativeTo(this.workspaceRoot.getFullPath()).makeRelative();
	}

	private boolean isAvailableProjectPath(IPath path) {
		return this.projects.stream().anyMatch(it -> IPath.fromPortableString(it.getName()).isPrefixOf(path));
	}

}
