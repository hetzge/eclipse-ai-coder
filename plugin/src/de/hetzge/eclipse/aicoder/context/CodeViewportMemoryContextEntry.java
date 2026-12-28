package de.hetzge.eclipse.aicoder.context;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.Status;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.swt.graphics.Image;

import de.hetzge.eclipse.aicoder.AiCoderActivator;
import de.hetzge.eclipse.aicoder.AiCoderImageKey;
import de.hetzge.eclipse.aicoder.EditorView;
import de.hetzge.eclipse.aicoder.config.ContextConfig.CodeViewportMemoryConfig;
import de.hetzge.eclipse.aicoder.config.TaskConfig;
import de.hetzge.eclipse.aicoder.preferences.AiCoderPreferences;
import de.hetzge.eclipse.aicoder.util.ContextUtils;

// TODO filter by current file ending

public final class CodeViewportMemoryContextEntry extends ContextEntry {

	public static final String LABEL = "Code Viewport Memory";
	public static final String PREFIX = "CODE_VIEWPORT_MEMORY";

	private final String report;

	private CodeViewportMemoryContextEntry(List<? extends ContextEntry> childContextEntries, Duration creationDuration, String report) {
		super(childContextEntries, creationDuration);
		this.report = report;
	}

	@Override
	public ContextEntryKey getKey() {
		return new ContextEntryKey(PREFIX, PREFIX);
	}

	@Override
	public String getLabel() {
		return "Code Viewport Memory";
	}

	@Override
	public Image getImage() {
		return AiCoderActivator.getImage(AiCoderImageKey.VIEWPORT_ICON);
	}

	@Override
	public String getContent(ContextContext context) {
		return ContextUtils.contentTemplate("Code Viewport Memory", this.report != null ? this.report : "No report available");
	}

	@Override
	public List<? extends ContextEntry> getChildContextEntries() {
		return Collections.emptyList();
	}

	public static ContextEntryFactory factory(IDocument document, int modelOffset, TaskConfig config) {
		return new ContextEntryFactory(PREFIX,
				() -> create(document, modelOffset, config),
				() -> new EmptyContextEntry(PREFIX, LABEL, null));
	}

	public static CodeViewportMemoryContextEntry create(IDocument document, int modelOffset, TaskConfig config) throws CoreException {
		try {
			final long before = System.currentTimeMillis();
			final Optional<String> pathStringOptional = EditorView.getPathString(document);
			if (pathStringOptional.isEmpty()) {
				throw new CoreException(Status.error("No file buffer location available for document"));
			}
			final String pathString = pathStringOptional.get();
			final int firstLine = FillInMiddleContextEntry.calculateFirstLine(document, modelOffset, config);
			final int lastLine = FillInMiddleContextEntry.calculateLastLine(document, modelOffset, config);
			final int maxLines = config.getContextConfig(pathString)
					.map(CodeViewportMemoryConfig.class::cast)
					.map(CodeViewportMemoryConfig::getMaxLines)
					.orElse((long) AiCoderPreferences.getCodeViewportMemoryMaxLines())
					.intValue();
			final String report = AiCoderActivator.getDefault().getEditorViewMemory().getReport(pathString, firstLine, lastLine, maxLines);
			return new CodeViewportMemoryContextEntry(
					Collections.emptyList(),
					Duration.ofMillis(System.currentTimeMillis() - before),
					report);
		} catch (final BadLocationException exception) {
			throw new CoreException(Status.error("Failed to create CodeViewportMemoryContextEntry", exception));
		}
	}
}
