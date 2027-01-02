package de.hetzge.eclipse.aicoder;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.IToolBarManager;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.browser.Browser;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.part.ViewPart;

import de.hetzge.eclipse.aicoder.util.EclipseUtils;
import de.hetzge.eclipse.aicoder.util.MarkdownUtils;
import de.hetzge.eclipse.aicoder.util.Utils;

/**
 * View that renders HTML content in a webview and offers a toolbar action to copy it into the clipboard. Markdown input is converted to HTML when set. The last {@value #MAX_OPENED_CONTENTS} opened contents are kept in a history and can be navigated with the previous/next toolbar actions.
 */
public class AiCoderResultView extends ViewPart {

	public static final String ID = "de.hetzge.eclipse.aicoder.AiCoderResultView";

	private static final int MAX_OPENED_CONTENTS = 20;
	private static final List<String> openedContents = new ArrayList<>();
	private static volatile String currentHtml = "";
	private static int currentContentIndex = -1;
	private static final Pattern HTML_PATTERN = Pattern.compile(
			"^(?:<!DOCTYPE\\s+html(?:\\s[^>]*)?>|</?[a-zA-Z][a-zA-Z0-9-]*(?:\\s[^>]*)?/?>)",
			Pattern.CASE_INSENSITIVE);

	private Browser browser;
	private StyledText fallbackText;
	private Action previousAction;
	private Action nextAction;

	@Override
	public void createPartControl(Composite parent) {
		parent.setLayout(new FillLayout());
		try {
			this.browser = new Browser(parent, SWT.NONE);
		} catch (final RuntimeException | Error exception) {
			// Fall back to a plain text widget if no browser widget is available on this platform.
			this.browser = null;
			this.fallbackText = new StyledText(parent, SWT.MULTI | SWT.READ_ONLY | SWT.V_SCROLL | SWT.H_SCROLL | SWT.WRAP);
		}
		render(currentHtml);
		contributeToActionBars();
	}

	@Override
	public void setFocus() {
		if (this.browser != null) {
			this.browser.setFocus();
		} else if (this.fallbackText != null) {
			this.fallbackText.setFocus();
		}
	}

	@Override
	public void dispose() {
		this.browser = null;
		this.fallbackText = null;
		this.previousAction = null;
		this.nextAction = null;
		super.dispose();
	}

	private void contributeToActionBars() {
		final IToolBarManager toolBarManager = getViewSite().getActionBars().getToolBarManager();
		final Action previousAction = new Action("Previous") {
			@Override
			public void run() {
				showPrevious();
			}
		};
		previousAction.setToolTipText("Show previous content");
		previousAction.setImageDescriptor(AiCoderActivator.getImageDescriptor(AiCoderImageKey.PREVIOUS_ICON));
		previousAction.setEnabled(hasPrevious());
		toolBarManager.add(previousAction);
		this.previousAction = previousAction;

		final Action nextAction = new Action("Next") {
			@Override
			public void run() {
				showNext();
			}
		};
		nextAction.setToolTipText("Show next content");
		nextAction.setImageDescriptor(AiCoderActivator.getImageDescriptor(AiCoderImageKey.NEXT_ICON));
		nextAction.setEnabled(hasNext());
		toolBarManager.add(nextAction);
		this.nextAction = nextAction;

		final Action copyAction = new Action("Copy") {
			@Override
			public void run() {
				copyContentToClipboard();
			}
		};
		copyAction.setToolTipText("Copy HTML content to the clipboard");
		copyAction.setImageDescriptor(AiCoderActivator.getImageDescriptor(AiCoderImageKey.COPY_ICON));
		toolBarManager.add(copyAction);
	}

	private void copyContentToClipboard() {
		final Shell shell = getViewSite().getShell();
		final Clipboard clipboard = new Clipboard(shell.getDisplay());
		try {
			clipboard.setContents(new Object[] { currentHtml }, new Transfer[] { TextTransfer.getInstance() });
		} finally {
			clipboard.dispose();
		}
		MessageDialog.openInformation(shell, "AI Coder Result", "HTML content copied to the clipboard.");
	}

	private void render(String html) {
		final String content = html != null ? html : "";
		if (this.browser != null && !this.browser.isDisposed()) {
			try {
				this.browser.setText(content, true);
			} catch (final RuntimeException | Error exception) {
				// Ignore browser rendering failures and fall back to the plain text widget if present.
			}
		}
		if (this.fallbackText != null && !this.fallbackText.isDisposed()) {
			this.fallbackText.setText(content);
		}
	}

	/**
	 * Sets the content shown by the view. Markdown is converted to HTML; HTML is used directly. If the view is already open the content is updated immediately, otherwise it is stored and rendered once the view is opened.
	 */
	public static void setContent(String content) {
		final String normalizedHtml = toHtml(content != null ? content : "");
		addToOpenedContents(normalizedHtml);
		currentHtml = normalizedHtml;
		EclipseUtils.asyncExec(() -> {
			findView().ifPresent(view -> {
				view.render(currentHtml);
				view.updateNavigationActions();
			});
		});
	}

	/**
	 * Opens the result view and shows the currently set content.
	 */
	public static void openView() {
		EclipseUtils.asyncExec(() -> {
			try {
				final IWorkbenchPage activePage = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
				final AiCoderResultView view = (AiCoderResultView) activePage.showView(ID);
				view.setFocus();
			} catch (final PartInitException exception) {
				throw new RuntimeException("Failed to open view", exception);
			}
		});
	}

