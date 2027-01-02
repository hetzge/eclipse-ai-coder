package de.hetzge.eclipse.aicoder.inline;

import org.eclipse.swt.graphics.Image;

import de.hetzge.eclipse.aicoder.AiCoderActivator;
import de.hetzge.eclipse.aicoder.AiCoderImageKey;

public enum QueryMode {
	EDIT, ASK, DEMONSTRATE;

	public boolean isReadOnly() {
		return this == ASK || this == DEMONSTRATE;
	}

	public Image getImage() {
		return switch (this) {
		case EDIT -> AiCoderActivator.getImage(AiCoderImageKey.RUN_ICON);
		case ASK -> AiCoderActivator.getImage(AiCoderImageKey.SEARCH_ICON);
		case DEMONSTRATE -> AiCoderActivator.getImage(AiCoderImageKey.DEMONSTRATE_ICON);
		};
	}
}
