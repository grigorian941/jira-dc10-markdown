package io.jollydarwin.jira.markdown.plugin;

import com.atlassian.jira.issue.Issue;
import com.atlassian.jira.issue.fields.renderer.IssueRenderContext;
import com.atlassian.renderer.RenderContext;
import com.atlassian.renderer.v2.RenderMode;
import com.atlassian.renderer.v2.macro.BaseMacro;
import com.atlassian.renderer.v2.macro.MacroException;
import com.atlassian.velocity.htmlsafe.HtmlSafe;
import io.jollydarwin.jira.markdown.render.GfmMarkdownService;
import javax.inject.Inject;

import java.util.Map;

/**
 * Wiki macro supporting both {@code {markdown}...{markdown}} and {@code {markin}...{markin}}
 * for backward-compatible GFM blocks inside standard Jira Wiki Renderer fields.
 */
public class GfmMarkdownMacro extends BaseMacro {

    private static final String ISSUE_CONTEXT_KEY = "jira.issue";

    private final GfmMarkdownService markdownService;

    @Inject
    public GfmMarkdownMacro(GfmMarkdownService markdownService) {
        this.markdownService = markdownService != null ? markdownService : new GfmMarkdownService();
    }

    public GfmMarkdownMacro() {
        this(new GfmMarkdownService());
    }

    @Override
    public boolean isInline() {
        return false;
    }

    @Override
    public boolean hasBody() {
        return true;
    }

    @Override
    public RenderMode getBodyRenderMode() {
        return RenderMode.NO_RENDER;
    }

    @Override
    @HtmlSafe
    @SuppressWarnings("rawtypes")
    public String execute(Map parameters, String body, RenderContext renderContext) throws MacroException {
        if (body == null || body.isBlank()) {
            return "";
        }
        IssueRenderContext issueContext = extractIssueContext(renderContext);
        return "<div class=\"gfm-rendered-content\">"
                + markdownService.render(body, issueContext)
                + "</div>";
    }

    private static IssueRenderContext extractIssueContext(RenderContext renderContext) {
        if (renderContext == null) {
            return null;
        }
        Object issueParam = renderContext.getParam(ISSUE_CONTEXT_KEY);
        if (issueParam instanceof Issue issue) {
            return new IssueRenderContext(issue);
        }
        return null;
    }
}
