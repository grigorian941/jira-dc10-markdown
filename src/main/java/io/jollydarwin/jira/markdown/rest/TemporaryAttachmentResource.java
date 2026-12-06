package io.jollydarwin.jira.markdown.rest;

import com.atlassian.jira.issue.AttachmentError;
import com.atlassian.jira.issue.Issue;
import com.atlassian.jira.issue.attachment.TemporaryWebAttachment;
import com.atlassian.jira.issue.attachment.TemporaryWebAttachmentManager;
import com.atlassian.jira.permission.ProjectPermissions;
import com.atlassian.jira.project.Project;
import com.atlassian.jira.project.ProjectManager;
import com.atlassian.jira.security.JiraAuthenticationContext;
import com.atlassian.jira.security.PermissionManager;
import com.atlassian.jira.user.ApplicationUser;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.atlassian.fugue.Either;

import javax.inject.Inject;
import javax.ws.rs.Consumes;
import javax.ws.rs.POST;
import javax.ws.rs.Path;
import javax.ws.rs.Produces;
import javax.ws.rs.QueryParam;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.Locale;

/**
 * Official Jira 10 {@link TemporaryWebAttachmentManager}-backed REST endpoint
 * ({@code POST /rest/markdown-gfm/1.0/temp-attachment}) enabling inline screenshot paste
 * inside Create Issue dialogs before an issue ID exists, while strictly enforcing
 * per-project {@code CREATE_ATTACHMENTS} permissions.
 */
@Path("/temp-attachment")
public class TemporaryAttachmentResource {

    private static final int MAX_FALLBACK_BYTES = 25 * 1024 * 1024; // 25 MB safety cap

    private final TemporaryWebAttachmentManager temporaryWebAttachmentManager;
    private final ProjectManager projectManager;
    private final PermissionManager permissionManager;
    private final JiraAuthenticationContext authenticationContext;

    @Inject
    public TemporaryAttachmentResource(
            TemporaryWebAttachmentManager temporaryWebAttachmentManager,
            ProjectManager projectManager,
            PermissionManager permissionManager,
            JiraAuthenticationContext authenticationContext) {
        this.temporaryWebAttachmentManager = temporaryWebAttachmentManager;
        this.projectManager = projectManager;
        this.permissionManager = permissionManager;
        this.authenticationContext = authenticationContext;
    }

    @POST
    @Consumes(MediaType.WILDCARD)
    @Produces(MediaType.APPLICATION_JSON)
    public Response uploadTemporary(
            @QueryParam("filename") String filename,
            @QueryParam("contentType") String contentType,
            @QueryParam("formToken") String formToken,
            @QueryParam("projectId") Long projectId,
            @QueryParam("projectKey") String projectKey,
            @QueryParam("projectName") String projectName,
            InputStream bodyStream) {

        ApplicationUser currentUser = authenticationContext != null
                ? authenticationContext.getLoggedInUser()
                : null;
        if (currentUser == null) {
            return Response.status(Response.Status.UNAUTHORIZED)
                    .entity(new ErrorBody("Требуется авторизация"))
                    .build();
        }

        if (formToken == null || formToken.isBlank()) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(new ErrorBody("Отсутствует formToken формы создания задачи"))
                    .build();
        }

        Project project = resolveProject(projectId, projectKey, projectName);
        if (project == null) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(new ErrorBody("Не удалось определить проект (projectId/projectKey)"))
                    .build();
        }

        if (permissionManager == null
                || !permissionManager.hasPermission(ProjectPermissions.CREATE_ATTACHMENTS, project, currentUser)) {
            return Response.status(Response.Status.FORBIDDEN)
                    .entity(new ErrorBody("Нет прав на добавление вложений в проект " + project.getKey()))
                    .build();
        }

        byte[] payload;
        try {
            payload = bodyStream != null ? bodyStream.readNBytes(MAX_FALLBACK_BYTES + 1) : new byte[0];
        } catch (Exception ex) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(new ErrorBody("Ошибка чтения файла: " + ex.getMessage()))
                    .build();
        }

        if (payload.length == 0) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(new ErrorBody("Пустой файл изображения"))
                    .build();
        }
        if (payload.length > MAX_FALLBACK_BYTES) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(new ErrorBody("Файл превышает максимальный лимит 25 МБ"))
                    .build();
        }

        String safeFilename = sanitizeFilename(filename);
        String safeMime = sanitizeContentType(contentType, safeFilename);

        Either<Issue, Project> target = Either.right(project);
        Either<AttachmentError, TemporaryWebAttachment> result = temporaryWebAttachmentManager
                .createTemporaryWebAttachment(
                        new ByteArrayInputStream(payload),
                        safeFilename,
                        safeMime,
                        payload.length,
                        target,
                        formToken.trim(),
                        currentUser
                );

        return result.fold(
                error -> Response.status(Response.Status.BAD_REQUEST)
                        .entity(new ErrorBody(error != null && error.getLocalizedMessage() != null
                                ? error.getLocalizedMessage()
                                : "Ошибка сохранения временного вложения"))
                        .build(),
                attachment -> Response.ok(new TempAttachmentBody(
                        attachment.getStringId(),
                        attachment.getFilename()
                )).build()
        );
    }

    private Project resolveProject(Long projectId, String projectKey, String projectName) {
        if (projectManager == null) {
            return null;
        }
        if (projectId != null && projectId > 0) {
            Project byId = projectManager.getProjectObj(projectId);
            if (byId != null) {
                return byId;
            }
        }
        if (projectKey != null && !projectKey.isBlank()) {
            Project byKey = projectManager.getProjectObjByKeyIgnoreCase(projectKey.trim());
            if (byKey != null) {
                return byKey;
            }
        }
        if (projectName != null && !projectName.isBlank()) {
            Project byName = projectManager.getProjectObjByName(projectName.trim());
            if (byName != null) {
                return byName;
            }
        }
        return null;
    }

    private static String sanitizeFilename(String raw) {
        if (raw == null || raw.isBlank()) {
            return "screenshot.png";
        }
        String cleaned = raw.trim().replaceAll("[\\\\/:*?\"<>|\\[\\]()\\r\\n]+", "_");
        if (cleaned.isEmpty() || ".".equals(cleaned) || "..".equals(cleaned)) {
            return "screenshot.png";
        }
        return cleaned;
    }

    private static String sanitizeContentType(String rawMime, String filename) {
        if (rawMime != null && rawMime.toLowerCase(Locale.ROOT).startsWith("image/")) {
            return rawMime.trim();
        }
        String lower = filename.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        if (lower.endsWith(".gif")) {
            return "image/gif";
        }
        if (lower.endsWith(".webp")) {
            return "image/webp";
        }
        return "image/png";
    }

    public static final class TempAttachmentBody {
        private final String id;
        private final String name;

        public TempAttachmentBody(String id, String name) {
            this.id = id;
            this.name = name;
        }

        @JsonProperty("id")
        public String getId() {
            return id;
        }

        @JsonProperty("name")
        public String getName() {
            return name;
        }
    }

    public static final class ErrorBody {
        private final String error;

        public ErrorBody(String error) {
            this.error = error;
        }

        @JsonProperty("error")
        public String getError() {
            return error;
        }
    }
}
