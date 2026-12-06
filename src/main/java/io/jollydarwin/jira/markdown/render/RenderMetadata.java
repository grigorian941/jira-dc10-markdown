package io.jollydarwin.jira.markdown.render;

import org.commonmark.node.Image;
import org.commonmark.node.Link;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Per-render metadata map connecting CommonMark AST nodes to Jira-specific HTML attributes.
 */
final class RenderMetadata {

    private final Map<Image, ImageMetadata> imageMetadata = new IdentityHashMap<>();
    private final Map<Link, String> issueLinkKeys = new IdentityHashMap<>();
    private final Map<Link, String> mentionUsernames = new IdentityHashMap<>();

    void putImageMetadata(Image image, ImageMetadata metadata) {
        if (image != null && metadata != null) {
            imageMetadata.put(image, metadata);
        }
    }

    ImageMetadata getImageMetadata(Image image) {
        return imageMetadata.get(image);
    }

    void putIssueLink(Link link, String issueKey) {
        if (link != null && issueKey != null) {
            issueLinkKeys.put(link, issueKey);
        }
    }

    String getIssueKey(Link link) {
        return issueLinkKeys.get(link);
    }

    void putMentionLink(Link link, String username) {
        if (link != null && username != null) {
            mentionUsernames.put(link, username);
        }
    }

    String getMentionUsername(Link link) {
        return mentionUsernames.get(link);
    }
}
