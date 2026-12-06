package io.jollydarwin.jira.markdown.render;

import com.atlassian.jira.issue.RendererManager;
import com.atlassian.jira.issue.fields.renderer.IssueRenderContext;
import com.atlassian.sal.api.ApplicationProperties;
import com.atlassian.sal.api.UrlMode;
import org.commonmark.Extension;
import org.commonmark.ext.autolink.AutolinkExtension;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.task.list.items.TaskListItemsExtension;
import org.commonmark.node.Image;
import org.commonmark.node.Link;
import org.commonmark.node.Node;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.AttributeProvider;
import org.commonmark.renderer.html.HtmlRenderer;

import java.util.List;
import java.util.Map;

/**
 * Thread-safe server-side GitHub Flavored Markdown renderer for Jira Data Center 10.7.4.
 * Combines CommonMark GFM extensions, AST-safe Jira integrations (attachments, mentions, issue keys),
 * and strict JSoup XSS sanitization.
 */
public class GfmMarkdownService {

    private static final List<Extension> EXTENSIONS = List.of(
            TablesExtension.create(),
            StrikethroughExtension.create(),
            TaskListItemsExtension.create(),
            AutolinkExtension.create()
    );

    private static final Parser PARSER = Parser.builder()
            .extensions(EXTENSIONS)
            .build();

    private static final ThreadLocal<RenderMetadata> CURRENT_RENDER = new ThreadLocal<>();

    private static final HtmlRenderer HTML_RENDERER = HtmlRenderer.builder()
            .extensions(EXTENSIONS)
            .softbreak("<br />\n")
            .attributeProviderFactory(context -> new JiraAttributeProvider())
            .build();

    private final RendererManager rendererManager;
    private final ApplicationProperties applicationProperties;

    /**
     * Creates a standalone {@link GfmMarkdownService} without Jira OSGi services
     * (mentions fall back to profile links and context path defaults to empty string).
     */
    public GfmMarkdownService() {
        this(null, null);
    }

    /**
     * Creates a {@link GfmMarkdownService} integrated with Jira's {@link RendererManager}
     * and SAL {@link ApplicationProperties}.
     *
     * @param rendererManager       optional Jira renderer manager for delegating {@code [~user]} mentions
     * @param applicationProperties optional SAL application properties for resolving context path
     */
    public GfmMarkdownService(RendererManager rendererManager, ApplicationProperties applicationProperties) {
        this.rendererManager = rendererManager;
        this.applicationProperties = applicationProperties;
    }

    /**
     * Renders GFM markdown without an issue context.
     *
     * @param markdown source markdown text (may be {@code null})
     * @return sanitized HTML string (never {@code null})
     */
    public String render(String markdown) {
        return render(markdown, null);
    }

    /**
     * Renders GFM markdown in the context of a Jira issue (for attachment resolution and mentions).
     *
     * @param markdown source markdown text (may be {@code null})
     * @param context  optional Jira {@link IssueRenderContext}
     * @return sanitized HTML string (never {@code null})
     */
    public String render(String markdown, IssueRenderContext context) {
        if (markdown == null || markdown.isEmpty()) {
            return "";
        }

        Node document = PARSER.parse(markdown);
        RenderMetadata metadata = new RenderMetadata();
        String contextPath = resolveContextPath();

        document.accept(new JiraAstTransformer(context, contextPath, rendererManager, metadata));

        String rawHtml;
        CURRENT_RENDER.set(metadata);
        try {
            rawHtml = HTML_RENDERER.render(document);
        } finally {
            CURRENT_RENDER.remove();
        }

        return HtmlSanitizer.sanitize(rawHtml);
    }

    private String resolveContextPath() {
        if (applicationProperties == null) {
            return "";
        }
        try {
            String baseUrl = applicationProperties.getBaseUrl(UrlMode.RELATIVE);
            if (baseUrl == null) {
                return "";
            }
            String trimmed = baseUrl.trim();
            if (trimmed.isEmpty() || "/".equals(trimmed)) {
                return "";
            }
            while (trimmed.endsWith("/")) {
                trimmed = trimmed.substring(0, trimmed.length() - 1);
            }
            return trimmed;
        } catch (RuntimeException ex) {
            return "";
        }
    }

    private static final class JiraAttributeProvider implements AttributeProvider {

        @Override
        public void setAttributes(Node node, String tagName, Map<String, String> attributes) {
            RenderMetadata metadata = CURRENT_RENDER.get();
            if (metadata == null) {
                return;
            }

            if (node instanceof Image image) {
                applyImageAttributes(image, metadata, attributes);
            } else if (node instanceof Link link) {
                applyLinkAttributes(link, metadata, attributes);
            }
        }

        private static void applyImageAttributes(
                Image image,
                RenderMetadata metadata,
                Map<String, String> attributes
        ) {
            ImageMetadata imgMeta = metadata.getImageMetadata(image);
            if (imgMeta == null) {
                attributes.put("class", "gfm-inline-image");
                return;
            }

            attributes.put("class", imgMeta.isThumbnail() ? "gfm-inline-image gfm-thumbnail" : "gfm-inline-image");
            if (imgMeta.getWidth() != null) {
                attributes.put("width", String.valueOf(imgMeta.getWidth()));
            }
            if (imgMeta.getHeight() != null) {
                attributes.put("height", String.valueOf(imgMeta.getHeight()));
            }
            String style = imgMeta.buildSafeStyle();
            if (!style.isEmpty()) {
                attributes.put("style", style);
            }
            if (imgMeta.getUnresolvedAttachmentName() != null) {
                attributes.put("data-attachment-name", imgMeta.getUnresolvedAttachmentName());
            }
        }

        private static void applyLinkAttributes(
                Link link,
                RenderMetadata metadata,
                Map<String, String> attributes
        ) {
            String issueKey = metadata.getIssueKey(link);
            if (issueKey != null) {
                attributes.put("class", "issue-link");
                attributes.put("data-issue-key", issueKey);
                return;
            }
            String mentionUser = metadata.getMentionUsername(link);
            if (mentionUser != null) {
                attributes.put("class", "user-hover");
                attributes.put("rel", mentionUser);
            }
        }
    }
}
