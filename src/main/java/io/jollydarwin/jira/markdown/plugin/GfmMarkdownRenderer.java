package io.jollydarwin.jira.markdown.plugin;

import com.atlassian.jira.issue.fields.renderer.IssueRenderContext;
import com.atlassian.jira.issue.fields.renderer.JiraRendererPlugin;
import com.atlassian.jira.plugin.renderer.JiraRendererModuleDescriptor;
import com.atlassian.velocity.htmlsafe.HtmlSafe;
import io.jollydarwin.jira.markdown.render.GfmMarkdownService;
import javax.inject.Inject;
import org.jsoup.Jsoup;

/**
 * Jira field renderer ({@code gfm-markdown-renderer}) enabling GitHub Flavored Markdown
 * on Description, Comments, and multi-line text fields.
 */
public class GfmMarkdownRenderer implements JiraRendererPlugin {

    public static final String RENDERER_TYPE = "gfm-markdown-renderer";

    private final GfmMarkdownService markdownService;
    private volatile JiraRendererModuleDescriptor descriptor;

    @Inject
    public GfmMarkdownRenderer(GfmMarkdownService markdownService) {
        this.markdownService = markdownService != null ? markdownService : new GfmMarkdownService();
    }

    public GfmMarkdownRenderer() {
        this(new GfmMarkdownService());
    }

    @Override
    @HtmlSafe
    public String render(String value, IssueRenderContext context) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        return "<div class=\"gfm-rendered-content\">"
                + markdownService.render(value, context)
                + "</div>";
    }

    @Override
    public String renderAsText(String value, IssueRenderContext context) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        String html = markdownService.render(value, context);
        return Jsoup.parseBodyFragment(html).text();
    }

    @Override
    public String getRendererType() {
        return RENDERER_TYPE;
    }

    @Override
    public Object transformForEdit(Object rawValue) {
        return rawValue;
    }

    @Override
    public Object transformFromEdit(Object editValue) {
        return editValue;
    }

    @Override
    public void init(JiraRendererModuleDescriptor descriptor) {
        this.descriptor = descriptor;
    }

    @Override
    public JiraRendererModuleDescriptor getDescriptor() {
        return descriptor;
    }
}
