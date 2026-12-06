package io.jollydarwin.jira.markdown.plugin;

import com.atlassian.jira.issue.Issue;
import com.atlassian.jira.issue.fields.renderer.IssueRenderContext;
import com.atlassian.velocity.htmlsafe.HtmlSafe;
import io.jollydarwin.jira.markdown.render.GfmMarkdownService;
import org.jsoup.nodes.Entities;

/**
 * Velocity helper registered in {@code <velocity-allowlist>} for Jira 10 Platform 7 templates.
 */
public class GfmVelocityHelper {

    private final GfmMarkdownService markdownService;

    public GfmVelocityHelper(GfmMarkdownService markdownService) {
        this.markdownService = markdownService != null ? markdownService : new GfmMarkdownService();
    }

    /**
     * Renders raw Markdown stored in a custom field into XSS-sanitized HTML.
     *
     * @param rawValue raw field value (typically {@link String})
     * @param issue    current Jira issue (nullable, e.g. in bulk or search preview)
     * @return sanitized HTML marked {@link HtmlSafe} for Velocity
     */
    @HtmlSafe
    public String render(Object rawValue, Issue issue) {
        if (rawValue == null) {
            return "";
        }
        String text = rawValue.toString();
        if (text.isBlank()) {
            return "";
        }
        IssueRenderContext context = issue != null ? new IssueRenderContext(issue) : null;
        return markdownService.render(text, context);
    }

    /**
     * Safely encodes raw Markdown text for embedding inside {@code <textarea>...</textarea>}.
     *
     * @param rawValue raw field value
     * @return HTML-escaped string (never {@code null})
     */
    public String encodeHtml(Object rawValue) {
        if (rawValue == null) {
            return "";
        }
        return Entities.escape(rawValue.toString());
    }
}