	/**
	 * Sets the content and opens the result view.
	 */
	public static void open(String content) throws PartInitException {
		setContent(content);
		openView();
	}

	/**
	 * Sets the content shown by the view without adding it to the navigation history. Markdown is converted to HTML; HTML is used directly. If the view is already open the content is updated immediately, otherwise it is stored and rendered once the view is opened.
	 */
	public static void showContent(String content) {
		final String normalizedHtml = toHtml(content != null ? content : "");
		currentHtml = normalizedHtml;
		EclipseUtils.asyncExec(() -> {
			findView().ifPresent(view -> {
				view.render(currentHtml);
				view.updateNavigationActions();
			});
		});
	}

	/**
	 * Sets the content and opens the result view without adding it to the navigation history.
	 */
	public static void show(String content) throws PartInitException {
		showContent(content);
		openView();
	}

	public static Optional<AiCoderResultView> findView() {
		return PlatformUI.getWorkbench().getDisplay().syncCall(() -> {
			final IWorkbenchPage activePage = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
			return Optional.ofNullable(activePage.findView(ID)).map(AiCoderResultView.class::cast);
		});
	}

	private void showPrevious() {
		showHistoryEntry(currentContentIndex - 1);
	}

	private void showNext() {
		showHistoryEntry(currentContentIndex + 1);
	}

	private void showHistoryEntry(int index) {
		if (moveToHistoryIndex(index)) {
			render(currentHtml);
			updateNavigationActions();
		}
	}

	private void updateNavigationActions() {
		if (this.previousAction != null) {
			this.previousAction.setEnabled(hasPrevious());
		}
		if (this.nextAction != null) {
			this.nextAction.setEnabled(hasNext());
		}
	}

	private static boolean hasPrevious() {
		return currentContentIndex > 0;
	}

	private static boolean hasNext() {
		return currentContentIndex >= 0 && currentContentIndex < openedContents.size() - 1;
	}

	private static synchronized void addToOpenedContents(String content) {
		if (currentContentIndex >= 0 && currentContentIndex < openedContents.size()
				&& Objects.equals(openedContents.get(currentContentIndex), content)) {
			return;
		}
		// Drop the forward history when new content is opened from a previous position.
		if (currentContentIndex >= 0 && currentContentIndex < openedContents.size()) {
			openedContents.subList(currentContentIndex + 1, openedContents.size()).clear();
		}
		openedContents.add(content);
		if (openedContents.size() > MAX_OPENED_CONTENTS) {
			// Keep only the last MAX_OPENED_CONTENTS opened contents.
			final int removedCount = openedContents.size() - MAX_OPENED_CONTENTS;
			openedContents.subList(0, removedCount).clear();
		}
		currentContentIndex = openedContents.size() - 1;
	}

	private static synchronized boolean moveToHistoryIndex(int index) {
		if (index < 0 || index >= openedContents.size()) {
			return false;
		}
		currentContentIndex = index;
		currentHtml = openedContents.get(index);
		return true;
	}

	static String toHtml(String content) {
		if (isHtml(content)) {
			return Utils.stripCodeMarkdownTags(content);
		}
		final String body = MarkdownUtils.markdownToHtml(content);
		return """
				<!DOCTYPE html>
				<html>
				<head>
				<meta charset="UTF-8">
				<style>
					body {
						font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Helvetica, Arial, sans-serif;
						font-size: 14px;
						line-height: 1.6;
						color: #1f2328;
						background-color: #ffffff;
						margin: 16px;
					}
					h1, h2, h3, h4, h5, h6 {
						margin-top: 24px;
						margin-bottom: 16px;
						font-weight: 600;
						line-height: 1.25;
					}
					h1 { font-size: 2em; border-bottom: 1px solid #d1d9e0; padding-bottom: 0.3em; }
					h2 { font-size: 1.5em; border-bottom: 1px solid #d1d9e0; padding-bottom: 0.3em; }
					h3 { font-size: 1.25em; }
					h4 { font-size: 1em; }
					a { color: #0969da; text-decoration: none; }
					a:hover { text-decoration: underline; }
					code {
						font-family: ui-monospace, SFMono-Regular, "SF Mono", Menlo, Consolas, "Liberation Mono", monospace;
						font-size: 85%;
						background-color: #eff1f3;
						padding: 0.2em 0.4em;
						border-radius: 6px;
					}
					pre {
						background-color: #f6f8fa;
						border-radius: 6px;
						padding: 16px;
						overflow: auto;
						line-height: 1.45;
					}
					pre code {
						background-color: transparent;
						padding: 0;
						font-size: 100%;
					}
					blockquote {
						margin: 0;
						padding: 0 1em;
						color: #59636e;
						border-left: 0.25em solid #d1d9e0;
					}
					table {
						border-collapse: collapse;
						width: 100%;
					}
					th, td {
						border: 1px solid #d1d9e0;
						padding: 6px 13px;
					}
					th {
						background-color: #f6f8fa;
						font-weight: 600;
					}
					img { max-width: 100%; }
					hr {
						height: 0.25em;
						padding: 0;
						margin: 24px 0;
						background-color: #d1d9e0;
						border: 0;
					}
				</style>
				</head>
				<body>
				%s
				</body>
				</html>
				""".replace("%s", body);
	}

	private static boolean isHtml(String content) {
		return HTML_PATTERN.matcher(content.stripLeading()).lookingAt();
	}
}
