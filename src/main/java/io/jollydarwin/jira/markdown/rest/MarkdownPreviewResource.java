package io.jollydarwin.jira.markdown.rest;

import com.atlassian.jira.issue.Issue;
import com.atlassian.jira.issue.IssueManager;
import com.atlassian.jira.issue.fields.renderer.IssueRenderContext;
import com.atlassian.jira.permission.ProjectPermissions;
import com.atlassian.jira.security.JiraAuthenticationContext;
import com.atlassian.jira.security.PermissionManager;
import com.atlassian.jira.user.ApplicationUser;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.jollydarwin.jira.markdown.render.GfmMarkdownService;
import javax.inject.Inject;
import javax.ws.rs.Consumes;
import javax.ws.rs.POST;
import javax.ws.rs.Path;
import javax.ws.rs.Produces;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;

/**
 * Platform 7 REST v2 resource ({@code POST /rest/markdown-gfm/1.0/preview})
 * rendering live GFM previews with full attachment and mention resolution.
 */
@Path("/preview")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class MarkdownPreviewResource {

    private final GfmMarkdownService markdownService;
    private final IssueManager issueManager;
    private final PermissionManager permissionManager;
    private final JiraAuthenticationContext authenticationContext;

    @Inject
    public MarkdownPreviewResource(
            GfmMarkdownService markdownService,
            IssueManager issueManager,
            PermissionManager permissionManager,
            JiraAuthenticationContext authenticationContext) {
        this.markdownService = markdownService;
        this.issueManager = issueManager;
        this.permissionManager = permissionManager;
        this.authenticationContext = authenticationContext;
    }

    @POST
    public Response preview(PreviewRequest request) {
        ApplicationUser currentUser = authenticationContext != null
                ? authenticationContext.getLoggedInUser()
                : null;
        if (currentUser == null) {
            return Response.status(Response.Status.UNAUTHORIZED)
                    .entity(new ErrorResponse("Authentication required"))
                    .build();
        }

        if (request == null || request.getMarkdown() == null || request.getMarkdown().isEmpty()) {
            return Response.ok(new PreviewResponse("")).build();
        }

        IssueRenderContext context = resolveAuthorizedIssueContext(request, currentUser);
        String html = markdownService.render(request.getMarkdown(), context);
        return Response.ok(new PreviewResponse(html)).build();
    }

    private IssueRenderContext resolveAuthorizedIssueContext(PreviewRequest request, ApplicationUser user) {
        if (issueManager == null || permissionManager == null) {
            return null;
        }
        Issue issue = null;
        if (request.getIssueId() != null && request.getIssueId() > 0) {
            issue = issueManager.getIssueObject(request.getIssueId());
        }
        if (issue == null && request.getIssueKey() != null && !request.getIssueKey().isBlank()) {
            issue = issueManager.getIssueByCurrentKey(request.getIssueKey().trim());
        }
        if (issue == null) {
            return null;
        }
        if (!permissionManager.hasPermission(ProjectPermissions.BROWSE_PROJECTS, issue, user)) {
            return null;
        }
        return new IssueRenderContext(issue);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class PreviewRequest {
        private String markdown;
        private String issueKey;
        private Long issueId;

        public PreviewRequest() {
        }

        @JsonCreator
        public PreviewRequest(
                @JsonProperty("markdown") String markdown,
                @JsonProperty("issueKey") String issueKey,
                @JsonProperty("issueId") Long issueId) {
            this.markdown = markdown;
            this.issueKey = issueKey;
            this.issueId = issueId;
        }

        @JsonProperty("markdown")
        public String getMarkdown() {
            return markdown;
        }

        public void setMarkdown(String markdown) {
            this.markdown = markdown;
        }

        @JsonProperty("issueKey")
        public String getIssueKey() {
            return issueKey;
        }

        public void setIssueKey(String issueKey) {
            this.issueKey = issueKey;
        }

        @JsonProperty("issueId")
        public Long getIssueId() {
            return issueId;
        }

        public void setIssueId(Long issueId) {
            this.issueId = issueId;
        }
    }

    public static final class PreviewResponse {
        private final String html;

        public PreviewResponse(String html) {
            this.html = html;
        }

        @JsonProperty("html")
        public String getHtml() {
            return html;
        }
    }

    public static final class ErrorResponse {
        private final String error;

        public ErrorResponse(String error) {
            this.error = error;
        }

        @JsonProperty("error")
        public String getError() {
            return error;
        }
    }
}
