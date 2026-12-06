package io.jollydarwin.jira.markdown.plugin;

import com.atlassian.jira.issue.Issue;
import com.atlassian.jira.issue.IssueManager;
import com.atlassian.jira.issue.attachment.Attachment;
import com.atlassian.jira.issue.customfields.manager.GenericConfigManager;
import com.atlassian.jira.issue.customfields.persistence.CustomFieldValuePersister;
import com.atlassian.jira.issue.customfields.persistence.PersistenceFieldType;
import com.atlassian.jira.issue.fields.TextFieldCharacterLengthValidator;
import com.atlassian.jira.permission.ProjectPermissions;
import com.atlassian.jira.security.JiraAuthenticationContext;
import com.atlassian.jira.security.PermissionManager;
import com.atlassian.jira.user.ApplicationUser;
import io.jollydarwin.jira.markdown.render.GfmMarkdownService;
import io.jollydarwin.jira.markdown.rest.MarkdownPreviewResource;
import javax.ws.rs.core.Response;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PluginModulesTest {

    @Mock
    private IssueManager issueManager;

    @Mock
    private PermissionManager permissionManager;

    @Mock
    private JiraAuthenticationContext authenticationContext;

    @Mock
    private ApplicationUser user;

    @Mock
    private Issue issue;

    @Test
    void rendererRendersHtmlAndPlainText() {
        GfmMarkdownService service = new GfmMarkdownService();
        GfmMarkdownRenderer renderer = new GfmMarkdownRenderer(service);

        String html = renderer.render("**Bold** and `code`", null);
        assertTrue(html.contains("class=\"gfm-rendered-content\""));
        assertTrue(html.contains("<strong>Bold</strong>"));
        assertTrue(html.contains("<code>code</code>"));

        String text = renderer.renderAsText("**Bold** and `code`", null);
        assertEquals("Bold and code", text);
        assertEquals(GfmMarkdownRenderer.RENDERER_TYPE, renderer.getRendererType());
    }

    @Test
    void macroSupportsMarkdownAndIssueAttachmentContext() throws Exception {
        GfmMarkdownService service = new GfmMarkdownService();
        GfmMarkdownMacro macro = new GfmMarkdownMacro(service);

        Attachment attachment = mock(Attachment.class);
        when(attachment.getId()).thenReturn(901L);
        when(attachment.getFilename()).thenReturn("paste.png");
        when(issue.getAttachments()).thenReturn(List.of(attachment));

        com.atlassian.renderer.RenderContext ctx = new com.atlassian.renderer.RenderContext();
        ctx.addParam("jira.issue", issue);

        String out = macro.execute(Map.of(), "![shot](paste.png)", ctx);
        assertTrue(out.contains("/secure/attachment/901/paste.png"));
        assertFalse(macro.isInline());
        assertTrue(macro.hasBody());
    }

    @Test
    void velocityHelperRendersAndEncodesSafely() {
        GfmVelocityHelper helper = new GfmVelocityHelper(new GfmMarkdownService());

        String rendered = helper.render("### Title\n<script>alert(1)</script>", null);
        assertTrue(rendered.contains("<h3>Title</h3>"));
        assertFalse(rendered.contains("<script"));

        String encoded = helper.encodeHtml("</textarea><script>x</script>");
        assertFalse(encoded.contains("</textarea>"));
        assertTrue(encoded.contains("&lt;/textarea&gt;"));
    }

    @Test
    void customFieldUsesUnlimitedTextAndPopulatesVelocityParams() {
        GfmVelocityHelper helper = new GfmVelocityHelper(new GfmMarkdownService());
        GfmMarkdownCustomField cf = new GfmMarkdownCustomField(
                mock(CustomFieldValuePersister.class),
                mock(GenericConfigManager.class),
                mock(TextFieldCharacterLengthValidator.class),
                authenticationContext,
                helper
        );

        assertEquals(PersistenceFieldType.TYPE_UNLIMITED_TEXT, cf.getDatabaseType());

        when(issue.getKey()).thenReturn("OPS-42");
        when(issue.getId()).thenReturn(10420L);

        Map<String, Object> params = cf.getVelocityParameters(issue, null, null);
        assertEquals(helper, params.get("gfmHelper"));
        assertEquals("OPS-42", params.get("gfmIssueKey"));
        assertEquals("10420", params.get("gfmIssueId"));
    }

    @Test
    void restPreviewRejectsUnauthenticatedAndEnforcesBrowsePermission() {
        GfmMarkdownService service = new GfmMarkdownService();
        MarkdownPreviewResource resource = new MarkdownPreviewResource(
                service,
                issueManager,
                permissionManager,
                authenticationContext
        );

        // 1. Anonymous user -> 401 Unauthorized
        when(authenticationContext.getLoggedInUser()).thenReturn(null);
        Response unauth = resource.preview(new MarkdownPreviewResource.PreviewRequest("**hi**", "SEC-1", null));
        assertEquals(Response.Status.UNAUTHORIZED.getStatusCode(), unauth.getStatus());

        // 2. Authenticated user WITHOUT BROWSE_PROJECTS on SEC-1 -> attachment from SEC-1 must NOT leak!
        Attachment secretAttachment = mock(Attachment.class);
        com.atlassian.jira.issue.MutableIssue restrictedIssue = mock(com.atlassian.jira.issue.MutableIssue.class);
        when(authenticationContext.getLoggedInUser()).thenReturn(user);
        when(issueManager.getIssueByCurrentKey("SEC-1")).thenReturn(restrictedIssue);
        when(permissionManager.hasPermission(ProjectPermissions.BROWSE_PROJECTS, restrictedIssue, user))
                .thenReturn(false);

        Response noPermResp = resource.preview(
                new MarkdownPreviewResource.PreviewRequest("![x](secret.png)", "SEC-1", null)
        );
        assertEquals(Response.Status.OK.getStatusCode(), noPermResp.getStatus());
        MarkdownPreviewResource.PreviewResponse bodyNoPerm =
                (MarkdownPreviewResource.PreviewResponse) noPermResp.getEntity();
        assertNotNull(bodyNoPerm);
        assertFalse(bodyNoPerm.getHtml().contains("/secure/attachment/"));

        // 3. Authenticated user WITH BROWSE_PROJECTS -> resolves attachment cleanly
        when(secretAttachment.getId()).thenReturn(777L);
        when(secretAttachment.getFilename()).thenReturn("allowed.png");
        when(restrictedIssue.getAttachments()).thenReturn(List.of(secretAttachment));
        when(permissionManager.hasPermission(ProjectPermissions.BROWSE_PROJECTS, restrictedIssue, user))
                .thenReturn(true);

        Response okResp = resource.preview(
                new MarkdownPreviewResource.PreviewRequest("![x](allowed.png)", "SEC-1", null)
        );
        MarkdownPreviewResource.PreviewResponse bodyOk =
                (MarkdownPreviewResource.PreviewResponse) okResp.getEntity();
        assertTrue(bodyOk.getHtml().contains("/secure/attachment/777/allowed.png"));
    }

    @Test
    void temporaryAttachmentResourceEnforcesProjectPermissionAndReturnsTempId() {
        com.atlassian.jira.issue.attachment.TemporaryWebAttachmentManager tempMgr =
                mock(com.atlassian.jira.issue.attachment.TemporaryWebAttachmentManager.class);
        com.atlassian.jira.project.ProjectManager projectMgr =
                mock(com.atlassian.jira.project.ProjectManager.class);
        com.atlassian.jira.project.Project project =
                mock(com.atlassian.jira.project.Project.class);
        com.atlassian.jira.issue.attachment.TemporaryWebAttachment tempAtt =
                mock(com.atlassian.jira.issue.attachment.TemporaryWebAttachment.class);

        io.jollydarwin.jira.markdown.rest.TemporaryAttachmentResource res =
                new io.jollydarwin.jira.markdown.rest.TemporaryAttachmentResource(
                        tempMgr, projectMgr, permissionManager, authenticationContext
                );

        when(authenticationContext.getLoggedInUser()).thenReturn(user);
        when(projectMgr.getProjectObjByKeyIgnoreCase("DEV")).thenReturn(project);
        when(project.getKey()).thenReturn("DEV");
        when(permissionManager.hasPermission(ProjectPermissions.CREATE_ATTACHMENTS, project, user))
                .thenReturn(false);

        Response forbidden = res.uploadTemporary(
                "shot.png", "image/png", "tok-1", null, "DEV", null,
                new java.io.ByteArrayInputStream(new byte[]{1, 2, 3})
        );
        assertEquals(Response.Status.FORBIDDEN.getStatusCode(), forbidden.getStatus());

        when(permissionManager.hasPermission(ProjectPermissions.CREATE_ATTACHMENTS, project, user))
                .thenReturn(true);
        when(tempAtt.getStringId()).thenReturn("temp-999");
        when(tempAtt.getFilename()).thenReturn("shot.png");
        when(tempMgr.createTemporaryWebAttachment(
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq("shot.png"),
                org.mockito.ArgumentMatchers.eq("image/png"),
                org.mockito.ArgumentMatchers.eq(3L),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq("tok-1"),
                org.mockito.ArgumentMatchers.eq(user)
        )).thenReturn(io.atlassian.fugue.Either.right(tempAtt));

        Response ok = res.uploadTemporary(
                "shot.png", "image/png", "tok-1", null, "DEV", null,
                new java.io.ByteArrayInputStream(new byte[]{1, 2, 3})
        );
        assertEquals(Response.Status.OK.getStatusCode(), ok.getStatus());
        io.jollydarwin.jira.markdown.rest.TemporaryAttachmentResource.TempAttachmentBody body =
                (io.jollydarwin.jira.markdown.rest.TemporaryAttachmentResource.TempAttachmentBody) ok.getEntity();
        assertEquals("temp-999", body.getId());
        assertEquals("shot.png", body.getName());
    }
}
