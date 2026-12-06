package io.jollydarwin.jira.markdown.render;

import java.util.Objects;

/**
 * Metadata attached to a CommonMark {@code Image} node during rendering.
 */
final class ImageMetadata {

    private final Integer width;
    private final Integer height;
    private final boolean thumbnail;
    private final String unresolvedAttachmentName;

    ImageMetadata(Integer width, Integer height, boolean thumbnail, String unresolvedAttachmentName) {
        this.width = width;
        this.height = height;
        this.thumbnail = thumbnail;
        this.unresolvedAttachmentName = unresolvedAttachmentName;
    }

    Integer getWidth() {
        return width;
    }

    Integer getHeight() {
        return height;
    }

    boolean isThumbnail() {
        return thumbnail;
    }

    String getUnresolvedAttachmentName() {
        return unresolvedAttachmentName;
    }

    boolean hasDimensions() {
        return width != null || height != null;
    }

    /**
     * Builds inline style only when explicit numeric width/height was specified.
     * Legacy Jira {@code !file.png|thumbnail!} images render full responsive width
     * ({@code max-width: 100%; height: auto;} via CSS) just like standard GFM images.
     */
    String buildSafeStyle() {
        StringBuilder sb = new StringBuilder();
        if (width != null) {
            sb.append("max-width: ").append(width).append("px; ");
        }
        if (height != null) {
            sb.append("max-height: ").append(height).append("px; ");
        }
        if (width != null || height != null) {
            sb.append("height: auto;");
        }
        return sb.toString().trim();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof ImageMetadata that)) {
            return false;
        }
        return thumbnail == that.thumbnail
                && Objects.equals(width, that.width)
                && Objects.equals(height, that.height)
                && Objects.equals(unresolvedAttachmentName, that.unresolvedAttachmentName);
    }

    @Override
    public int hashCode() {
        return Objects.hash(width, height, thumbnail, unresolvedAttachmentName);
    }
}
